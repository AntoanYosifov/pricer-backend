package com.antdevrealm.pricer_backend.catalog.seed;

import com.antdevrealm.pricer_backend.catalog.enums.UnitType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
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
        return new SeedFile.Product(slug, "Name", UnitType.WEIGHT, category, null,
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
        assertThat(file.products()).hasSize(73).allSatisfy(product ->
                assertThat(product.priceIndexCode()).as(product.slug()).matches("01\\d{3}"));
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
        SeedFile.Product billa = new SeedFile.Product("butter", "Butter", UnitType.WEIGHT, "butter", null,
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
        SeedFile.Product bare = new SeedFile.Product(null, null, null, null, null,
                Map.of("spar", new SeedFile.Listing("1", "https://www.spar.at/x")));

        assertInvalid(file(bare), "products[0]: missing slug", "products[0]: missing name",
                "products[0]: missing unit_type", "products[0]: missing category");
    }

    @Test
    void rejectsMissingListingFields() {
        SeedFile.Product p = new SeedFile.Product("a", "A", UnitType.WEIGHT, "x", null,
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
    void rejectsAnExternalIdContainingUnicodeWhitespace() {
        assertInvalid(file(product("a", "x", "1407969\u00A0"), product("b", "x", "1407970\u2003")),
                "product 'a' retailer 'spar': external_id '1407969\u00A0' contains whitespace",
                "product 'b' retailer 'spar': external_id '1407970\u2003' contains whitespace");
    }

    @Test
    void rejectsAProductWithoutListings() {
        assertInvalid(file(new SeedFile.Product("a", "A", UnitType.WEIGHT, "x", null, Map.of())),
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

    @ParameterizedTest
    @ValueSource(strings = {"", "1", "011520", "01.1.5.2", "0115x", " 01152", "01152\n", "٠١١٥٢"})
    void rejectsAPriceIndexCodeThatIsNotTwoToFiveDigits(String priceIndexCode) {
        assertInvalid(file(new SeedFile.Product("a", "A", UnitType.WEIGHT, "x", priceIndexCode,
                Map.of("spar", new SeedFile.Listing("1", "https://www.spar.at/x")))), "product 'a': price_index_code");
    }

    @ParameterizedTest
    @ValueSource(strings = {"01", "0115", "01152"})
    void acceptsAPriceIndexCode(String priceIndexCode) {
        assertThatCode(() -> validator.validate(file(new SeedFile.Product("a", "A", UnitType.WEIGHT, "x", priceIndexCode,
                Map.of("spar", new SeedFile.Listing("1", "https://www.spar.at/x")))), "test.yaml"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsEmptyListEntries() {
        List<SeedFile.Product> products = new ArrayList<>();
        products.add(null);
        Map<String, SeedFile.Listing> listings = new LinkedHashMap<>();
        listings.put("spar", null);
        products.add(new SeedFile.Product("a", "A", UnitType.WEIGHT, "x", null, listings));

        assertInvalid(new SeedFile(List.of(spar(outlet("8999", true))), products),
                "products[0]: empty entry", "product 'a' retailer 'spar': empty entry");
    }

    @Test
    void reportsEveryErrorAtOnce() {
        assertInvalid(file(product("Bad Slug", "ok", "1"), product("ok", "Bad Category", "1")),
                "slug must be lowercase ASCII", "category 'Bad Category'", "duplicate (spar, 1)");
    }

    // ---- adversarial additions (qa-tester, issue #14) ----

    @ParameterizedTest
    @ValueSource(strings = {"butter\n", "Butter", "BUTTER", "but ter", "but_ter", "but.ter", "butter!", "käse",
            "butter ", "бутер", "butter/x", "../etc", "ｂｕｔｔｅｒ", "butter\r\n", "٣"})
    void rejectsAProductSlugOutsideLowercaseAsciiDigitsAndDash(String slug) {
        assertInvalid(file(product(slug, "ok", "1")), "slug must be lowercase ASCII");
    }

    @ParameterizedTest
    @ValueSource(strings = {"butter\n", "Butter", "but ter", "but_ter", "käse", "butter ", "ｂｕｔｔｅｒ", "٣"})
    void rejectsACategorySlugOutsideLowercaseAsciiDigitsAndDash(String category) {
        assertInvalid(file(product("ok", category, "1")), "product 'ok'", "category");
    }

    @ParameterizedTest
    @ValueSource(strings = {"butter", "a", "0", "007", "a-b-c", "milch-3-5", "-", "1-1"})
    void acceptsLowercaseAsciiDigitsAndDashSlugs(String slug) {
        assertThatCode(() -> validator.validate(file(product(slug, slug, "1")), "test.yaml"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAnEmptyProductSlugAsMissing() {
        assertInvalid(file(product("", "x", "1")), "products[0]: missing slug");
    }

    @Test
    void rejectsABlankCategoryAsMissing() {
        assertInvalid(file(product("a", " ", "1")), "product 'a': missing category");
    }

    @Test
    void anExternalIdIsOnlyUniquePerRetailer() {
        SeedFile.Retailer billa = new SeedFile.Retailer("billa", "BILLA", "https://www.billa.at",
                List.of(outlet("online", true)));
        SeedFile.Product onBilla = new SeedFile.Product("b", "B", UnitType.WEIGHT, "x", null,
                Map.of("billa", new SeedFile.Listing("1407969", "https://www.billa.at/b")));

        assertThatCode(() -> validator.validate(
                file(List.of(spar(outlet("8999", true)), billa), product("a", "x", "1407969"), onBilla), "test.yaml"))
                .doesNotThrowAnyException();
    }

    @Test
    void oneDefaultOutletPerRetailerIsNotOneDefaultOutletOverall() {
        SeedFile.Retailer billa = new SeedFile.Retailer("billa", "BILLA", "https://www.billa.at",
                List.of(outlet("online", true)));

        assertThatCode(() -> validator.validate(
                file(List.of(spar(outlet("8999", true)), billa), product("a", "x", "1")), "test.yaml"))
                .doesNotThrowAnyException();
    }

    @Test
    void retailerCodeMatchingIsCaseSensitive() {
        SeedFile.Product upper = new SeedFile.Product("a", "A", UnitType.WEIGHT, "x", null,
                Map.of("SPAR", new SeedFile.Listing("1", "https://www.spar.at/x")));

        assertInvalid(file(upper), "product 'a' retailer 'SPAR'", "not declared under retailers");
    }

    @Test
    void doesNotMutateTheFileItValidates() {
        SeedFile file = file(product("Bad Slug", "ok", "1"));
        List<SeedFile.Product> productsBefore = List.copyOf(file.products());

        assertThatThrownBy(() -> validator.validate(file, "test.yaml")).isExactlyInstanceOf(InvalidSeedException.class);

        assertThat(file.products()).isEqualTo(productsBefore);
    }

    @Test
    void validatingTwiceGivesTheSameVerdict() {
        SeedFile bad = file(product("a", "x", "1"), product("b", "x", "1"));

        assertInvalid(bad, "duplicate (spar, 1)");
        assertInvalid(bad, "duplicate (spar, 1)");
    }

    @Test
    void rejectsAFileOfOnlyNullEntriesWithoutANullPointerException() {
        List<SeedFile.Retailer> retailers = new ArrayList<>();
        retailers.add(null);
        List<SeedFile.Product> products = new ArrayList<>();
        products.add(null);

        assertInvalid(new SeedFile(retailers, products), "retailers[0]: empty entry", "products[0]: empty entry");
    }

    @Test
    void rejectsANullOutletEntryWithoutANullPointerException() {
        List<SeedFile.Outlet> outlets = new ArrayList<>();
        outlets.add(null);
        outlets.add(outlet("8999", true));

        assertInvalid(file(List.of(spar(outlets.toArray(new SeedFile.Outlet[0]))), product("a", "x", "1")),
                "outlets[0]: empty entry");
    }
}
