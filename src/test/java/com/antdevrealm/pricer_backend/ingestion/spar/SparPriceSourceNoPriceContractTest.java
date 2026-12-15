package com.antdevrealm.pricer_backend.ingestion.spar;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.antdevrealm.pricer_backend.ingestion.archive.RawPayloadArchive;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;

/** Issue #30, "No price from Spar": the adapter's 404/10004 handling attacked from the outside. */
class SparPriceSourceNoPriceContractTest {

    private static final String ROUTE = "/ecom/pw/v1/price/v2/store/at";
    private static final String ID = "2020001016297";
    private static final String OUTLET = "8999";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-13T23:30:00Z"), ZoneId.of("Europe/Vienna"));
    private static final String NO_PRICE = "{\"data\":{\"errorCode\":\"10004\"}}";

    @RegisterExtension
    static WireMockExtension spar = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    @TempDir
    Path root;

    private SparPriceSource source(Path archiveRoot, SparPriceHttpClient http) {
        return new SparPriceSource(http, new RawPayloadArchive(archiveRoot), new SparPriceParser(), CLOCK);
    }

    private SparPriceSource wireMockSource() {
        SparApiProperties properties = new SparApiProperties(spar.baseUrl() + ROUTE, "pricer-test",
                Duration.ofSeconds(1), Duration.ofSeconds(1));
        return source(root, new SparPriceHttpClient(RestClient.builder(), properties));
    }

    private static void stub(int status, String body) {
        spar.stubFor(get(urlPathEqualTo(ROUTE))
                .withQueryParam("articleId", equalTo(ID))
                .withQueryParam("outlet", equalTo(OUTLET))
                .willReturn(aResponse().withStatus(status).withBody(body)));
    }

    private static boolean noRegularFile(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.noneMatch(Files::isRegularFile);
        }
    }

    @Test
    void aFormattedBodyWithExtraFieldsAndNonAsciiTextIsStillNoPriceAndArchivedByteForByte() throws IOException {
        byte[] body = """
                {
                  "statusCode" : 404,
                  "extra": [1, {"a": null}],
                  "data" : { "text": "Größe € nicht gefunden", "errorCode" : "10004" }
                }
                """.getBytes(StandardCharsets.UTF_8);
        SparPriceHttpClient http = mock(SparPriceHttpClient.class);
        when(http.get(ID, OUTLET)).thenReturn(new SparPriceHttpResponse(404, body, null));

        SparPriceResponse response = source(root, http).fetch(ID, OUTLET);

        assertThat(response).isEqualTo(new SparPriceResponse.NoPrice(ID, null));
        assertThat(response.remainingRequests()).isNull();
        assertThat(Files.readAllBytes(root.resolve("spar/price/2026-12-14/" + OUTLET + "/" + ID + ".no-price.json")))
                .isEqualTo(body);
    }

    @Test
    void noPriceNamesTheRequestedArticleNotAnythingFromTheBody() {
        SparPriceHttpClient http = mock(SparPriceHttpClient.class);
        when(http.get(ID, OUTLET)).thenReturn(new SparPriceHttpResponse(404,
                "{\"data\":{\"errorCode\":\"10004\",\"productId\":\"9999999\"},\"articleId\":\"9999999\"}"
                        .getBytes(StandardCharsets.UTF_8), 12));

        SparPriceResponse response = source(root, http).fetch(ID, OUTLET);

        assertThat(response).isInstanceOfSatisfying(SparPriceResponse.NoPrice.class, n -> {
            assertThat(n.articleId()).isEqualTo(ID);
            assertThat(n.remainingRequests()).isEqualTo(12);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "null",
            "[]",
            "\"10004\"",
            "{}",
            "{\"data\":null}",
            "{\"data\":[]}",
            "{\"data\":{}}",
            "{\"data\":{\"errorCode\":null}}",
            "{\"data\":{\"errorCode\":\"10004x\"}}",
            "{\"data\":{\"errorCode\":\"1000\"}}",
            "{\"data\":{\"errorCode\":\"10003\"}}",
            "{\"data\":{\"errorCode\":[\"10004\"]}}",
            "{\"data\":{\"errorCode\":\"10004\"}} trailing",
            "{\"data\":{\"errorCode\":\"10004\"}",
            "<html><body>Cloudflare 404 10004</body></html>",
            ""
    })
    void aNotFoundWithoutTheExactNoPriceCodeIsAFetchFailureWithStatus404AndNothingArchived(String body)
            throws IOException {
        stub(404, body);

        assertThatThrownBy(() -> wireMockSource().fetch(ID, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.articleId()).isEqualTo(ID);
                    assertThat(e.httpStatus()).isEqualTo(404);
                });
        assertThat(noRegularFile(root)).isTrue();
    }

    @Test
    void aVeryDeeplyNestedNotFoundBodyFailsTheArticleInsteadOfOverflowingTheStack() throws IOException {
        stub(404, "{\"data\":".repeat(100_000));

        assertThatThrownBy(() -> wireMockSource().fetch(ID, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> assertThat(e.httpStatus()).isEqualTo(404));
        assertThat(noRegularFile(root)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 410, 429, 500, 502, 503})
    void theNoPriceBodyUnderAnyOtherErrorStatusIsAFetchFailureNotNoPrice(int status) throws IOException {
        stub(status, NO_PRICE);

        assertThatThrownBy(() -> wireMockSource().fetch(ID, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.articleId()).isEqualTo(ID);
                    assertThat(e.httpStatus()).isEqualTo(status);
                });
        assertThat(noRegularFile(root)).isTrue();
    }

    @Test
    void theNoPriceBodyUnderStatus200IsNeverNoPrice() {
        stub(200, NO_PRICE);

        assertThatThrownBy(() -> wireMockSource().fetch(ID, OUTLET)).isInstanceOf(SparPriceParseException.class);
    }

    @Test
    void anArchiveFailureOnTheNoPriceBodyFailsTheArticleLikeItDoesForAPrice() throws IOException {
        Path notADirectory = Files.writeString(root.resolve("blocker"), "x");
        SparPriceHttpClient http = mock(SparPriceHttpClient.class);
        when(http.get(ID, OUTLET)).thenReturn(new SparPriceHttpResponse(404,
                NO_PRICE.getBytes(StandardCharsets.UTF_8), 900));

        assertThatThrownBy(() -> source(notADirectory, http).fetch(ID, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class,
                        e -> assertThat(e.articleId()).isEqualTo(ID));
        assertThat(Files.readString(notADirectory)).isEqualTo("x");
    }

    @Test
    void aSecondNoPriceTheSameDayReplacesTheArchivedBody() throws IOException {
        SparPriceHttpClient http = mock(SparPriceHttpClient.class);
        when(http.get(ID, OUTLET)).thenReturn(new SparPriceHttpResponse(404,
                "{\"data\":{\"errorCode\":\"10004\",\"text\":\"first\"}}".getBytes(StandardCharsets.UTF_8), 1));
        source(root, http).fetch(ID, OUTLET);
        byte[] second = "{\"data\":{\"errorCode\":\"10004\",\"text\":\"second\"}}".getBytes(StandardCharsets.UTF_8);
        when(http.get(ID, OUTLET)).thenReturn(new SparPriceHttpResponse(404, second, 1));

        source(root, http).fetch(ID, OUTLET);

        assertThat(Files.readAllBytes(root.resolve("spar/price/2026-12-14/" + OUTLET + "/" + ID + ".no-price.json")))
                .isEqualTo(second);
    }
}
