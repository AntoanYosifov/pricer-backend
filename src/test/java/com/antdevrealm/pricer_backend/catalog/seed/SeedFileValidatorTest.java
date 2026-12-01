package com.antdevrealm.pricer_backend.catalog.seed;

import com.antdevrealm.pricer_backend.catalog.model.UnitType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SeedFileValidatorTest {

    private final SeedFileValidator validator = new SeedFileValidator();

    private static SeedFile.Outlet outlet(String code, Boolean isDefault) {
        return new SeedFile.Outlet(code, "Outlet " + code, isDefault);
    }

    private static SeedFile.Retailer spar(SeedFile.Outlet... outlets) {
        return new SeedFile.Retailer("spar", "SPAR", "https://www.spar.at", Arrays.asList(outlets));
    }

    private static SeedFile.Product product(String slug, String category, String externalId) {
        return new SeedFile.Product(slug, "Name", UnitType.WEIGHT, category,
                Map.of("spar", new SeedFile.Listing(externalId, "https://www.spar.at/x")));
    }

    private static SeedFile file(List<SeedFile.Retailer> retailers, SeedFile.Product... products) {
        return new SeedFile(retailers, Arrays.asList(products));
    }

    private static SeedFile file(SeedFile.Product... products) {
        return file(List.of(spar(outlet("8999", true))), products);
    }

    private void assertInvalid(SeedFile file, String... messageParts) {
        assertThatThrownBy(() -> validator.validate(file, "test.yaml"))
                .isExactlyInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("test.yaml")
                .hasMessageContainingAll(messageParts);
    }

    @Test
    void realSeedFileIsValid() throws IOException {
        SeedFile file;
        try (InputStream in = getClass().getResourceAsStream("/seed/products.yaml")) {
            file = new SeedFileReader().read(in, "products.yaml");
        }

        assertThatCode(() -> validator.validate(file, "products.yaml")).doesNotThrowAnyException();
    }

    @Test
    void acceptsAMinimalValidFile() {
        assertThatCode(() -> validator.validate(file(product("butter", "butter", "1407969")), "test.yaml"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAProductSlugThatIsNotLowercaseAscii() {
        assertInvalid(file(product("Käse", "kaese", "1")), "product 'Käse'", "slug must be lowercase ASCII");
    }

    @Test
    void rejectsACategorySlugThatIsNotLowercaseAscii() {
        assertInvalid(file(product("kaese", "Käse Laib", "1")), "product 'kaese'", "category 'Käse Laib'");
    }

    @Test
    void rejectsADuplicateProductSlug() {
        assertInvalid(file(product("butter", "butter", "1"), product("butter", "butter", "2")),
                "product 'butter'", "duplicate product slug");
    }

    @Test
    void rejectsADuplicateRetailerAndExternalIdAcrossProducts() {
        assertInvalid(file(product("butter", "butter", "1407969"), product("teebutter", "butter", "1407969")),
                "product 'teebutter' retailer 'spar'", "duplicate (spar, 1407969)", "already used by product 'butter'");
    }

    @Test
    void treatsExternalIdsThatDifferOnlyInLeadingZerosAsDistinct() {
        assertThatCode(() -> validator.validate(
                file(product("a", "x", "1407969"), product("b", "x", "0001407969")), "test.yaml"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAProductReferencingAnUndeclaredRetailer() {
        SeedFile.Product billa = new SeedFile.Product("butter", "Butter", UnitType.WEIGHT, "butter",
                Map.of("billa", new SeedFile.Listing("1", "https://www.billa.at/x")));

        assertInvalid(file(billa), "product 'butter' retailer 'billa'", "not declared under retailers");
    }

    @Test
    void rejectsMoreThanOneDefaultOutletPerRetailer() {
        assertInvalid(file(List.of(spar(outlet("8999", true), outlet("1234", true))), product("a", "x", "1")),
                "retailer 'spar'", "2 default outlets");
    }

    @Test
    void acceptsARetailerWithoutADefaultOutlet() {
        assertThatCode(() -> validator.validate(
                file(List.of(spar(outlet("8999", false))), product("a", "x", "1")), "test.yaml"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsADuplicateRetailerCode() {
        assertInvalid(file(List.of(spar(outlet("8999", true)), spar(outlet("1", false))), product("a", "x", "1")),
                "retailer 'spar'", "duplicate retailer code");
    }

    @Test
    void rejectsADuplicateOutletWithinARetailer() {
        assertInvalid(file(List.of(spar(outlet("8999", true), outlet("8999", false))), product("a", "x", "1")),
                "retailer 'spar' outlet '8999'", "duplicate outlet external_code");
    }

    @Test
    void rejectsMissingRetailerFields() {
        SeedFile.Retailer bare = new SeedFile.Retailer(null, null, null, List.of(outlet("8999", true)));

        assertInvalid(file(List.of(bare), product("a", "x", "1")),
                "retailers[0]: missing code", "retailers[0]: missing name", "retailers[0]: missing website_url");
    }

    @Test
    void rejectsMissingOutletFields() {
        SeedFile.Outlet bare = new SeedFile.Outlet(null, null, null);

        assertInvalid(file(List.of(spar(bare)), product("a", "x", "1")),
                "outlets[0]: missing external_code", "outlets[0]: missing name", "outlets[0]: missing is_default");
    }

    @Test
    void rejectsMissingProductFields() {
        SeedFile.Product bare = new SeedFile.Product(null, null, null, null,
                Map.of("spar", new SeedFile.Listing("1", "https://www.spar.at/x")));

        assertInvalid(file(bare), "products[0]: missing slug", "products[0]: missing name",
                "products[0]: missing unit_type", "products[0]: missing category");
    }

    @Test
    void rejectsMissingListingFields() {
        SeedFile.Product p = new SeedFile.Product("a", "A", UnitType.WEIGHT, "x",
                Map.of("spar", new SeedFile.Listing(null, null)));

        assertInvalid(file(p), "product 'a' retailer 'spar': missing external_id",
                "product 'a' retailer 'spar': missing url");
    }

    @Test
    void treatsABlankStringAsMissing() {
        assertInvalid(file(product("a", "x", "   ")), "product 'a' retailer 'spar': missing external_id");
    }

    @Test
    void rejectsAnExternalIdContainingWhitespace() {
        assertInvalid(file(product("a", "x", " 1407969"), product("b", "x", "2020001016297\t")),
                "product 'a' retailer 'spar': external_id ' 1407969' contains whitespace",
                "product 'b' retailer 'spar': external_id '2020001016297\t' contains whitespace");
    }

    @Test
    void rejectsAProductWithoutListings() {
        assertInvalid(file(new SeedFile.Product("a", "A", UnitType.WEIGHT, "x", Map.of())),
                "product 'a': at least one retailer listing is required");
    }

    @Test
    void rejectsARetailerWithoutOutlets() {
        assertInvalid(file(List.of(spar()), product("a", "x", "1")), "retailer 'spar': at least one outlet");
    }

    @Test
    void rejectsMissingTopLevelLists() {
        assertInvalid(new SeedFile(null, null),
                "retailers: at least one retailer is required", "products: at least one product is required");
    }

    @Test
    void rejectsEmptyListEntries() {
        List<SeedFile.Product> products = new ArrayList<>();
        products.add(null);
        Map<String, SeedFile.Listing> listings = new LinkedHashMap<>();
        listings.put("spar", null);
        products.add(new SeedFile.Product("a", "A", UnitType.WEIGHT, "x", listings));

        assertInvalid(new SeedFile(List.of(spar(outlet("8999", true))), products),
                "products[0]: empty entry", "product 'a' retailer 'spar': empty entry");
    }

    @Test
    void reportsEveryErrorAtOnce() {
        assertInvalid(file(product("Bad Slug", "ok", "1"), product("ok", "Bad Category", "1")),
                "slug must be lowercase ASCII", "category 'Bad Category'", "duplicate (spar, 1)");
    }
}
