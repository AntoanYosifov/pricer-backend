package com.antdevrealm.pricer_backend.catalog.seed;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.catalog.repository.CategoryRepository;
import com.antdevrealm.pricer_backend.catalog.repository.OutletRepository;
import com.antdevrealm.pricer_backend.catalog.repository.ProductRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerProductRepository;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerRepository;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

// Truncate, not rollback: the loader commits its own transaction, and the all-or-nothing tests
// need to see what a failed load left behind. After each test too: the container is shared, and
// the rollback-based classes expect empty tables.
@IntegrationTest
@ExtendWith(OutputCaptureExtension.class)
class SeedLoaderTest {

    private static final List<String> SEED_TABLES =
            List.of("retailer", "outlet", "category", "product", "retailer_product");

    @Autowired
    SeedLoader loader;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    RetailerRepository retailerRepo;

    @Autowired
    OutletRepository outletRepo;

    @Autowired
    CategoryRepository categoryRepo;

    @Autowired
    ProductRepository productRepo;

    @Autowired
    RetailerProductRepository retailerProductRepo;

    @BeforeEach
    @AfterEach
    void truncate() {
        jdbc.execute("TRUNCATE retailer, outlet, category, product, retailer_product, ingestion_run, price_observation");
    }

    private void load(String name) {
        loader.load(new ClassPathResource("seed-loader/" + name));
    }

    private void loadAt(String name, Instant now) {
        SeedLoader loaderAtFixedTime = new SeedLoader(retailerRepo, outletRepo, categoryRepo, productRepo,
                retailerProductRepo, Clock.fixed(now, ZoneId.of("Europe/Vienna")));
        // Not a bean, so @Transactional does nothing here.
        transaction.executeWithoutResult(status ->
                loaderAtFixedTime.load(new ClassPathResource("seed-loader/" + name)));
    }

    // xmin is the id of the transaction that last wrote the row; any UPDATE changes it, even one
    // that writes identical values.
    private Map<String, String> rowVersions() {
        return SEED_TABLES.stream()
                .flatMap(t -> jdbc.queryForList("SELECT id::text AS id, xmin::text AS v FROM " + t).stream())
                .collect(Collectors.toMap(r -> (String) r.get("id"), r -> (String) r.get("v")));
    }

    private List<String> removedProducts() {
        return jdbc.queryForList("SELECT slug FROM product WHERE removed_from_seed_at IS NOT NULL ORDER BY slug",
                String.class);
    }

    private List<String> removedListings() {
        return jdbc.queryForList("SELECT external_id FROM retailer_product WHERE removed_from_seed_at IS NOT NULL "
                + "ORDER BY external_id", String.class);
    }

