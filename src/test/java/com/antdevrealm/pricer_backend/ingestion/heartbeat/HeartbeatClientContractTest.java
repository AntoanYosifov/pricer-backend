package com.antdevrealm.pricer_backend.ingestion.heartbeat;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.client.RestClient;

/** Adversarial contract tests for the heartbeat ping of issue #33: success is silent, failure is one warning and never an exception. */
@ExtendWith(OutputCaptureExtension.class)
class HeartbeatClientContractTest {

    private static final String SECRET = "9d7e-secret-check-uuid";
    private static final UUID RUN_ID = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");

    @RegisterExtension
    static WireMockExtension monitor = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    private static HeartbeatClient client(String url) {
        return new HeartbeatClient(RestClient.builder(),
                new HeartbeatProperties(url, Duration.ofSeconds(1), Duration.ofMillis(300)));
    }

    private static String url() {
        return monitor.baseUrl() + "/" + SECRET;
    }

    private static void answer(ResponseDefinitionBuilder response) {
        monitor.stubFor(post(anyUrl()).willReturn(response));
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 201, 202, 204})
    void anyTwoHundredAnswerIsSilentAndNeverLogsTheUrl(int status, CapturedOutput output) {
        answer(aResponse().withStatus(status));

        HeartbeatClient client = client(url());
        client.started();
        client.succeeded(RUN_ID, 3);
        client.failed(RUN_ID, 1, "reason");

        assertThat(monitor.getAllServeEvents()).hasSize(3);
        assertThat(output).doesNotContain("WARN").doesNotContain(SECRET);
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 307, 308})
    void aRedirectIsNotFollowed(int status, CapturedOutput output) {
        answer(aResponse().withStatus(status).withHeader("Location", monitor.baseUrl() + "/other"));

        client(url()).succeeded(RUN_ID, 3);

        assertThat(monitor.getAllServeEvents()).hasSize(1);
        assertThat(output).contains("WARN").doesNotContain(SECRET);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 429, 502, 503})
    void everyOtherFailureStatusIsOneRequestAndOneWarning(int status, CapturedOutput output) {
        answer(aResponse().withStatus(status));

        client(url()).failed(RUN_ID, 0, "reason");

        assertThat(monitor.getAllServeEvents()).hasSize(1);
        assertThat(output).containsOnlyOnce("answered " + status).doesNotContain(SECRET);
    }

    @Test
    void aTimeoutIsExactlyOneRequestNotARetry() {
        answer(ok().withFixedDelay(1_000));

        client(url()).succeeded(RUN_ID, 15);

        assertThat(monitor.getAllServeEvents()).hasSize(1);
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = "MALFORMED_RESPONSE_CHUNK", mode = EnumSource.Mode.EXCLUDE)
    void aBrokenAnswerIsOneRequestOneWarningAndNoException(Fault fault, CapturedOutput output) {
        answer(aResponse().withFault(fault));

        assertThatCode(() -> client(url()).failed(RUN_ID, 2, "reason")).doesNotThrowAnyException();

        assertThat(monitor.getAllServeEvents()).hasSize(1);
        assertThat(output).contains("WARN").doesNotContain(SECRET);
    }

    /** A valid 200 precedes the garbage, so whether the client sees a failure is a race: no claim about a warning. */
    @Test
    void garbageAfterATwoHundredIsOneRequestAndNoException(CapturedOutput output) {
        answer(aResponse().withFault(Fault.MALFORMED_RESPONSE_CHUNK));

        assertThatCode(() -> client(url()).failed(RUN_ID, 2, "reason")).doesNotThrowAnyException();

        assertThat(monitor.getAllServeEvents()).hasSize(1);
        assertThat(output).doesNotContain(SECRET);
    }

    @Test
    void succeededWithoutARunIdStillPingsAndDoesNotThrow() {
        answer(ok());

        assertThatCode(() -> client(url()).succeeded(null, 4)).doesNotThrowAnyException();

        assertThat(monitor.getAllServeEvents()).hasSize(1);
        assertThat(monitor.getAllServeEvents().get(0).getRequest().getUrl()).isEqualTo("/" + SECRET);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void failedWithoutAReasonStillPingsFailAndDoesNotThrow(String reason) {
        answer(ok());

        assertThatCode(() -> client(url()).failed(RUN_ID, 1, reason)).doesNotThrowAnyException();

        List<LoggedRequest> requests = monitor.findAll(anyRequestedFor(anyUrl()));
        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).getUrl()).isEqualTo("/" + SECRET + "/fail");
    }

    @Test
    void failedWithANullReasonStillPingsFailAndDoesNotThrow() {
        answer(ok());

        assertThatCode(() -> client(url()).failed(RUN_ID, 1, null)).doesNotThrowAnyException();

        assertThat(monitor.getAllServeEvents()).hasSize(1);
        assertThat(monitor.getAllServeEvents().get(0).getRequest().getUrl()).isEqualTo("/" + SECRET + "/fail");
    }

    @Test
    void theBodyIsUtf8ForNonLatinOneCharacters() {
        answer(ok());

        client(url()).failed(RUN_ID, 1, "Preis \u2260 Grundpreis \u20ac");

        byte[] body = monitor.getAllServeEvents().get(0).getRequest().getBody();
        assertThat(new String(body, StandardCharsets.UTF_8)).contains("reason=Preis \u2260 Grundpreis \u20ac");
    }

    @Test
    void aUrlWithSurroundingWhitespaceStillPingsAndDoesNotLeakTheUrl(CapturedOutput output) {
        answer(ok());

        assertThatCode(() -> client(" " + url() + "\n").started()).doesNotThrowAnyException();

        assertThat(monitor.getAllServeEvents()).extracting(event -> event.getRequest().getUrl())
                .containsExactly("/" + SECRET + "/start");
        assertThat(output).doesNotContain(SECRET);
    }

    @Test
    void aSuccessLogsNothingAtAll(CapturedOutput output) {
        answer(ok());

        client(url()).succeeded(RUN_ID, 15);

        assertThat(output).doesNotContain("Heartbeat").doesNotContain(SECRET);
    }
}
