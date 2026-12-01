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
    // Rejected, never trimmed: external_id is stored exactly as written.
    private static final Pattern WHITESPACE = Pattern.compile("\\s", Pattern.UNICODE_CHARACTER_CLASS);

    void validate(SeedFile file, String source) {
        List<String> errors = new ArrayList<>();
        Set<String> retailerCodes = validateRetailers(file.retailers(), errors);
        validateProducts(file.products(), retailerCodes, errors);

        if (!errors.isEmpty()) {
            throw new InvalidSeedException("Seed file " + source + " is invalid:\n - "
                    + String.join("\n - ", errors), null);
        }
    }

    private Set<String> validateRetailers(List<SeedFile.Retailer> retailers, List<String> errors) {
        Set<String> codes = new HashSet<>();
        if (retailers == null || retailers.isEmpty()) {
            errors.add("retailers: at least one retailer is required");
            return codes;
        }
        for (int i = 0; i < retailers.size(); i++) {
            SeedFile.Retailer r = retailers.get(i);
            if (r == null) {
                errors.add("retailers[" + i + "]: empty entry");
                continue;
            }
            String label = isBlank(r.code()) ? "retailers[" + i + "]" : "retailer '" + r.code() + "'";
            require(r.code(), "code", label, errors);
            require(r.name(), "name", label, errors);
            require(r.websiteUrl(), "website_url", label, errors);
            if (!isBlank(r.code()) && !codes.add(r.code())) {
                errors.add(label + ": duplicate retailer code");
            }
            validateOutlets(r.outlets(), label, errors);
        }
        return codes;
    }

    private void validateOutlets(List<SeedFile.Outlet> outlets, String retailer, List<String> errors) {
        if (outlets == null || outlets.isEmpty()) {
            errors.add(retailer + ": at least one outlet is required");
            return;
        }
        Set<String> externalCodes = new HashSet<>();
        int defaults = 0;
        for (int i = 0; i < outlets.size(); i++) {
            SeedFile.Outlet o = outlets.get(i);
            if (o == null) {
                errors.add(retailer + " outlets[" + i + "]: empty entry");
                continue;
            }
            String label = retailer + (isBlank(o.externalCode())
                    ? " outlets[" + i + "]" : " outlet '" + o.externalCode() + "'");
            require(o.externalCode(), "external_code", label, errors);
            require(o.name(), "name", label, errors);
            if (o.isDefault() == null) {
                errors.add(label + ": missing is_default");
            } else if (o.isDefault()) {
                defaults++;
            }
            if (!isBlank(o.externalCode()) && !externalCodes.add(o.externalCode())) {
                errors.add(label + ": duplicate outlet external_code");
            }
        }
        if (defaults > 1) {
            errors.add(retailer + ": " + defaults + " default outlets, at most one allowed");
        }
    }

    private void validateProducts(List<SeedFile.Product> products, Set<String> retailerCodes, List<String> errors) {
        if (products == null || products.isEmpty()) {
            errors.add("products: at least one product is required");
            return;
        }
        Set<String> slugs = new HashSet<>();
        Map<String, String> listingOwners = new HashMap<>();
        for (int i = 0; i < products.size(); i++) {
            SeedFile.Product p = products.get(i);
            if (p == null) {
                errors.add("products[" + i + "]: empty entry");
                continue;
            }
            String label = isBlank(p.slug()) ? "products[" + i + "]" : "product '" + p.slug() + "'";
            if (require(p.slug(), "slug", label, errors)) {
                if (!SLUG.matcher(p.slug()).matches()) {
                    errors.add(label + ": slug must be lowercase ASCII [a-z0-9-]");
                }
                if (!slugs.add(p.slug())) {
                    errors.add(label + ": duplicate product slug");
                }
            }
            require(p.name(), "name", label, errors);
            if (p.unitType() == null) {
                errors.add(label + ": missing unit_type");
            }
            if (require(p.category(), "category", label, errors) && !SLUG.matcher(p.category()).matches()) {
                errors.add(label + ": category '" + p.category() + "' must be lowercase ASCII [a-z0-9-]");
            }
            validateListings(p.retailers(), label, retailerCodes, listingOwners, errors);
        }
    }

    private void validateListings(Map<String, SeedFile.Listing> listings, String product, Set<String> retailerCodes,
                                  Map<String, String> listingOwners, List<String> errors) {
        if (listings == null || listings.isEmpty()) {
            errors.add(product + ": at least one retailer listing is required");
            return;
        }
        for (Map.Entry<String, SeedFile.Listing> entry : listings.entrySet()) {
            String code = entry.getKey();
            SeedFile.Listing listing = entry.getValue();
            String label = product + " retailer '" + code + "'";
            if (!retailerCodes.contains(code)) {
                errors.add(label + ": retailer code is not declared under retailers");
            }
            if (listing == null) {
                errors.add(label + ": empty entry");
                continue;
            }
            if (require(listing.externalId(), "external_id", label, errors)) {
                if (WHITESPACE.matcher(listing.externalId()).find()) {
                    errors.add(label + ": external_id '" + listing.externalId() + "' contains whitespace");
                }
                String owner = listingOwners.putIfAbsent(code + "\u0000" + listing.externalId(), product);
                if (owner != null) {
                    errors.add(label + ": duplicate (" + code + ", " + listing.externalId() + "), already used by "
                            + owner);
                }
            }
            require(listing.url(), "url", label, errors);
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
