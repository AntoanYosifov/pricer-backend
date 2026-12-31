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
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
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

    private final SeedFileReader seedFileReader = new SeedFileReader();
    private final SeedFileValidator seedFileValidator = new SeedFileValidator();

    private final RetailerRepository retailerRepo;
    private final OutletRepository outletRepo;
    private final CategoryRepository categoryRepo;
    private final ProductRepository productRepo;
    private final RetailerProductRepository retailerProductRepo;
    private final Clock clock;

    SeedLoader(RetailerRepository retailerRepo, OutletRepository outletRepo,
               CategoryRepository categoryRepo, ProductRepository productRepo,
               RetailerProductRepository retailerProductRepo, Clock clock) {
        this.retailerRepo = retailerRepo;
        this.outletRepo = outletRepo;
        this.categoryRepo = categoryRepo;
        this.productRepo = productRepo;
        this.retailerProductRepo = retailerProductRepo;
        this.clock = clock;
    }

    private record OutletKey(UUID retailerId, String externalCode) {
    }

    private record ListingKey(UUID retailerId, String externalId) {
    }

    @Transactional
    void load(Resource resource) {
        String source = resource.getDescription();
        SeedFile seedFile;
        try (InputStream in = resource.getInputStream()) {
            seedFile = seedFileReader.read(in, source);
        } catch (IOException e) {
            throw new UncheckedIOException("Seed file " + source + " cannot be opened", e);
        }
        seedFileValidator.validate(seedFile, source);

        Instant loadedAt = clock.instant();
        Map<String, RetailerEntity> retailerEntitiesByCode = upsertRetailers(seedFile.retailers(), source);
        Map<String, ProductEntity> productEntitiesBySlug = upsertProducts(seedFile.products(), source, loadedAt);
        upsertRetailerProducts(seedFile.products(), retailerEntitiesByCode, productEntitiesBySlug, source, loadedAt);

        log.info("Seed loaded from {}: {} retailers, {} products", source, seedFile.retailers().size(),
                seedFile.products().size());
    }

    private Map<String, RetailerEntity> upsertRetailers(List<SeedFile.Retailer> seedFileRetailers, String source) {
        Map<String, RetailerEntity> retailerEntitiesByCode = index(retailerRepo.findAll(), RetailerEntity::getCode);
        Map<OutletKey, OutletEntity> outletEntitiesByKey = index(outletRepo.findAll(),
                o -> new OutletKey(o.getRetailer().getId(), o.getExternalCode()));
        Map<UUID, String> defaultOutlets = outletEntitiesByKey.values().stream()
                .filter(OutletEntity::isDefault)
                .collect(Collectors.toMap(o -> o.getRetailer().getId(), OutletEntity::getExternalCode));

        for (SeedFile.Retailer seedFileRetailer : seedFileRetailers) {
            RetailerEntity retailerEntity = retailerEntitiesByCode.get(seedFileRetailer.code());
            if (retailerEntity == null) {
                retailerEntity = retailerRepo.save(new RetailerEntity(seedFileRetailer.code(), seedFileRetailer.name(),
                        seedFileRetailer.websiteUrl()));
                retailerEntitiesByCode.put(seedFileRetailer.code(), retailerEntity);
            } else {
                retailerEntity.setName(seedFileRetailer.name());
                retailerEntity.setWebsiteUrl(seedFileRetailer.websiteUrl());
            }
            for (SeedFile.Outlet seedFileOutlet : seedFileRetailer.outlets()) {
                OutletEntity outletEntity = outletEntitiesByKey.get(
                        new OutletKey(retailerEntity.getId(), seedFileOutlet.externalCode()));
                if (outletEntity == null) {
                    String existingDefault = defaultOutlets.get(retailerEntity.getId());
                    if (seedFileOutlet.isDefault() && existingDefault != null) {
                        throw new InvalidSeedException("Seed file " + source + ": retailer '" + seedFileRetailer.code()
                                + "' outlet '" + seedFileOutlet.externalCode() + "' would be a second default next to '"
                                + existingDefault + "'. Moving the default is a manual two-step UPDATE.", null);
                    }
                    outletRepo.save(new OutletEntity(retailerEntity, seedFileOutlet.externalCode(),
                            seedFileOutlet.name(), seedFileOutlet.isDefault()));
                } else {
                    outletEntity.setName(seedFileOutlet.name());
                    if (outletEntity.isDefault() != seedFileOutlet.isDefault()) {
                        log.warn("Retailer '{}' outlet '{}': is_default is {} in {} but {} in the database; left "
                                        + "unchanged, moving the default is a manual two-step UPDATE",
                                seedFileRetailer.code(), seedFileOutlet.externalCode(), seedFileOutlet.isDefault(),
                                source, outletEntity.isDefault());
                    }
                }
            }
        }
        return retailerEntitiesByCode;
    }

    private Map<String, ProductEntity> upsertProducts(List<SeedFile.Product> seedFileProducts, String source,
                                                      Instant loadedAt) {
        Map<String, CategoryEntity> categoryEntitiesBySlug = index(categoryRepo.findAll(), CategoryEntity::getSlug);
        Map<String, ProductEntity> productEntitiesBySlug = index(productRepo.findAll(), ProductEntity::getSlug);
        Set<String> inYaml = new HashSet<>();

        for (SeedFile.Product seedFileProduct : seedFileProducts) {
            inYaml.add(seedFileProduct.slug());
            CategoryEntity categoryEntity =
                    categoryEntitiesBySlug.computeIfAbsent(seedFileProduct.category(), this::createCategory);
            ProductEntity productEntity = productEntitiesBySlug.get(seedFileProduct.slug());
            if (productEntity == null) {
                productEntity = productRepo.save(new ProductEntity(seedFileProduct.slug(), seedFileProduct.name(),
                        categoryEntity, seedFileProduct.unitType()));
                productEntitiesBySlug.put(seedFileProduct.slug(), productEntity);
            } else {
                if (productEntity.getUnitType() != seedFileProduct.unitType()) {
                    throw new InvalidSeedException("Seed file " + source + ": product '" + seedFileProduct.slug()
                            + "' has unit_type " + seedFileProduct.unitType() + " but the database has "
                            + productEntity.getUnitType()
                            + ". unit_type cannot change: the product's existing price history would be wrong.", null);
                }
                productEntity.setName(seedFileProduct.name());
                productEntity.setCategory(categoryEntity);
                productEntity.markInSeed();
            }
            productEntity.setPriceIndexCode(seedFileProduct.priceIndexCode());
        }

        productEntitiesBySlug.keySet().stream().filter(slug -> !inYaml.contains(slug)).sorted().forEach(slug -> {
            productEntitiesBySlug.get(slug).markRemovedFromSeed(loadedAt);
            log.warn("Product '{}' is in the database but not in {}; hidden from the API, its prices are kept",
                    slug, source);
        });
        return productEntitiesBySlug;
    }

    private CategoryEntity createCategory(String slug) {
        CategoryEntity categoryEntity = new CategoryEntity(slug);
        categoryEntity.setName(slug);
        return categoryRepo.save(categoryEntity);
    }

    private void upsertRetailerProducts(List<SeedFile.Product> seedFileProducts,
                                        Map<String, RetailerEntity> retailerEntitiesByCode,
                                        Map<String, ProductEntity> productEntitiesBySlug, String source,
                                        Instant loadedAt) {
        Map<ListingKey, RetailerProductEntity> existingRetailerProductEntitiesByKey = index(
                retailerProductRepo.findAll(), rp -> new ListingKey(rp.getRetailer().getId(), rp.getExternalId()));
        Set<ListingKey> seedFileListingKeys = new HashSet<>();

        for (SeedFile.Product seedFileProduct : seedFileProducts) {
            ProductEntity productEntity = productEntitiesBySlug.get(seedFileProduct.slug());
            for (Map.Entry<String, SeedFile.Listing> entry : seedFileProduct.retailers().entrySet()) {
                RetailerEntity retailerEntity = retailerEntitiesByCode.get(entry.getKey());
                SeedFile.Listing seedFileListing = entry.getValue();
                ListingKey listingKey = new ListingKey(retailerEntity.getId(), seedFileListing.externalId());
                seedFileListingKeys.add(listingKey);
                RetailerProductEntity retailerProductEntity = existingRetailerProductEntitiesByKey.get(listingKey);
                if (retailerProductEntity == null) {
                    retailerProductRepo.save(
                            new RetailerProductEntity(retailerEntity, productEntity, seedFileListing.externalId(),
                                    seedFileListing.url()));
                } else {
                    ProductEntity currentProductEntity = retailerProductEntity.getProduct();
                    if (currentProductEntity.getUnitType() != productEntity.getUnitType()) {
                        throw new InvalidSeedException("Seed file " + source + ": retailer product ("
                                + entry.getKey() + ", " + seedFileListing.externalId() + ") moves from '"
                                + currentProductEntity.getSlug() + "' (" + currentProductEntity.getUnitType() + ") to '"
                                + productEntity.getSlug() + "' (" + productEntity.getUnitType()
                                + "). Its price history would be read in the wrong unit.", null);
                    }
                    retailerProductEntity.setUrl(seedFileListing.url());
                    retailerProductEntity.setProduct(productEntity);
                    retailerProductEntity.markInSeed();
                }
            }
        }

        existingRetailerProductEntitiesByKey.entrySet().stream()
                .filter(e -> !seedFileListingKeys.contains(e.getKey()))
                .map(Map.Entry::getValue)
                .sorted(Comparator.comparing((RetailerProductEntity retailerProductEntity) ->
                        retailerProductEntity.getRetailer().getCode()).thenComparing(RetailerProductEntity::getExternalId))
                .forEach(retailerProductEntity -> {
                    retailerProductEntity.markRemovedFromSeed(loadedAt);
                    log.warn("Retailer product ({}, {}) is in the database but not in the seed; hidden from the API, "
                                    + "its prices are kept", retailerProductEntity.getRetailer().getCode(),
                            retailerProductEntity.getExternalId());
                });
    }

    private static <K, V> Map<K, V> index(List<V> rows, Function<V, K> key) {
        return rows.stream().collect(Collectors.toMap(key, Function.identity(), (a, b) -> a, HashMap::new));
    }
}
