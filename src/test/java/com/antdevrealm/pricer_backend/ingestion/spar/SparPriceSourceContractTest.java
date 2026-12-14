package com.antdevrealm.pricer_backend.ingestion.spar;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.antdevrealm.pricer_backend.ingestion.archive.RawPayloadArchive;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;

/** Whole stack (real HTTP client, archive and parser) against WireMock, as the issue's test list asks. */
class SparPriceSourceContractTest {

    private static final String ROUTE = "/ecom/pw/v1/price/v2/store/at";
    private static final String BUTTER = "2020001016297";
    private static final String OUTLET = "8999";
    private static final String USER_AGENT = "pricer-test (+https://example.org/contact)";
    private static final Clock VIENNA_NIGHT =
            Clock.fixed(Instant.parse("2026-12-12T23:30:00Z"), ZoneId.of("Europe/Vienna"));

    @RegisterExtension
    static WireMockExtension spar = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @TempDir
    Path root;

    private SparPriceSource source(Path archiveRoot, Clock clock) {
        SparApiProperties properties = new SparApiProperties(
                spar.baseUrl() + ROUTE, USER_AGENT, Duration.ofSeconds(1), Duration.ofMillis(500));
        return new SparPriceSource(
                new SparPriceHttpClient(RestClient.builder(), properties),
                new RawPayloadArchive(archiveRoot),
                new SparPriceParser(),
                clock);
    }

    private SparPriceSource source() {
        return source(root, VIENNA_NIGHT);
    }

    private static String fixtureText() throws IOException {
        return Files.readString(Path.of("src/test/resources/fixtures/spar/price-butter-2020001016297.json"));
    }

    private static void stub(String articleId, String outlet, ResponseDefinitionBuilder response) {
        spar.stubFor(get(urlPathEqualTo(ROUTE))
                .withQueryParam("articleId", equalTo(articleId))
                .withQueryParam("outlet", equalTo(outlet))
                .willReturn(response));
    }

    private Path archived(String day, String outlet, String articleId) {
        return root.resolve("spar/price/" + day + "/" + outlet + "/" + articleId + ".json");
    }

