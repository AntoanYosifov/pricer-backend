package com.antdevrealm.pricer_backend.catalog.seed;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

class SeedFileValidator {

    private static final Pattern SLUG = Pattern.compile("[a-z0-9-]+");
    private static final Pattern PRICE_INDEX_CODE = Pattern.compile("[0-9]{2,5}");
    // Rejected, never trimmed: external_id is stored exactly as written.
    private static final Pattern WHITESPACE = Pattern.compile("\\s", Pattern.UNICODE_CHARACTER_CLASS);

    void validate(SeedFile seedFile, String source) {
        List<String> errors = new ArrayList<>();
        Set<String> retailerCodes = validateRetailers(seedFile.retailers(), errors);
        validateProducts(seedFile.products(), retailerCodes, errors);

        if (!errors.isEmpty()) {
            throw new InvalidSeedException("Seed file " + source + " is invalid:\n - "
                    + String.join("\n - ", errors), null);
        }
    }

    private Set<String> validateRetailers(List<SeedFile.Retailer> seedFileRetailers, List<String> errors) {
        Set<String> codes = new HashSet<>();
        if (seedFileRetailers == null || seedFileRetailers.isEmpty()) {
            errors.add("retailers: at least one retailer is required");
            return codes;
        }
        for (int i = 0; i < seedFileRetailers.size(); i++) {
            SeedFile.Retailer seedFileRetailer = seedFileRetailers.get(i);
            if (seedFileRetailer == null) {
                errors.add("retailers[" + i + "]: empty entry");
                continue;
            }
            String label = isBlank(seedFileRetailer.code())
                    ? "retailers[" + i + "]" : "retailer '" + seedFileRetailer.code() + "'";
            require(seedFileRetailer.code(), "code", label, errors);
            require(seedFileRetailer.name(), "name", label, errors);
            require(seedFileRetailer.websiteUrl(), "website_url", label, errors);
            if (!isBlank(seedFileRetailer.code()) && !codes.add(seedFileRetailer.code())) {
                errors.add(label + ": duplicate retailer code");
            }
            validateOutlets(seedFileRetailer.outlets(), label, errors);
        }
        return codes;
    }

    private void validateOutlets(List<SeedFile.Outlet> seedFileOutlets, String retailer, List<String> errors) {
        if (seedFileOutlets == null || seedFileOutlets.isEmpty()) {
            errors.add(retailer + ": at least one outlet is required");
            return;
        }
        Set<String> externalCodes = new HashSet<>();
        int defaults = 0;
        for (int i = 0; i < seedFileOutlets.size(); i++) {
            SeedFile.Outlet seedFileOutlet = seedFileOutlets.get(i);
            if (seedFileOutlet == null) {
                errors.add(retailer + " outlets[" + i + "]: empty entry");
                continue;
            }
            String label = retailer + (isBlank(seedFileOutlet.externalCode())
                    ? " outlets[" + i + "]" : " outlet '" + seedFileOutlet.externalCode() + "'");
            require(seedFileOutlet.externalCode(), "external_code", label, errors);
            require(seedFileOutlet.name(), "name", label, errors);
            if (seedFileOutlet.isDefault() == null) {
                errors.add(label + ": missing is_default");
            } else if (seedFileOutlet.isDefault()) {
                defaults++;
            }
            if (!isBlank(seedFileOutlet.externalCode()) && !externalCodes.add(seedFileOutlet.externalCode())) {
                errors.add(label + ": duplicate outlet external_code");
            }
        }
        if (defaults > 1) {
            errors.add(retailer + ": " + defaults + " default outlets, at most one allowed");
        }
    }

    private void validateProducts(List<SeedFile.Product> seedFileProducts, Set<String> retailerCodes,
                                  List<String> errors) {
        if (seedFileProducts == null || seedFileProducts.isEmpty()) {
            errors.add("products: at least one product is required");
            return;
        }
        Set<String> slugs = new HashSet<>();
        Map<String, String> listingOwners = new HashMap<>();
        for (int i = 0; i < seedFileProducts.size(); i++) {
            SeedFile.Product seedFileProduct = seedFileProducts.get(i);
            if (seedFileProduct == null) {
                errors.add("products[" + i + "]: empty entry");
                continue;
            }
            String label = isBlank(seedFileProduct.slug())
                    ? "products[" + i + "]" : "product '" + seedFileProduct.slug() + "'";
            if (require(seedFileProduct.slug(), "slug", label, errors)) {
                if (!SLUG.matcher(seedFileProduct.slug()).matches()) {
                    errors.add(label + ": slug must be lowercase ASCII [a-z0-9-]");
                }
                if (!slugs.add(seedFileProduct.slug())) {
                    errors.add(label + ": duplicate product slug");
                }
            }
            require(seedFileProduct.name(), "name", label, errors);
            if (seedFileProduct.unitType() == null) {
                errors.add(label + ": missing unit_type");
            }
            if (require(seedFileProduct.category(), "category", label, errors)
                    && !SLUG.matcher(seedFileProduct.category()).matches()) {
                errors.add(label + ": category '" + seedFileProduct.category() + "' must be lowercase ASCII [a-z0-9-]");
            }
            if (seedFileProduct.priceIndexCode() != null
                    && !PRICE_INDEX_CODE.matcher(seedFileProduct.priceIndexCode()).matches()) {
                errors.add(label + ": price_index_code '" + seedFileProduct.priceIndexCode() + "' must be 2 to 5 digits");
            }
            validateListings(seedFileProduct.retailers(), label, retailerCodes, listingOwners, errors);
        }
    }

    private void validateListings(Map<String, SeedFile.Listing> seedFileListingsByRetailerCode, String product,
                                  Set<String> retailerCodes, Map<String, String> listingOwners, List<String> errors) {
        if (seedFileListingsByRetailerCode == null || seedFileListingsByRetailerCode.isEmpty()) {
            errors.add(product + ": at least one retailer listing is required");
            return;
        }
        for (Map.Entry<String, SeedFile.Listing> entry : seedFileListingsByRetailerCode.entrySet()) {
            String code = entry.getKey();
            SeedFile.Listing seedFileListing = entry.getValue();
            String label = product + " retailer '" + code + "'";
            if (!retailerCodes.contains(code)) {
                errors.add(label + ": retailer code is not declared under retailers");
            }
            if (seedFileListing == null) {
                errors.add(label + ": empty entry");
                continue;
            }
            if (require(seedFileListing.externalId(), "external_id", label, errors)) {
                if (WHITESPACE.matcher(seedFileListing.externalId()).find()) {
                    errors.add(label + ": external_id '" + seedFileListing.externalId() + "' contains whitespace");
                }
                String owner = listingOwners.putIfAbsent(code + "\u0000" + seedFileListing.externalId(), product);
                if (owner != null) {
                    errors.add(label + ": duplicate (" + code + ", " + seedFileListing.externalId()
                            + "), already used by " + owner);
                }
            }
            require(seedFileListing.url(), "url", label, errors);
        }
    }

    private static boolean require(String value, String field, String label, List<String> errors) {
        if (isBlank(value)) {
            errors.add(label + ": missing " + field);
            return false;
        }
        return true;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
