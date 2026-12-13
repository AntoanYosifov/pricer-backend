package com.antdevrealm.pricer_backend.ingestion.spar;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;

class SparPriceHttpClientContractTest {

    private static final String ROUTE = "/ecom/pw/v1/price/v2/store/at";
    private static final String BUTTER = "2020001016297";
    private static final String OUTLET = "8999";
    private static final String USER_AGENT = "pricer-test (+https://example.org/contact)";

    @RegisterExtension
    static WireMockExtension spar = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    private static SparPriceHttpClient client(String priceUrl) {
        return new SparPriceHttpClient(
                RestClient.builder(),
                new SparApiProperties(priceUrl, USER_AGENT, Duration.ofSeconds(1), Duration.ofMillis(500)));
    }

    private static SparPriceHttpClient client() {
        return client(spar.baseUrl() + ROUTE);
    }

    private static void stubAny(ResponseDefinitionBuilder response) {
        spar.stubFor(get(urlPathEqualTo(ROUTE)).willReturn(response));
    }

    @ParameterizedTest
    @CsvSource({"0,0", "2147483647,2147483647", "2147483648,", "99999999999999999999,", "1;2,", "NaN,", "1e3,", "0x10,"})
    void budgetHeaderIsReadAsAnIntOrNullNeverThrown(String header, Integer expected) {
        stubAny(ok("{}").withHeader("x-remaining-requests", header));

        assertThat(client().get(BUTTER, OUTLET).remainingRequests()).isEqualTo(expected);
    }

    @Test
    void budgetHeaderNameIsCaseInsensitive() {
        stubAny(ok("{}").withHeader("X-Remaining-Requests", "42"));

        assertThat(client().get(BUTTER, OUTLET).remainingRequests()).isEqualTo(42);
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/json; charset=ISO-8859-1", "text/html; charset=UTF-16",
            "application/octet-stream"})
    void bodyBytesAreReturnedUntouchedWhateverTheDeclaredCharset(String contentType) {
        byte[] body = new byte[256];
        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) i;
        }
        stubAny(ok().withHeader("Content-Type", contentType).withBody(body));

        assertThat(client().get(BUTTER, OUTLET).body()).isEqualTo(body);
    }

    @ParameterizedTest
    @ValueSource(strings = {"a&b=c", "a+b", "100%", "x#y", "q?z", "a/b", "ü", "a b", "00123", "2020001016297&outlet=1"})
    void articleIdAndOutletEachTravelAsExactlyOneUnmangledQueryValue(String value) {
        stubAny(ok("{}"));

        client().get(value, value);

        var request = spar.getAllServeEvents().get(0).getRequest();
        assertThat(request.queryParameter("articleId").values()).containsExactly(value);
        assertThat(request.queryParameter("outlet").values()).containsExactly(value);
        assertThat(request.getHeaders().getHeader("User-Agent").values()).containsExactly(USER_AGENT);
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 400, 401, 403, 418, 502})
    void anyNonTwoXxIsATypedFailureCarryingIdAndStatusInTheMessage(int status) {
        stubAny(aResponse().withStatus(status));

        assertThatThrownBy(() -> client().get(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.articleId()).isEqualTo(BUTTER);
                    assertThat(e.httpStatus()).isEqualTo(status);
                    assertThat(e.getMessage()).contains(BUTTER).contains(String.valueOf(status));
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 503, 429})
    void aFailureIsNotRetriedBehindTheCallersBack(int status) {
        stubAny(aResponse().withStatus(status));

        assertThatThrownBy(() -> client().get(BUTTER, OUTLET)).isInstanceOf(SparPriceFetchException.class);

        assertThat(spar.getAllServeEvents()).hasSize(1);
    }

    @Test
    void aTimeoutIsNotRetriedAndNamesTheArticle() {
        stubAny(ok("{}").withFixedDelay(2_000));

        assertThatThrownBy(() -> client().get(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.httpStatus()).isNull();
                    assertThat(e.getMessage()).contains(BUTTER);
                });
        assertThat(spar.getAllServeEvents()).hasSize(1);
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = {"EMPTY_RESPONSE", "MALFORMED_RESPONSE_CHUNK", "RANDOM_DATA_THEN_CLOSE"})
    void aBrokenWireResponseIsATypedFailureWithoutStatus(Fault fault) {
        stubAny(aResponse().withFault(fault));

        assertThatThrownBy(() -> client().get(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.articleId()).isEqualTo(BUTTER);
                    assertThat(e.httpStatus()).isNull();
                });
    }

    @Test
    void aClosedPortIsATypedFailureWithoutStatus() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        assertThatThrownBy(() -> client("http://localhost:" + closedPort + ROUTE).get(BUTTER, OUTLET))
                .isInstanceOfSatisfying(SparPriceFetchException.class, e -> {
                    assertThat(e.articleId()).isEqualTo(BUTTER);
                    assertThat(e.httpStatus()).isNull();
                });
    }

    @Test
    void aBodyDribbledSlowerThanTheReadTimeoutFailsInsteadOfHanging() {
        stubAny(ok("{\"articleId\":\"x\",\"padding\":\"" + "p".repeat(500) + "\"}")
                .withChunkedDribbleDelay(5, 4_000));

        long start = System.nanoTime();
        assertThatThrownBy(() -> client().get(BUTTER, OUTLET)).isInstanceOf(SparPriceFetchException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(3_500));
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "   ", "\t"})
    void aWhitespaceOnlyPriceUrlRefusesToFetchLikeAnEmptyOne(String priceUrl) {
        assertThatThrownBy(() -> client(priceUrl).get(BUTTER, OUTLET))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("opt-in");
        assertThat(spar.getAllServeEvents()).isEmpty();
    }
}
