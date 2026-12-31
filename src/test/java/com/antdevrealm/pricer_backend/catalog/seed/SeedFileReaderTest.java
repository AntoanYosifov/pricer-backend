package com.antdevrealm.pricer_backend.catalog.seed;

import com.antdevrealm.pricer_backend.catalog.enums.UnitType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SeedFileReaderTest {

    private final SeedFileReader reader = new SeedFileReader();

    private static final String VALID = """
            retailers:
              - code: spar
                name: SPAR
                website_url: https://www.spar.at
                outlets:
                  - external_code: "8999"
                    name: SPAR national
                    is_default: true
            products:
              - slug: gouda
                name: Gouda
                unit_type: WEIGHT
                category: kaese
                retailers:
                  spar:
                    external_id: "%s"
                    url: https://www.spar.at/x
            """;

    private SeedFile read(String yaml) {
        return reader.read(new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)), "test.yaml");
    }

    @Test
    void realSeedFileParses() throws IOException {
        SeedFile file;
        try (InputStream in = getClass().getResourceAsStream("/seed/products.yaml")) {
            assertThat(in).as("seed/products.yaml on the classpath").isNotNull();
            file = reader.read(in, "products.yaml");
        }

        assertThat(file.retailers()).extracting(SeedFile.Retailer::code).containsExactly("spar");
        assertThat(file.retailers().getFirst().outlets())
                .singleElement()
                .satisfies(o -> {
                    assertThat(o.externalCode()).isEqualTo("8999");
                    assertThat(o.isDefault()).isTrue();
                });
        assertThat(file.products()).isNotEmpty();
        assertThat(file.products())
                .filteredOn(p -> p.slug().equals("gouda-geschnitten"))
                .singleElement()
                .satisfies(p -> assertThat(p.retailers().get("spar").externalId()).isEqualTo("1407969"));
    }

    @Test
    void everySparUrlInTheRealSeedFileEndsWithItsOwnArticleId() throws IOException {
        SeedFile file;
        try (InputStream in = getClass().getResourceAsStream("/seed/products.yaml")) {
            file = reader.read(in, "products.yaml");
        }

        assertThat(file.products()).allSatisfy(product -> {
            SeedFile.Listing listing = product.retailers().get("spar");
            assertThat(listing.url()).as(product.slug()).endsWith("-p" + listing.externalId());
        });
    }

    @Test
    void mapsSnakeCaseKeysOntoTheRecords() {
        SeedFile file = read(VALID.formatted("1407969"));

        SeedFile.Retailer spar = file.retailers().getFirst();
        assertThat(spar.websiteUrl()).isEqualTo("https://www.spar.at");
        SeedFile.Product gouda = file.products().getFirst();
        assertThat(gouda.unitType()).isEqualTo(UnitType.WEIGHT);
        assertThat(gouda.retailers().get("spar").url()).isEqualTo("https://www.spar.at/x");
    }

    @Test
    void keepsExternalIdExactlyAsWritten() {
        assertThat(read(VALID.formatted("0001407969")).products().getFirst().retailers().get("spar").externalId())
                .isEqualTo("0001407969");
        assertThat(read(VALID.formatted("2020001016297")).products().getFirst().retailers().get("spar").externalId())
                .isEqualTo("2020001016297");
    }

    @Test
    void rejectsAnUnquotedNumberForExternalId() {
        String yaml = VALID.formatted("x").replace("\"x\"", "1407969");

        assertThatThrownBy(() -> read(yaml))
                .isInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("test.yaml")
                .hasMessageContaining("Cannot coerce Integer")
                .hasMessageContaining("external_id");
    }

    @Test
    void rejectsAQuotedStringForIsDefault() {
        String yaml = VALID.formatted("1").replace("is_default: true", "is_default: \"true\"");

        assertThatThrownBy(() -> read(yaml))
                .isInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("Cannot coerce String")
                .hasMessageContaining("is_default");
    }

    // Jackson otherwise maps a number to the enum constant at that ordinal: 0 would load as WEIGHT.
    @ParameterizedTest
    @ValueSource(strings = {"0", "1", "2", "\"0\"", "\"2\""})
    void rejectsAnOrdinalForUnitType(String scalar) {
        String yaml = VALID.formatted("1").replace("unit_type: WEIGHT", "unit_type: " + scalar);

        assertThatThrownBy(() -> read(yaml))
                .as("unit_type: %s", scalar)
                .isExactlyInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("unit_type");
    }

    @Test
    void rejectsANumberForIsDefault() {
        String yaml = VALID.formatted("1").replace("is_default: true", "is_default: 1");

        assertThatThrownBy(() -> read(yaml))
                .isExactlyInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("Cannot coerce Integer")
                .hasMessageContaining("is_default");
    }

    @Test
    void namesTheLineAndColumnOfAParseError() {
        String yaml = VALID.formatted("1").replace("unit_type: WEIGHT", "unit_type: KG");

        assertThatThrownBy(() -> read(yaml))
                .isExactlyInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("unit_type")
                .hasMessageContaining("line 12, column 16");
    }

    @Test
    void rejectsAnUnknownKey() {
        String yaml = VALID.formatted("1").replace("url: https://www.spar.at/x", "ur1: https://www.spar.at/x");

        assertThatThrownBy(() -> read(yaml))
                .isInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("Unrecognized property \"ur1\"");
    }

    @Test
    void rejectsAnUnknownUnitType() {
        String yaml = VALID.formatted("1").replace("unit_type: WEIGHT", "unit_type: weight");

        assertThatThrownBy(() -> read(yaml))
                .isInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("\"weight\"")
                .hasMessageContaining("unit_type");
    }

    @Test
    void rejectsADuplicateKey() {
        String yaml = VALID.formatted("1").replace("name: Gouda", "name: Gouda\n    name: Edamer");

        assertThatThrownBy(() -> read(yaml))
                .isInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("Duplicate Object property \"name\"");
    }

    @Test
    void rejectsAnEmptyFile() {
        assertThatThrownBy(() -> read(""))
                .isInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("test.yaml")
                .hasMessageContaining("No content");
    }

    @Test
    void rejectsAFileThatIsOnlyADocumentMarker() {
        assertThatThrownBy(() -> read("---\n"))
                .isInstanceOf(InvalidSeedException.class)
                .hasMessage("Seed file test.yaml is empty");
    }

    @Test
    void leavesAMissingFieldAsNullForTheValidator() {
        String yaml = VALID.formatted("1").replace("    category: kaese\n", "");

        assertThat(read(yaml).products().getFirst().category()).isNull();
    }

    // ---- adversarial additions (qa-tester, issue #14) ----

    // Not every number-looking scalar is a YAML number: these parse as strings. Accepted on purpose,
    // because the id still comes out exactly as written.
    @ParameterizedTest
    @ValueSource(strings = {"0001407969", "0x1F", "007", "1_000", "+1", ".5", "0o17"})
    void keepsAnUnquotedNonNumericScalarExternalIdVerbatim(String scalar) {
        String yaml = VALID.formatted("x").replace("\"x\"", scalar);

        assertThat(read(yaml).products().getFirst().retailers().get("spar").externalId())
                .as("unquoted external_id: %s", scalar).isEqualTo(scalar);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1407969", "1e5", "1.5", "true", "2020001016297"})
    void rejectsAnUnquotedScalarThatIsUnambiguouslyANumberOrBooleanForExternalId(String scalar) {
        String yaml = VALID.formatted("x").replace("\"x\"", scalar);

        assertThatThrownBy(() -> read(yaml))
                .as("unquoted external_id: %s", scalar)
                .isInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("test.yaml")
                .hasMessageContaining("external_id");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1407969 ", " 1407969", "0001407969", "1e5", "true", "null", "~", "12 "})
    void keepsAQuotedExternalIdVerbatimIncludingWhitespaceAndLookalikes(String id) {
        assertThat(read(VALID.formatted(id)).products().getFirst().retailers().get("spar").externalId())
                .isEqualTo(id);
    }

    @Test
    void readsSingleQuotedExternalIdVerbatim() {
        String yaml = VALID.formatted("x").replace("\"x\"", "'0001407969'");

        assertThat(read(yaml).products().getFirst().retailers().get("spar").externalId()).isEqualTo("0001407969");
    }

    @Test
    void readsAWindowsLineEndingFileTheSameAsAUnixOne() {
        SeedFile unix = read(VALID.formatted("0001407969"));
        SeedFile windows = read(VALID.formatted("0001407969").replace("\n", "\r\n"));

        assertThat(windows).isEqualTo(unix);
    }

    @Test
    void readsNonAsciiNamesWithoutMangling() {
        String yaml = VALID.formatted("1").replace("name: Gouda", "name: Käse Österreich — 3,5% ß");

        assertThat(read(yaml).products().getFirst().name()).isEqualTo("Käse Österreich — 3,5% ß");
    }

    @Test
    void readsANullExternalIdAsNullForTheValidator() {
        String yaml = VALID.formatted("x").replace("external_id: \"x\"", "external_id:");

        assertThat(read(yaml).products().getFirst().retailers().get("spar").externalId()).isNull();
    }

    @Test
    void rejectsADuplicateRetailerListingKeyInsteadOfLettingTheLastOneWin() {
        String yaml = VALID.formatted("1")
                + "      spar:\n        external_id: \"2\"\n        url: https://www.spar.at/y\n";

        assertThatThrownBy(() -> read(yaml))
                .isInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("test.yaml")
                .hasMessageContaining("Duplicate");
    }

    @Test
    void rejectsMalformedYamlNamingTheFile() {
        assertThatThrownBy(() -> read("retailers: [unclosed\nproducts: {"))
                .isInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("test.yaml");
    }

    @Test
    void rejectsAScalarWhereAListIsExpected() {
        assertThatThrownBy(() -> read("retailers: spar\nproducts: butter\n"))
                .isInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("test.yaml");
    }

    @Test
    void rejectsATopLevelListInsteadOfAMapping() {
        assertThatThrownBy(() -> read("- retailers\n- products\n"))
                .isInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("test.yaml");
    }

    @Test
    void rejectsAnUnknownTopLevelKey() {
        assertThatThrownBy(() -> read(VALID.formatted("1") + "extra: 1\n"))
                .isInstanceOf(InvalidSeedException.class)
                .hasMessageContaining("Unrecognized property \"extra\"");
    }

    @Test
    void rejectsAStreamThatFailsMidReadNamingTheFile() {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("disk gone");
            }
        };

        assertThatThrownBy(() -> reader.read(broken, "test.yaml"))
                .hasMessageContaining("test.yaml");
    }

    @Test
    void unquotedOutletExternalCodeNeverSilentlyLosesItsLeadingZero() {
        String yaml = VALID.formatted("1").replace("external_code: \"8999\"", "external_code: 08999");

        try {
            String code = read(yaml).retailers().getFirst().outlets().getFirst().externalCode();
            assertThat(code).isEqualTo("08999");
        } catch (InvalidSeedException rejected) {
            assertThat(rejected).hasMessageContaining("external_code");
        }
    }

    // qa-tester, issue #66: YAML could read 01152 or 0115 as an octal number and hand over another group.
    @ParameterizedTest
    @ValueSource(strings = {"01", "0115", "01152", "01161"})
    void unquotedPriceIndexCodeNeverSilentlyBecomesAnotherCode(String scalar) {
        String yaml = VALID.formatted("1")
                .replace("category: kaese", "category: kaese\n    price_index_code: " + scalar);

        try {
            assertThat(read(yaml).products().getFirst().priceIndexCode()).isEqualTo(scalar);
        } catch (InvalidSeedException rejected) {
            assertThat(rejected).hasMessageContaining("price_index_code");
        }
    }

    @Test
    void theSourceNameDoesNotLeakIntoTheParsedContent() {
        byte[] bytes = VALID.formatted("1").getBytes(StandardCharsets.UTF_8);

        assertThat(reader.read(new ByteArrayInputStream(bytes), "a.yaml"))
                .isEqualTo(reader.read(new ByteArrayInputStream(bytes), "b.yaml"));
    }
}
