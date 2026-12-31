package com.antdevrealm.pricer_backend.trend.statistikaustria;

import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.YearMonth;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StatistikAustriaSourceTest {

    private static final String VALUES = """
            C-VPIZR-0;C-VPICOICOP18_5-0;F-VPIMZBM
            VPIZR-202610;VPICOICOP18-01145;101,50000
            VPIZR-202611;VPICOICOP18-01145;102,50000
            """;
    private static final String GROUPS = """
            code;name
            VPICOICOP18-01145;01145   Käse (V)
            VPICOICOP18-01182;01182   Ohne Werte (V)
            """;

    @RegisterExtension
    static WireMockExtension server = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    private static StatistikAustriaSource source(String valuesUrl) {
        StatistikAustriaProperties properties = new StatistikAustriaProperties(valuesUrl, server.baseUrl() + "/groups.csv",
                "pricer-test", Duration.ofSeconds(1), Duration.ofMillis(500));
        return new StatistikAustriaSource(new StatistikAustriaHttpClient(RestClient.builder(), properties),
                new StatistikAustriaParser(), properties);
    }

    private static StatistikAustriaResponse fetch(ResponseDefinitionBuilder values, String groups) {
        server.stubFor(get("/values.csv").willReturn(values));
        server.stubFor(get("/groups.csv").willReturn(ok(groups)));
        return source(server.baseUrl() + "/values.csv").fetch();
    }

    @Test
    void bothFilesBecomeOneAnswerWithoutGroupsThatHaveNoValues() {
        StatistikAustriaResponse response = fetch(ok(VALUES), GROUPS);

        assertThat(response.priceIndexGroupDtos()).containsExactly(new PriceIndexGroupDto("01145", "Käse"));
        assertThat(response.monthlyIndexDtos()).containsExactly(
                new MonthlyIndexDto("01145", YearMonth.of(2026, 10), new BigDecimal("101.50000")),
                new MonthlyIndexDto("01145", YearMonth.of(2026, 11), new BigDecimal("102.50000")));
        server.verify(getRequestedFor(urlEqualTo("/values.csv")).withHeader("User-Agent", equalTo("pricer-test")));
    }

    @Test
    void valuesWithoutAGroupNameAreRefused() {
        assertThatThrownBy(() -> fetch(ok(VALUES), "code;name\n")).isInstanceOf(StatistikAustriaException.class)
                .hasMessageContaining("name");
    }

    @Test
    void aFileWithoutAnyFoodValueIsRefused() {
        assertThatThrownBy(() -> fetch(ok("C-VPIZR-0;C-VPICOICOP18_5-0;F-VPIMZBM\n"), GROUPS))
                .isInstanceOf(StatistikAustriaException.class).hasMessageContaining("no monthly food values");
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 404, 500})
    void anAnswerThatIsNotASuccessIsRefused(int status) {
        assertThatThrownBy(() -> fetch(aResponse().withStatus(status).withBody(VALUES), GROUPS))
                .isInstanceOf(StatistikAustriaException.class).hasMessageContaining("/values.csv");
    }

    @Test
    void aSlowOrBrokenDownloadIsRefused() {
        assertThatThrownBy(() -> fetch(ok(VALUES).withFixedDelay(2_000), GROUPS))
                .isInstanceOf(StatistikAustriaException.class);
        assertThatThrownBy(() -> fetch(ok(VALUES).withFault(Fault.RANDOM_DATA_THEN_CLOSE), GROUPS))
                .isInstanceOf(StatistikAustriaException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "not a url"})
    void anUnusableAddressIsRefused(String valuesUrl) {
        server.stubFor(get("/groups.csv").willReturn(ok(GROUPS)));

        assertThatThrownBy(() -> source(valuesUrl).fetch()).isInstanceOf(StatistikAustriaException.class);
    }

    @Test
    void aNewestMonthThatSomeGroupsStillLackIsRefused() {
        String groups = GROUPS + "VPICOICOP18-01152;01152 Butter\n";
        String octoberOnly = VALUES + "VPIZR-202610;VPICOICOP18-01152;103,00000\n";

        assertThatThrownBy(() -> fetch(ok(octoberOnly), groups)).isInstanceOf(StatistikAustriaException.class)
                .hasMessageContaining("2026-11 is incomplete").hasMessageContaining("[01152]");
        assertThat(fetch(ok(octoberOnly + "VPIZR-202611;VPICOICOP18-01152;104,00000\n"), groups).monthlyIndexDtos())
                .hasSize(4);
    }

    // ---- adversarial additions (qa-tester, issue #66) ----

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 303, 307, 308})
    void aRedirectIsNotASuccessEvenWhenItPointsToAGoodFile(int status) {
        server.stubFor(get("/moved.csv").willReturn(ok(VALUES)));

        assertThatThrownBy(() -> fetch(aResponse().withStatus(status).withHeader("Location", "/moved.csv"), GROUPS))
                .isInstanceOf(StatistikAustriaException.class).hasMessageContaining("/values.csv");
    }

    @Test
    void aSuccessfulStatusWithoutTheFileIsRefused() {
        for (ResponseDefinitionBuilder useless : new ResponseDefinitionBuilder[]{ok(), ok(""), aResponse().withStatus(204),
                ok("<!doctype html><html><body>Wartungsarbeiten</body></html>")}) {
            assertThatThrownBy(() -> fetch(useless, GROUPS)).isInstanceOf(StatistikAustriaException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 404, 500})
    void aBadGroupNamesDownloadRefusesTheWholeImport(int status) {
        server.stubFor(get("/values.csv").willReturn(ok(VALUES)));
        server.stubFor(get("/groups.csv").willReturn(aResponse().withStatus(status).withBody("<html>nope</html>")));

        assertThatThrownBy(() -> source(server.baseUrl() + "/values.csv").fetch())
                .isInstanceOf(StatistikAustriaException.class);
    }

    @Test
    void oneFoodGroupWithoutANameAmongNamedOnesRefusesTheWholeImport() {
        String values = VALUES + "VPIZR-202611;VPICOICOP18-01152;103,00000\n";

        assertThatThrownBy(() -> fetch(ok(values), GROUPS)).isInstanceOf(StatistikAustriaException.class)
                .hasMessageContaining("name");
    }

    @ParameterizedTest
    @ValueSource(strings = {"text/csv", "text/plain", "application/octet-stream", "text/csv; charset=utf-8"})
    void germanNamesSurviveWhateverContentTypeTheServerSends(String contentType) {
        server.stubFor(get("/values.csv").willReturn(aResponse().withHeader("Content-Type", contentType)
                .withBody(VALUES.getBytes(StandardCharsets.UTF_8))));
        server.stubFor(get("/groups.csv").willReturn(aResponse().withHeader("Content-Type", contentType)
                .withBody(GROUPS.getBytes(StandardCharsets.UTF_8))));

        assertThat(source(server.baseUrl() + "/values.csv").fetch().priceIndexGroupDtos())
                .containsExactly(new PriceIndexGroupDto("01145", "Käse"));
    }
}
