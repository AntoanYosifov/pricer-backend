package com.antdevrealm.pricer_backend.catalog.seed;

import com.antdevrealm.pricer_backend.catalog.entity.CategoryEntity;
import com.antdevrealm.pricer_backend.catalog.entity.OutletEntity;
import com.antdevrealm.pricer_backend.catalog.entity.ProductEntity;
import com.antdevrealm.pricer_backend.catalog.entity.RetailerEntity;
import com.antdevrealm.pricer_backend.catalog.entity.RetailerProductEntity;
import com.antdevrealm.pricer_backend.catalog.repository.CategoryRepository;
import com.antdevrealm.pricer_backend.catalog.repository.OutletRepository;
import com.antdevrealm.pricer_backend.catalog.repository.ProductRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerProductRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
class SeedLoader {

    private static final Logger log = LoggerFactory.getLogger(SeedLoader.class);

    private final SeedFileReader reader = new SeedFileReader();
    private final SeedFileValidator validator = new SeedFileValidator();

    private final RetailerRepository retailerRepo;
    private final OutletRepository outletRepo;
    private final CategoryRepository categoryRepo;
    private final ProductRepository productRepo;
    private final RetailerProductRepository retailerProductRepo;

    SeedLoader(RetailerRepository retailerRepo, OutletRepository outletRepo,
               CategoryRepository categoryRepo, ProductRepository productRepo,
               RetailerProductRepository retailerProductRepo) {
        this.retailerRepo = retailerRepo;
        this.outletRepo = outletRepo;
        this.categoryRepo = categoryRepo;
        this.productRepo = productRepo;
        this.retailerProductRepo = retailerProductRepo;
    }

    private record OutletKey(UUID retailerId, String externalCode) {
    }

    private record ListingKey(UUID retailerId, String externalId) {
    }

    @Transactional
    void load(Resource resource) {
        String source = resource.getDescription();
        SeedFile file;
        try (InputStream in = resource.getInputStream()) {
            file = reader.read(in, source);
        } catch (IOException e) {
            throw new UncheckedIOException("Seed file " + source + " cannot be opened", e);
        }
        validator.validate(file, source);

        Map<String, RetailerEntity> retailers = upsertRetailers(file.retailers(), source);
        Map<String, ProductEntity> products = upsertProducts(file.products(), source);
        upsertRetailerProducts(file.products(), retailers, products, source);

        log.info("Seed loaded from {}: {} retailers, {} products", source, file.retailers().size(),
                file.products().size());
    }

    private Map<String, RetailerEntity> upsertRetailers(List<SeedFile.Retailer> yaml, String source) {
        Map<String, RetailerEntity> byCode = index(retailerRepo.findAll(), RetailerEntity::getCode);
        Map<OutletKey, OutletEntity> outlets = index(outletRepo.findAll(),
                o -> new OutletKey(o.getRetailer().getId(), o.getExternalCode()));
        Map<UUID, String> defaultOutlets = outlets.values().stream()
                .filter(OutletEntity::isDefault)
                .collect(Collectors.toMap(o -> o.getRetailer().getId(), OutletEntity::getExternalCode));

        for (SeedFile.Retailer r : yaml) {
            RetailerEntity retailer = byCode.get(r.code());
            if (retailer == null) {
                retailer = retailerRepo.save(new RetailerEntity(r.code(), r.name(), r.websiteUrl()));
                byCode.put(r.code(), retailer);
            } else {
                retailer.setName(r.name());
                retailer.setWebsiteUrl(r.websiteUrl());
            }
            for (SeedFile.Outlet o : r.outlets()) {
                OutletEntity outlet = outlets.get(new OutletKey(retailer.getId(), o.externalCode()));
                if (outlet == null) {
                    String existingDefault = defaultOutlets.get(retailer.getId());
                    if (o.isDefault() && existingDefault != null) {
                        throw new InvalidSeedException("Seed file " + source + ": retailer '" + r.code()
                                + "' outlet '" + o.externalCode() + "' would be a second default next to '"
                                + existingDefault + "'. Moving the default is a manual two-step UPDATE.", null);
                    }
                    outletRepo.save(new OutletEntity(retailer, o.externalCode(), o.name(), o.isDefault()));
                } else {
                    outlet.setName(o.name());
                    if (outlet.isDefault() != o.isDefault()) {
                        log.warn("Retailer '{}' outlet '{}': is_default is {} in {} but {} in the database; left "
                                        + "unchanged, moving the default is a manual two-step UPDATE",
                                r.code(), o.externalCode(), o.isDefault(), source, outlet.isDefault());
                    }
                }
            }
        }
        return byCode;
    }