    private List<Map<String, Object>> priceRows() {
        return jdbc.queryForList("SELECT xmin::text AS version, * FROM price_observation ORDER BY id");
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    @Test
    void firstLoadCreatesEverything() {
        load("initial.yaml");

        assertThat(jdbc.queryForList("SELECT code, name, website_url FROM retailer"))
                .extracting(r -> r.get("code"), r -> r.get("name"), r -> r.get("website_url"))
                .containsExactly(tuple("spar", "SPAR", "https://www.spar.at"));
        assertThat(jdbc.queryForList("SELECT external_code, name, is_default FROM outlet ORDER BY external_code"))
                .extracting(r -> r.get("external_code"), r -> r.get("name"), r -> r.get("is_default"))
                .containsExactly(tuple("1234", "SPAR Wien", false), tuple("8999", "SPAR national", true));
        assertThat(jdbc.queryForList("SELECT slug, name FROM category ORDER BY slug"))
                .extracting(r -> r.get("slug"), r -> r.get("name"))
                .containsExactly(tuple("butter", "butter"), tuple("obst", "obst"));
        assertThat(jdbc.queryForList("""
                SELECT p.slug, p.name, p.unit_type, c.slug AS category
                FROM product p JOIN category c ON c.id = p.category_id ORDER BY p.slug"""))
                .extracting(r -> r.get("slug"), r -> r.get("name"), r -> r.get("unit_type"), r -> r.get("category"))
                .containsExactly(tuple("bananen", "Bananen", "WEIGHT", "obst"),
                        tuple("butter", "Butter", "WEIGHT", "butter"));
        assertThat(jdbc.queryForList("""
                SELECT r.code, rp.external_id, rp.url, p.slug
                FROM retailer_product rp JOIN retailer r ON r.id = rp.retailer_id
                JOIN product p ON p.id = rp.product_id ORDER BY p.slug"""))
                .extracting(r -> r.get("code"), r -> r.get("external_id"), r -> r.get("url"), r -> r.get("slug"))
                .containsExactly(tuple("spar", "6942526", "https://www.spar.at/bananen", "bananen"),
                        tuple("spar", "2020001016297", "https://www.spar.at/butter", "butter"));
    }

    @Test
    void reloadWithAnUnchangedFileWritesNothing() {
        load("initial.yaml");
        Map<String, String> before = rowVersions();

        load("initial.yaml");

        assertThat(rowVersions()).isEqualTo(before);
    }

    @Test
    void reloadOverwritesWithTheYamlValues() {
        load("initial.yaml");

        load("changed.yaml");

        assertThat(jdbc.queryForMap("SELECT name, website_url FROM retailer"))
                .containsEntry("name", "SPAR Österreich").containsEntry("website_url", "https://www.spar.at/neu");
        assertThat(jdbc.queryForList("SELECT external_code, name, is_default FROM outlet ORDER BY external_code"))
                .as("outlet name is overwritten; is_default is set only on create")
                .extracting(r -> r.get("external_code"), r -> r.get("name"), r -> r.get("is_default"))
                .containsExactly(tuple("1234", "SPAR Wien", false), tuple("8999", "SPAR Österreich national", true));
        assertThat(jdbc.queryForMap("""
                SELECT p.name, c.slug AS category, c.name AS category_name
                FROM product p JOIN category c ON c.id = p.category_id WHERE p.slug = 'butter'"""))
                .containsEntry("name", "Teebutter")
                .containsEntry("category", "milchprodukte")
                .containsEntry("category_name", "milchprodukte");
        assertThat(jdbc.queryForList("""
                SELECT rp.external_id, rp.url, p.slug
                FROM retailer_product rp JOIN product p ON p.id = rp.product_id ORDER BY rp.external_id"""))
                .extracting(r -> r.get("external_id"), r -> r.get("url"), r -> r.get("slug"))
                .containsExactly(
                        tuple("1111111", "https://www.spar.at/bananen-neu", "bananen"),
                        tuple("2020001016297", "https://www.spar.at/teebutter", "butter"),
                        tuple("6942526", "https://www.spar.at/bananen", "bio-bananen"));
    }

    @Test
    void productRemovedFromTheYamlIsKeptMarkedAndLogged(CapturedOutput output) {
        load("initial.yaml");
        Set<String> before = rowVersions().keySet();

        load("removed.yaml");

        assertThat(rowVersions().keySet()).isEqualTo(before);
        assertThat(removedProducts()).containsExactly("bananen");
        assertThat(removedListings()).containsExactly("6942526");
        assertThat(output.getOut())
                .contains("WARN")
                .contains("Product 'bananen' is in the database but not in")
                .contains("Retailer product (spar, 6942526) is in the database but not in the seed");
    }

    @Test
    void aMarkKeepsItsFirstTimeAndAnUnchangedFileWritesNothing() {
        Instant firstMissing = Instant.parse("2026-12-25T06:00:00Z");
        load("initial.yaml");
        loadAt("removed.yaml", firstMissing);
        Map<String, String> before = rowVersions();

        loadAt("removed.yaml", firstMissing.plus(Duration.ofDays(1)));

        assertThat(rowVersions()).isEqualTo(before);
        assertThat(jdbc.queryForList("""
                SELECT removed_from_seed_at FROM product WHERE slug = 'bananen'
                UNION ALL SELECT removed_from_seed_at FROM retailer_product WHERE external_id = '6942526'""",
                Timestamp.class)).extracting(Timestamp::toInstant).containsExactly(firstMissing, firstMissing);
    }

    @Test
    void aProductBackInTheYamlLosesItsMarkAndKeepsItsPrices() {
        load("initial.yaml");
        jdbc.update("""
                INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, price)
                SELECT rp.id, o.id, DATE '2026-12-25', now(), 'OK', 1.79
                FROM retailer_product rp JOIN outlet o ON o.retailer_id = rp.retailer_id AND o.is_default""");
        List<Map<String, Object>> prices = priceRows();

        load("removed.yaml");
        assertThat(priceRows()).hasSize(2).isEqualTo(prices);

        load("initial.yaml");
        assertThat(priceRows()).isEqualTo(prices);
        assertThat(removedProducts()).isEmpty();
        assertThat(removedListings()).isEmpty();
    }

    @Test
    void aFileThatFailsMarksNothing() {
        load("initial.yaml");
        Map<String, String> before = rowVersions();

        assertThatThrownBy(() -> load("products-removed-then-fails.yaml")).isInstanceOf(InvalidSeedException.class);

        assertThat(rowVersions()).isEqualTo(before);
    }

    @Test
    void invalidYamlWritesNothing() {
        assertThatThrownBy(() -> load("invalid.yaml"))
                .isExactlyInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("product 'eier'")
                .hasMessageContaining("duplicate product slug");

        SEED_TABLES.forEach(t -> assertThat(count(t)).as(t).isZero());
    }

    @Test
    void changedUnitTypeFailsNamingTheProductAndWritesNothing() {
        load("initial.yaml");
        Map<String, String> before = rowVersions();

        assertThatThrownBy(() -> load("unit-type-changed.yaml"))
                .isExactlyInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("product 'butter'")
                .hasMessageContaining("VOLUME")
                .hasMessageContaining("WEIGHT");

        assertThat(rowVersions()).as("no row added, none changed").isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT unit_type FROM product WHERE slug = 'butter'", String.class))
                .isEqualTo("WEIGHT");
    }

    @Test
    void realSeedFileLoads() {
        loader.load(new ClassPathResource("seed/products.yaml"));

        assertThat(count("retailer_product")).isEqualTo(count("product")).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outlet WHERE is_default", Integer.class)).isOne();
    }

    // ---- adversarial additions (qa-tester, issue #14) ----

    @Test
    void realSeedFileReloadWritesNothing() {
        loader.load(new ClassPathResource("seed/products.yaml"));
        Map<String, String> before = rowVersions();

        loader.load(new ClassPathResource("seed/products.yaml"));

        assertThat(rowVersions()).isEqualTo(before);
    }

    @Test
    void reloadWithAnUnchangedFileLogsNoRemovalWarning(CapturedOutput output) {
        load("initial.yaml");

        load("initial.yaml");

        assertThat(output.getOut()).doesNotContain("is in the database but not in").doesNotContain("is_default is");
    }

    @Test
    void thePriceIndexCodeFollowsTheYamlEvenWhenItIsRemoved() {
        load("initial.yaml");
        assertThat(priceIndexCodes()).containsExactly(tuple("bananen", "01161"), tuple("butter", "01152"));

        load("changed.yaml");
        assertThat(priceIndexCodes()).containsExactly(tuple("bananen", null), tuple("bio-bananen", "01169"),
                tuple("butter", "0115"));
    }

    // qa-tester, issue #66: nothing but the code differs between these loads.
    @Test
    void aCodeOnlyChangeIsWrittenAndOnlyToThatProduct() throws IOException {
        String initial = new ClassPathResource("seed-loader/initial.yaml").getContentAsString(StandardCharsets.UTF_8);
        String butterLine = "price_index_code: \"01152\"";
        assertThat(initial).contains(butterLine);
        load("initial.yaml");
        Map<String, String> before = rowVersions();
        String butterId = jdbc.queryForObject("SELECT id::text FROM product WHERE slug = 'butter'", String.class);

        loader.load(new ByteArrayResource(initial.replace(butterLine, "price_index_code: \"01145\"")
                .getBytes(StandardCharsets.UTF_8)));

        assertThat(priceIndexCodes()).containsExactly(tuple("bananen", "01161"), tuple("butter", "01145"));
        assertThat(rowVersions().entrySet().stream().filter(row -> !row.getValue().equals(before.get(row.getKey())))
                .map(Map.Entry::getKey)).containsExactly(butterId);

        loader.load(new ByteArrayResource(initial.replace(butterLine, "").getBytes(StandardCharsets.UTF_8)));
        assertThat(priceIndexCodes()).containsExactly(tuple("bananen", "01161"), tuple("butter", null));

        load("initial.yaml");
        assertThat(priceIndexCodes()).containsExactly(tuple("bananen", "01161"), tuple("butter", "01152"));
    }

    private List<Tuple> priceIndexCodes() {
        return jdbc.query("SELECT slug, price_index_code FROM product ORDER BY slug",
                (row, rowNumber) -> tuple(row.getString("slug"), row.getString("price_index_code")));
    }

    @Test
    void aDifferingIsDefaultOnAnExistingOutletIsLoggedAndLeftUnchanged(CapturedOutput output) {
        load("initial.yaml");

        load("changed.yaml");

        assertThat(jdbc.queryForList("SELECT external_code FROM outlet WHERE is_default", String.class))
                .containsExactly("8999");
        assertThat(output.getOut())
                .contains("Retailer 'spar' outlet '8999': is_default is false in")
                .contains("Retailer 'spar' outlet '1234': is_default is true in");
    }

    @Test
    void movingAListingToAProductWithAnotherUnitTypeFailsNamingItAndWritesNothing() {
        load("initial.yaml");
        Map<String, String> before = rowVersions();

        assertThatThrownBy(() -> load("listing-moved-to-other-unit-type.yaml"))
                .isExactlyInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("(spar, 6942526)")
                .hasMessageContaining("'bananen' (WEIGHT)")
                .hasMessageContaining("'bananen-stueck' (PIECE)");

        assertThat(rowVersions()).isEqualTo(before);
    }

    @Test
    void aNewNonDefaultOutletNextToAnExistingDefaultIsCreated() {
        load("initial.yaml");

        load("outlet-added.yaml");

        assertThat(jdbc.queryForList("SELECT external_code, is_default FROM outlet ORDER BY external_code"))
                .extracting(r -> r.get("external_code"), r -> r.get("is_default"))
                .containsExactly(tuple("1234", false), tuple("5556", false), tuple("8999", true));
    }

    @Test
    void unitTypeFailureRollsBackOverwritesMadeBeforeItWasDetected() {
        load("initial.yaml");
        Map<String, String> before = rowVersions();

        assertThatThrownBy(() -> load("rollback-after-writes.yaml"))
                .isExactlyInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("product 'bananen'")
                .hasMessageContaining("PIECE")
                .hasMessageContaining("WEIGHT");

        assertThat(rowVersions()).as("no row added, none touched").isEqualTo(before);
        assertThat(jdbc.queryForMap("SELECT name, website_url FROM retailer"))
                .containsEntry("name", "SPAR").containsEntry("website_url", "https://www.spar.at");
        assertThat(jdbc.queryForObject("SELECT name FROM product WHERE slug = 'butter'", String.class))
                .isEqualTo("Butter");
        assertThat(jdbc.queryForObject("SELECT url FROM retailer_product WHERE external_id = '2020001016297'",
                String.class)).isEqualTo("https://www.spar.at/butter");
        assertThat(count("category")).isEqualTo(2);
    }

    @Test
    void invalidFileOverExistingDataLeavesTheDatabaseUntouched() {
        load("initial.yaml");
        Map<String, String> before = rowVersions();

        assertThatThrownBy(() -> load("invalid-over-existing.yaml"))
                .isExactlyInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("product 'Bad_Slug'");

        assertThat(rowVersions()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT name FROM retailer", String.class)).isEqualTo("SPAR");
    }

    @Test
    void productsSharingANewCategoryCreateItOnce() {
        load("shared-category.yaml");

        assertThat(jdbc.queryForList("SELECT slug, name FROM category"))
                .extracting(r -> r.get("slug"), r -> r.get("name"))
                .containsExactly(tuple("kaese", "kaese"));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM product p JOIN category c ON c.id = p.category_id
                WHERE c.slug = 'kaese'""", Integer.class)).isEqualTo(3);

        Map<String, String> before = rowVersions();
        load("shared-category.yaml");
        assertThat(rowVersions()).isEqualTo(before);
    }

    @Test
    void externalIdsWithLeadingZerosAreStoredVerbatimAndStayDistinct() {
        load("leading-zeros.yaml");

        assertThat(jdbc.queryForList("SELECT external_id FROM retailer_product ORDER BY external_id", String.class))
                .containsExactlyInAnyOrder("1407969", "0001407969", "0000000000000", "1e5");
        assertThat(jdbc.queryForObject(
                "SELECT p.slug FROM retailer_product rp JOIN product p ON p.id = rp.product_id "
                        + "WHERE rp.external_id = '0001407969'", String.class)).isEqualTo("zero-padded");

        Map<String, String> before = rowVersions();
        load("leading-zeros.yaml");
        assertThat(rowVersions()).as("reload must match on the verbatim string, not create twins").isEqualTo(before);
    }

    @Test
    void swappingTwoExternalIdsBetweenProductsRemapsInPlace() {
        load("initial.yaml");
        Map<String, String> idsBefore = jdbc.queryForList("SELECT id::text AS id, external_id FROM retailer_product")
                .stream().collect(Collectors.toMap(r -> (String) r.get("external_id"), r -> (String) r.get("id")));

        load("swapped.yaml");

        assertThat(count("retailer_product")).isEqualTo(2);
        assertThat(jdbc.queryForList("""
                SELECT rp.id::text AS id, rp.external_id, p.slug
                FROM retailer_product rp JOIN product p ON p.id = rp.product_id ORDER BY p.slug"""))
                .extracting(r -> r.get("external_id"), r -> r.get("slug"), r -> r.get("id"))
                .containsExactly(
                        tuple("2020001016297", "bananen", idsBefore.get("2020001016297")),
                        tuple("6942526", "butter", idsBefore.get("6942526")));
    }

    @Test
    void overwriteKeepsCatalogFilledColumnsAndCreatedAt() {
        load("initial.yaml");
        jdbc.update("""
                UPDATE retailer_product SET name = 'Teebutter', brand = 'S-BUDGET', pack_size = 0.250,
                    pack_unit = 'KG', base_factor = 0.2500, catalog_refreshed_at = now()
                WHERE external_id = '2020001016297'""");
        jdbc.update("UPDATE product SET ean = '9000000000001' WHERE slug = 'butter'");
        Map<String, Object> rpBefore = jdbc.queryForMap(
                "SELECT name, brand, pack_size, pack_unit, base_factor, catalog_refreshed_at, created_at "
                        + "FROM retailer_product WHERE external_id = '2020001016297'");
        Map<String, Object> productBefore = jdbc.queryForMap("SELECT created_at FROM product WHERE slug = 'butter'");
        Map<String, Object> retailerBefore = jdbc.queryForMap("SELECT created_at FROM retailer");

        load("changed.yaml");

        assertThat(jdbc.queryForMap(
                "SELECT name, brand, pack_size, pack_unit, base_factor, catalog_refreshed_at, created_at "
                        + "FROM retailer_product WHERE external_id = '2020001016297'"))
                .as("only url/product are YAML-owned; the catalog refresh owns the rest")
                .isEqualTo(rpBefore);
        assertThat(jdbc.queryForObject("SELECT url FROM retailer_product WHERE external_id = '2020001016297'",
                String.class)).isEqualTo("https://www.spar.at/teebutter");
        assertThat(jdbc.queryForObject("SELECT ean FROM product WHERE slug = 'butter'", String.class))
                .isEqualTo("9000000000001");
        assertThat(jdbc.queryForMap("SELECT created_at FROM product WHERE slug = 'butter'")).isEqualTo(productBefore);
        assertThat(jdbc.queryForMap("SELECT created_at FROM retailer")).isEqualTo(retailerBefore);
    }

    @Test
    void anExistingCategoryNameIsNotOverwrittenOnReload() {
        load("initial.yaml");
        jdbc.update("UPDATE category SET name = 'Butter und Fette' WHERE slug = 'butter'");

        load("initial.yaml");

        assertThat(jdbc.queryForObject("SELECT name FROM category WHERE slug = 'butter'", String.class))
                .isEqualTo("Butter und Fette");
    }

    @Test
    void anOutletRemovedFromTheYamlIsKept() {
        load("initial.yaml");
        Map<String, String> before = rowVersions();

        load("outlet-removed.yaml");

        assertThat(rowVersions()).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT external_code FROM outlet ORDER BY external_code", String.class))
                .containsExactly("1234", "8999");
    }

    @Test
    void aRetailerProductDroppedFromAKeptProductIsKeptMarkedAndLogged(CapturedOutput output) {
        load("initial.yaml");

        load("listing-moved-to-other-retailer.yaml");

        assertThat(jdbc.queryForObject("""
                SELECT p.slug FROM retailer_product rp JOIN retailer r ON r.id = rp.retailer_id
                JOIN product p ON p.id = rp.product_id
                WHERE r.code = 'spar' AND rp.external_id = '2020001016297'""", String.class))
                .as("the old spar listing keeps its row and its product").isEqualTo("butter");
        assertThat(jdbc.queryForObject("""
                SELECT p.slug FROM retailer_product rp JOIN retailer r ON r.id = rp.retailer_id
                JOIN product p ON p.id = rp.product_id
                WHERE r.code = 'billa' AND rp.external_id = 'B-1'""", String.class)).isEqualTo("butter");
        assertThat(removedListings()).containsExactly("2020001016297");
        assertThat(removedProducts()).isEmpty();
        assertThat(output.getOut())
                .contains("Retailer product (spar, 2020001016297) is in the database but not in the seed")
                .doesNotContain("Product 'butter' is in the database but not in");
    }

    @Test
    void aRetailerRemovedFromTheYamlKeepsItsRowsAndEveryRemovedEntryIsMarkedAndLogged(CapturedOutput output) {
        load("initial.yaml");
        Set<String> before = rowVersions().keySet();

        load("other-retailer-only.yaml");

        assertThat(rowVersions().keySet()).as("every pre-existing row kept").containsAll(before);
        assertThat(removedProducts()).containsExactly("bananen", "butter");
        assertThat(removedListings()).containsExactly("2020001016297", "6942526");
        assertThat(jdbc.queryForList("SELECT code FROM retailer ORDER BY code", String.class))
                .containsExactly("billa", "spar");
        assertThat(output.getOut())
                .contains("Product 'butter' is in the database but not in")
                .contains("Product 'bananen' is in the database but not in")
                .contains("Retailer product (spar, 2020001016297) is in the database but not in the seed")
                .contains("Retailer product (spar, 6942526) is in the database but not in the seed");
    }

    @Test
    void aNewDefaultOutletNextToAnExistingDefaultFailsNamingItAndWritesNothing() {
        load("initial.yaml");
        Map<String, String> before = rowVersions();

        assertThatThrownBy(() -> load("default-outlet-moved.yaml"))
                .isExactlyInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("retailer 'spar' outlet '5555'")
                .hasMessageContaining("second default next to '8999'");

        assertThat(rowVersions()).isEqualTo(before);
        assertThat(jdbc.queryForList("SELECT external_code FROM outlet WHERE is_default", String.class))
                .containsExactly("8999");
    }

    @Test
    void aMissingSeedResourceFailsNamingTheResourceAndWritesNothing() {
        assertThatThrownBy(() -> load("does-not-exist.yaml"))
                .hasMessageContaining("does-not-exist.yaml");

        SEED_TABLES.forEach(t -> assertThat(count(t)).as(t).isZero());
    }
}