    private static boolean isEmptyTree(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.noneMatch(Files::isRegularFile);
        }
    }

    @Test
    void happyPathSendsTheRequestArchivesTheBodyAndReturnsPriceAndBudget() throws IOException {
        byte[] body = fixtureText().getBytes(StandardCharsets.UTF_8);
        stub(BUTTER, OUTLET, ok().withBody(body).withHeader("x-remaining-requests", "997"));

        SparPriceResponse.Priced response = (SparPriceResponse.Priced) source().fetch(BUTTER, OUTLET);

        assertThat(response.price().articleId()).isEqualTo(BUTTER);
        assertThat(response.price().price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(response.remainingRequests()).isEqualTo(997);
        assertThat(Files.readAllBytes(archived("2026-12-13", OUTLET, BUTTER))).isEqualTo(body);
        spar.verify(1, getRequestedFor(urlPathEqualTo(ROUTE))
                .withQueryParam("articleId", equalTo(BUTTER))
                .withQueryParam("outlet", equalTo(OUTLET))
                .withHeader("User-Agent", equalTo(USER_AGENT)));
    }

    @Test
    void archiveDayFollowsTheClockZoneAcrossTheViennaMidnight() throws IOException {
        stub(BUTTER, OUTLET, ok(fixtureText()));
        Clock utcSameInstant = Clock.fixed(Instant.parse("2026-12-12T23:30:00Z"), ZoneId.of("UTC"));

        source(root, utcSameInstant).fetch(BUTTER, OUTLET);

        assertThat(archived("2026-12-12", OUTLET, BUTTER)).exists();
        assertThat(archived("2026-12-13", OUTLET, BUTTER)).doesNotExist();
    }

    @Test
    void archiveDayUsesSummerTimeOffset() throws IOException {
        stub(BUTTER, OUTLET, ok(fixtureText()));
        Clock cest = Clock.fixed(Instant.parse("2026-06-30T22:30:00Z"), ZoneId.of("Europe/Vienna"));

        source(root, cest).fetch(BUTTER, OUTLET);

        assertThat(archived("2026-07-01", OUTLET, BUTTER)).exists();
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 202, 203})
    void everyTwoXxBodyIsArchivedAndParsed(int status) throws IOException {
        stub(BUTTER, OUTLET, aResponse().withStatus(status).withBody(fixtureText()));

        SparPriceResponse.Priced response = (SparPriceResponse.Priced) source().fetch(BUTTER, OUTLET);

        assertThat(response.price().articleId()).isEqualTo(BUTTER);
        assertThat(archived("2026-12-13", OUTLET, BUTTER)).exists();
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 500})
    void aNonSuccessResponseFailsTheArticleNamesIdAndStatusAndArchivesNothing(int status) throws IOException {
        stub(BUTTER, OUTLET, aResponse().withStatus(status).withBody("{\"error\":\"nope\"}"));

        assertThatThrownBy(() -> source().fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.articleId()).isEqualTo(BUTTER);
                    assertThat(e.httpStatus()).isEqualTo(status);
                    assertThat(e.getMessage()).contains(BUTTER).contains(String.valueOf(status));
                });
        assertThat(isEmptyTree(root)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 304})
    void aRedirectWithoutTargetIsNotATwoXxSoItFailsTheArticleAndArchivesNothing(int status) throws IOException {
        stub(BUTTER, OUTLET, aResponse().withStatus(status).withBody("moved"));

        assertThatThrownBy(() -> source().fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class,
                        e -> assertThat(e.httpStatus()).isEqualTo(status));
        assertThat(isEmptyTree(root)).isTrue();
    }

    @Test
    void aTimeoutFailsTheArticleWithoutStatusAndArchivesNothing() throws IOException {
        stub(BUTTER, OUTLET, ok(fixtureText()).withFixedDelay(2_000));

        assertThatThrownBy(() -> source().fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.articleId()).isEqualTo(BUTTER);
                    assertThat(e.httpStatus()).isNull();
                    assertThat(e.getMessage()).contains(BUTTER);
                });
        assertThat(isEmptyTree(root)).isTrue();
    }

    @Test
    void anUnparseableBodyIsArchivedByteForByteAndTheParseExceptionPropagates() throws IOException {
        byte[] body = "<html>Wartungsarbeiten Ü</html>".getBytes(StandardCharsets.UTF_8);
        stub(BUTTER, OUTLET, ok().withBody(body).withHeader("x-remaining-requests", "500"));

        assertThatThrownBy(() -> source().fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceParseException.class,
                        e -> assertThat(e.articleId()).isEqualTo(BUTTER));
        assertThat(Files.readAllBytes(archived("2026-12-13", OUTLET, BUTTER))).isEqualTo(body);
    }

    @Test
    void validJsonWithoutArticleFieldsIsArchivedAndFailsTheParse() throws IOException {
        stub(BUTTER, OUTLET, ok("{}"));

        assertThatThrownBy(() -> source().fetch(BUTTER, OUTLET)).isInstanceOf(SparPriceParseException.class);
        assertThat(Files.readString(archived("2026-12-13", OUTLET, BUTTER))).isEqualTo("{}");
    }

    @Test
    void anEmptyTwoXxBodyIsArchivedAsAnEmptyFileThenFailsTheParse() throws IOException {
        stub(BUTTER, OUTLET, aResponse().withStatus(204));

        assertThatThrownBy(() -> source().fetch(BUTTER, OUTLET)).isInstanceOf(SparPriceParseException.class);
        assertThat(archived("2026-12-13", OUTLET, BUTTER)).isEmptyFile();
    }

    @Test
    void nonAsciiBodyIsArchivedExactlyAndStillParses() throws IOException {
        byte[] body = fixtureText()
                .replace("\"promotionBadgeText\": null", "\"promotionBadgeText\": \"Größe Überraschung €\"")
                .getBytes(StandardCharsets.UTF_8);
        stub(BUTTER, OUTLET, aResponse().withStatus(200).withBody(body));

        SparPriceResponse.Priced response = (SparPriceResponse.Priced) source().fetch(BUTTER, OUTLET);

        assertThat(response.price().price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(Files.readAllBytes(archived("2026-12-13", OUTLET, BUTTER))).isEqualTo(body);
    }

    @Test
    void anArchiveFailureFailsTheArticleWithItsIdAndNeverParses() throws IOException {
        Path notADirectory = Files.writeString(root.resolve("blocker"), "x");
        // would fail the parse with SparPriceParseException if the body ever reached the parser
        stub(BUTTER, OUTLET, ok("<html>not json</html>"));

        assertThatThrownBy(() -> source(notADirectory, VIENNA_NIGHT).fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.articleId()).isEqualTo(BUTTER);
                    assertThat(e.httpStatus()).isNull();
                    assertThat(e.getMessage()).contains(BUTTER);
                    assertThat(e.getCause()).isInstanceOf(IOException.class);
                });
        assertThat(Files.readString(notADirectory)).isEqualTo("x");
    }

    @Test
    void aFailedFetchLeavesTheEarlierArchiveOfTheSameDayIntact() throws IOException {
        stub(BUTTER, OUTLET, ok(fixtureText()));
        source().fetch(BUTTER, OUTLET);
        byte[] first = Files.readAllBytes(archived("2026-12-13", OUTLET, BUTTER));
        spar.resetAll();
        stub(BUTTER, OUTLET, aResponse().withStatus(500));

        assertThatThrownBy(() -> source().fetch(BUTTER, OUTLET)).isInstanceOf(SparPriceFetchException.class);

        assertThat(Files.readAllBytes(archived("2026-12-13", OUTLET, BUTTER))).isEqualTo(first);
    }

    @Test
    void aSecondFetchTheSameDayReplacesTheArchivedBody() throws IOException {
        stub(BUTTER, OUTLET, ok(fixtureText().replace("1.59", "1.79")));
        source().fetch(BUTTER, OUTLET);
        spar.resetAll();
        String second = fixtureText();
        stub(BUTTER, OUTLET, ok(second));

        source().fetch(BUTTER, OUTLET);

        assertThat(Files.readString(archived("2026-12-13", OUTLET, BUTTER))).isEqualTo(second);
    }

    @ParameterizedTest
    @ValueSource(strings = {"a+b&c=d%20", "100%", "x#y", "q?z", "ü1", "00123"})
    void anArticleIdWithUrlSpecialCharactersTravelsAsOneExactQueryValueAndNamesItsArchiveFile(String articleId)
            throws IOException {
        stub(articleId, OUTLET, ok(fixtureText().replace("\"2020001016297\"", jsonString(articleId))));

        SparPriceResponse.Priced response = (SparPriceResponse.Priced) source().fetch(articleId, OUTLET);

        assertThat(response.price().articleId()).isEqualTo(articleId);
        assertThat(spar.getAllServeEvents()).hasSize(1);
        assertThat(spar.getAllServeEvents().get(0).getRequest().queryParameter("articleId").values())
                .containsExactly(articleId);
        assertThat(archived("2026-12-13", OUTLET, articleId)).exists();
    }

    private static String jsonString(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    @ParameterizedTest
    @CsvSource({"'x','..'", "'a/b','x'", "'x','a/b'", "'x','a\\b'", "'a\\b','x'"})
    void aPathEscapingArticleOrOutletFailsTheArticleAndWritesNothingOutsideTheRoot(String articleId, String outlet)
            throws IOException {
        Path archiveRoot = Files.createDirectory(root.resolve("archive"));
        spar.stubFor(get(urlPathEqualTo(ROUTE)).willReturn(ok(fixtureText())));

        assertThatThrownBy(() -> source(archiveRoot, VIENNA_NIGHT).fetch(articleId, outlet))
                .isInstanceOf(SparPriceFetchException.class);

        assertThat(isEmptyTree(root)).isTrue();
    }
}
