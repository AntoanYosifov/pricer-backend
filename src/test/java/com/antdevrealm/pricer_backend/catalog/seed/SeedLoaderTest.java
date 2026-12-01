package com.antdevrealm.pricer_backend.catalog.seed;

import com.antdevrealm.pricer_backend.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

// Truncate, not rollback: the loader commits its own transaction, and the all-or-nothing tests
// need to see what a failed load left behind. After each test too: the container is shared, and
// the rollback-based classes expect empty tables.
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class SeedLoaderTest {

    private static final List<String> SEED_TABLES =
            List.of("retailer", "outlet", "category", "product", "retailer_product");

    @Autowired
    SeedLoader loader;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void truncate() {
        jdbc.execute("TRUNCATE retailer, outlet, category, product, retailer_product, ingestion_run, price_observation");
    }

    private void load(String name) {
        loader.load(new ClassPathResource("seed-loader/" + name));
    }

    // xmin is the id of the transaction that last wrote the row; any UPDATE changes it, even one
    // that writes identical values.
    private Map<String, String> rowVersions() {
        return SEED_TABLES.stream()
                .flatMap(t -> jdbc.queryForList("SELECT id::text AS id, xmin::text AS v FROM " + t).stream())
                .collect(Collectors.toMap(r -> (String) r.get("id"), r -> (String) r.get("v")));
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
    void productRemovedFromTheYamlIsKeptAndLogged(CapturedOutput output) {
        load("initial.yaml");
        Map<String, String> before = rowVersions();

        load("removed.yaml");

        assertThat(rowVersions()).isEqualTo(before);
        assertThat(output.getOut())
                .contains("WARN")
                .contains("Product 'bananen' is in the database but not in")
                .contains("Retailer product (spar, 6942526) is in the database but not in the seed");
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
}