    private Map<String, ProductEntity> upsertProducts(List<SeedFile.Product> yaml, String source) {
        Map<String, CategoryEntity> categories = index(categoryRepo.findAll(), CategoryEntity::getSlug);
        Map<String, ProductEntity> bySlug = index(productRepo.findAll(), ProductEntity::getSlug);
        Set<String> inYaml = new HashSet<>();

        for (SeedFile.Product p : yaml) {
            inYaml.add(p.slug());
            CategoryEntity category = categories.computeIfAbsent(p.category(), this::createCategory);
            ProductEntity product = bySlug.get(p.slug());
            if (product == null) {
                product = productRepo.save(new ProductEntity(p.slug(), p.name(), category, p.unitType()));
                bySlug.put(p.slug(), product);
            } else {
                if (product.getUnitType() != p.unitType()) {
                    throw new InvalidSeedException("Seed file " + source + ": product '" + p.slug()
                            + "' has unit_type " + p.unitType() + " but the database has " + product.getUnitType()
                            + ". unit_type cannot change: the product's existing price history would be wrong.",
                            null);
                }
                product.setName(p.name());
                product.setCategory(category);
            }
        }

        bySlug.keySet().stream().filter(slug -> !inYaml.contains(slug)).sorted().forEach(slug ->
                log.warn("Product '{}' is in the database but not in {}; left unchanged", slug, source));
        return bySlug;
    }

    private CategoryEntity createCategory(String slug) {
        CategoryEntity category = new CategoryEntity(slug);
        category.setName(slug);
        return categoryRepo.save(category);
    }

    private void upsertRetailerProducts(List<SeedFile.Product> yaml, Map<String, RetailerEntity> retailers,
                                        Map<String, ProductEntity> products, String source) {
        Map<ListingKey, RetailerProductEntity> existing = index(retailerProductRepo.findAll(),
                rp -> new ListingKey(rp.getRetailer().getId(), rp.getExternalId()));
        Set<ListingKey> inYaml = new HashSet<>();

        for (SeedFile.Product p : yaml) {
            ProductEntity product = products.get(p.slug());
            for (Map.Entry<String, SeedFile.Listing> entry : p.retailers().entrySet()) {
                RetailerEntity retailer = retailers.get(entry.getKey());
                SeedFile.Listing listing = entry.getValue();
                ListingKey key = new ListingKey(retailer.getId(), listing.externalId());
                inYaml.add(key);
                RetailerProductEntity rp = existing.get(key);
                if (rp == null) {
                    retailerProductRepo.save(
                            new RetailerProductEntity(retailer, product, listing.externalId(), listing.url()));
                } else {
                    ProductEntity current = rp.getProduct();
                    if (current.getUnitType() != product.getUnitType()) {
                        throw new InvalidSeedException("Seed file " + source + ": retailer product ("
                                + entry.getKey() + ", " + listing.externalId() + ") moves from '"
                                + current.getSlug() + "' (" + current.getUnitType() + ") to '" + product.getSlug()
                                + "' (" + product.getUnitType() + "). Its price history would be read in the "
                                + "wrong unit.", null);
                    }
                    rp.setUrl(listing.url());
                    rp.setProduct(product);
                }
            }
        }

        existing.entrySet().stream()
                .filter(e -> !inYaml.contains(e.getKey()))
                .map(e -> "(" + e.getValue().getRetailer().getCode() + ", " + e.getKey().externalId() + ")")
                .sorted()
                .forEach(id -> log.warn("Retailer product {} is in the database but not in the seed; left unchanged",
                        id));
    }

    private static <K, V> Map<K, V> index(List<V> rows, Function<V, K> key) {
        return rows.stream().collect(Collectors.toMap(key, Function.identity(), (a, b) -> a, HashMap::new));
    }
}
