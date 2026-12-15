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

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;

class SparPriceHttpClientTest {

    private static final String ROUTE = "/ecom/pw/v1/price/v2/store/at";
    private static final String BUTTER = "2020001016297";
    private static final String OUTLET = "8999";
    private static final String USER_AGENT = "pricer-test (+https://example.org/contact)";

    @RegisterExtension
    static WireMockExtension spar = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    private static SparPriceHttpClient client(String priceUrl) {
        SparApiProperties properties =
                new SparApiProperties(priceUrl, USER_AGENT, Duration.ofSeconds(1), Duration.ofMillis(500));
        return new SparPriceHttpClient(RestClient.builder(), properties);
    }

    private static SparPriceHttpClient client() {
        return client(spar.baseUrl() + ROUTE);
    }

    private static byte[] fixture() throws IOException {
        return Files.readAllBytes(Path.of("src/test/resources/fixtures/spar/price-butter-2020001016297.json"));
    }

    private static void stub(String articleId, ResponseDefinitionBuilder response) {
        spar.stubFor(get(urlPathEqualTo(ROUTE))
                .withQueryParam("articleId", equalTo(articleId))
                .withQueryParam("outlet", equalTo(OUTLET))
                .willReturn(response));
    }

    @Test
    void sendsTheRequestAndReturnsTheExactBytesAndBudget() throws IOException {
        byte[] body = fixture();
        stub(BUTTER, ok().withBody(body).withHeader("x-remaining-requests", "997"));

        SparPriceHttpResponse response = client().get(BUTTER, OUTLET);

        assertThat(response.body()).isEqualTo(body);
        assertThat(response.remainingRequests()).isEqualTo(997);
        spar.verify(getRequestedFor(urlPathEqualTo(ROUTE))
                .withQueryParam("articleId", equalTo(BUTTER))
                .withQueryParam("outlet", equalTo(OUTLET))
                .withHeader("User-Agent", equalTo(USER_AGENT)));
    }

    @Test
    void sendsTheArticleIdExactlyAsStored() {
        String leadingZeros = "0020001016297";
        stub(leadingZeros, ok("{}"));

        client().get(leadingZeros, OUTLET);

        spar.verify(getRequestedFor(urlPathEqualTo(ROUTE)).withQueryParam("articleId", equalTo(leadingZeros)));
    }

    @Test
    void anEmptyBodyIsEmptyBytesNotNull() {
        stub(BUTTER, ok());

        assertThat(client().get(BUTTER, OUTLET).body()).isEmpty();
    }

    @Test
    void missingBudgetHeaderIsNullNotAFailure() {
        stub(BUTTER, ok("{}"));

        assertThat(client().get(BUTTER, OUTLET).remainingRequests()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"many", "-1", "1.5", ""})
    void unreadableBudgetHeaderIsNullNotAFailure(String header) {
        stub(BUTTER, ok("{}").withHeader("x-remaining-requests", header));

        assertThat(client().get(BUTTER, OUTLET).remainingRequests()).isNull();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 429, 500, 503})
    void nonSuccessIsATypedFailureWithTheStatus(int status) {
        stub(BUTTER, aResponse().withStatus(status));

        assertThatThrownBy(() -> client().get(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.articleId()).isEqualTo(BUTTER);
                    assertThat(e.httpStatus()).isEqualTo(status);
                });
    }

    @Test
    void readTimeoutIsATypedFailureWithoutStatus() {
        stub(BUTTER, ok("{}").withFixedDelay(2_000));

        assertThatThrownBy(() -> client().get(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.articleId()).isEqualTo(BUTTER);
                    assertThat(e.httpStatus()).isNull();
                });
    }

    @Test
    void brokenConnectionIsATypedFailure() {
        stub(BUTTER, aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));

        assertThatThrownBy(() -> client().get(BUTTER, OUTLET))
                .isInstanceOf(SparPriceFetchException.class);
    }

    @Test
    void blankPriceUrlRefusesToFetch() {
        assertThatThrownBy(() -> client("").get(BUTTER, OUTLET))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("opt-in");
        assertThat(spar.getAllServeEvents()).isEmpty();
    }

    @Test
    void priceUrlWithAQueryRefusesToFetchAndDoesNotEchoTheUrl() {
        String withQuery = spar.baseUrl() + ROUTE + "?articleId=1&outlet=2";

        assertThatThrownBy(() -> client(withQuery).get(BUTTER, OUTLET))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("without a query")
                .hasMessageNotContaining(spar.baseUrl());
        assertThat(spar.getAllServeEvents()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 403, 429, 500})
    void aFailedResponseCarriesItsBudget(int status) {
        stub(BUTTER, aResponse().withStatus(status).withHeader("x-remaining-requests", "42"));

        assertThatThrownBy(() -> client().get(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.httpStatus()).isEqualTo(status);
                    assertThat(e.remainingRequests()).isEqualTo(42);
                });
    }

    @Test
    void aConnectionFailureHasNoBudget() {
        stub(BUTTER, aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));

        assertThatThrownBy(() -> client().get(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class,
                        e -> assertThat(e.remainingRequests()).isNull());
    }

    @Test
    void notFoundIsReturnedWithItsBodyAndBudgetForTheSourceToJudge() throws IOException {
        byte[] body = Files.readAllBytes(Path.of("src/test/resources/fixtures/spar/price-no-price-404.json"));
        stub(BUTTER, aResponse().withStatus(404).withBody(body).withHeader("x-remaining-requests", "998"));

        SparPriceHttpResponse response = client().get(BUTTER, OUTLET);

        assertThat(response.status()).isEqualTo(404);
        assertThat(response.isNotFound()).isTrue();
        assertThat(response.body()).isEqualTo(body);
        assertThat(response.remainingRequests()).isEqualTo(998);
    }

    @Test
    void notFoundWithoutABodyIsEmptyBytes() {
        stub(BUTTER, aResponse().withStatus(404));

        SparPriceHttpResponse response = client().get(BUTTER, OUTLET);

        assertThat(response.isNotFound()).isTrue();
        assertThat(response.body()).isEmpty();
    }
}
