package com.antdevrealm.pricer_backend.ingestion.spar;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.antdevrealm.pricer_backend.ingestion.archive.RawPayloadArchive;
import com.github.tomakehurst.wiremock.http.Fault;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;

class SparPriceClientTest {

    private static final String ROUTE = "/ecom/pw/v1/price/v2/store/at";
    private static final String BUTTER = "2020001016297";
    private static final String OUTLET = "8999";
    private static final String USER_AGENT = "pricer-test (+https://example.org/contact)";
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-13T05:30:00Z"), ZoneId.of("Europe/Vienna"));

    @RegisterExtension
    static WireMockExtension spar = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @TempDir
    Path archiveRoot;

    private SparPriceClient client(Path root, String priceUrl) {
        SparApiProperties properties =
                new SparApiProperties(priceUrl, USER_AGENT, Duration.ofSeconds(1), Duration.ofMillis(500));
        return new SparPriceClient(RestClient.builder(), properties, new SparPriceParser(),
                new RawPayloadArchive(root), CLOCK);
    }

    private SparPriceClient client() {
        return client(archiveRoot, spar.baseUrl() + ROUTE);
    }

    private Path archived(String articleId) {
        return archiveRoot.resolve("spar/price/2026-12-13/" + OUTLET + "/" + articleId + ".json");
    }

    private static String fixture(String name) throws IOException {
        return Files.readString(Path.of("src/test/resources/fixtures/spar/" + name), StandardCharsets.UTF_8);
    }

    private static void stub(String articleId, com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder response) {
        spar.stubFor(get(urlPathEqualTo(ROUTE))
                .withQueryParam("articleId", equalTo(articleId))
                .withQueryParam("outlet", equalTo(OUTLET))
                .willReturn(response));
    }

    @Test
    void fetchesParsesAndArchivesTheRawBody() throws IOException {
        String body = fixture("price-butter-2020001016297.json");
        stub(BUTTER, okJson(body).withHeader("x-remaining-requests", "997"));

        SparPriceResponse response = client().fetch(BUTTER, OUTLET);

        assertThat(response.price().articleId()).isEqualTo(BUTTER);
        assertThat(response.price().price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(response.remainingRequests()).isEqualTo(997);
        assertThat(Files.readString(archived(BUTTER))).isEqualTo(body);
        spar.verify(getRequestedFor(urlPathEqualTo(ROUTE))
                .withQueryParam("articleId", equalTo(BUTTER))
                .withQueryParam("outlet", equalTo(OUTLET))
                .withHeader("User-Agent", equalTo(USER_AGENT)));
    }

    @Test
    void sendsTheArticleIdExactlyAsStored() throws IOException {
        String leadingZeros = "0020001016297";
        String body = fixture("price-butter-2020001016297.json").replace(BUTTER, leadingZeros);
        stub(leadingZeros, okJson(body).withHeader("x-remaining-requests", "1000"));

        assertThat(client().fetch(leadingZeros, OUTLET).price().articleId()).isEqualTo(leadingZeros);
    }

    @Test
    void missingBudgetHeaderIsNullNotAFailure() throws IOException {
        stub(BUTTER, okJson(fixture("price-butter-2020001016297.json")));

        assertThat(client().fetch(BUTTER, OUTLET).remainingRequests()).isNull();
    }

    @Test
    void unreadableBudgetHeaderIsNullNotAFailure() throws IOException {
        String body = fixture("price-butter-2020001016297.json");
        for (String header : new String[] {"many", "-1", "1.5", ""}) {
            stub(BUTTER, okJson(body).withHeader("x-remaining-requests", header));

            assertThat(client().fetch(BUTTER, OUTLET).remainingRequests()).as(header).isNull();
        }
    }

    @Test
    void notFoundIsATypedFailureWithTheStatus() {
        stub(BUTTER, aResponse().withStatus(404));

        assertThatThrownBy(() -> client().fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.articleId()).isEqualTo(BUTTER);
                    assertThat(e.httpStatus()).isEqualTo(404);
                });
        assertThat(archived(BUTTER)).doesNotExist();
    }

    @Test
    void serverErrorIsATypedFailureWithTheStatus() {
        stub(BUTTER, aResponse().withStatus(500));

        assertThatThrownBy(() -> client().fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class,
                        e -> assertThat(e.httpStatus()).isEqualTo(500));
    }

    @Test
    void readTimeoutIsATypedFailureWithoutStatus() throws IOException {
        stub(BUTTER, okJson(fixture("price-butter-2020001016297.json")).withFixedDelay(2_000));

        assertThatThrownBy(() -> client().fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.articleId()).isEqualTo(BUTTER);
                    assertThat(e.httpStatus()).isNull();
                });
    }

    @Test
    void brokenConnectionIsATypedFailure() {
        stub(BUTTER, aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));

        assertThatThrownBy(() -> client().fetch(BUTTER, OUTLET))
                .isInstanceOf(SparPriceFetchException.class);
    }

    @Test
    void unparseableBodyIsStillArchived() throws IOException {
        stub(BUTTER, okJson("<html>maintenance</html>").withHeader("x-remaining-requests", "999"));

        assertThatThrownBy(() -> client().fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceParseException.class,
                        e -> assertThat(e.articleId()).isEqualTo(BUTTER));
        assertThat(Files.readString(archived(BUTTER))).isEqualTo("<html>maintenance</html>");
    }

    @Test
    void archiveFailureFailsTheArticleBeforeParsing() throws IOException {
        Path notADirectory = Files.writeString(archiveRoot.resolve("blocker"), "x");
        stub(BUTTER, okJson("not even json").withHeader("x-remaining-requests", "999"));

        assertThatThrownBy(() -> client(notADirectory, spar.baseUrl() + ROUTE).fetch(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class,
                        e -> assertThat(e.articleId()).isEqualTo(BUTTER));
    }

    @Test
    void blankPriceUrlRefusesToFetch() {
        assertThatThrownBy(() -> client(archiveRoot, "").fetch(BUTTER, OUTLET))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("opt-in");
        assertThat(spar.getAllServeEvents()).isEmpty();
    }
}
