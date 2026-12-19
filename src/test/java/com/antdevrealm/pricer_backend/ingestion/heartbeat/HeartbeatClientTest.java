package com.antdevrealm.pricer_backend.ingestion.heartbeat;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.client.RestClient;

@ExtendWith(OutputCaptureExtension.class)
class HeartbeatClientTest {

    private static final String SECRET = "5f0c1c1e-secret-check";
    private static final UUID RUN_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");

    @RegisterExtension
    static WireMockExtension monitor = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    private static HeartbeatProperties properties(String url) {
        return new HeartbeatProperties(url, Duration.ofSeconds(1), Duration.ofMillis(300));
    }

    private static HeartbeatClient client(String url) {
        return new HeartbeatClient(RestClient.builder(), properties(url));
    }

    private static String url() {
        return monitor.baseUrl() + "/" + SECRET;
    }

    private static void answer(ResponseDefinitionBuilder response) {
        monitor.stubFor(post(anyUrl()).willReturn(response));
    }

    private static void verifyOnlyPing(String path, String body) {
        assertThat(monitor.getAllServeEvents()).hasSize(1);
        monitor.verify(postRequestedFor(urlEqualTo(path)).withRequestBody(equalTo(body)));
    }

    @Test
    void startedPingsStart() {
        answer(ok());

        client(url()).started();

        verifyOnlyPing("/" + SECRET + "/start", "status=RUNNING");
    }

    @Test
    void succeededPingsTheBareUrl() {
        answer(ok());

        client(url()).succeeded(RUN_ID, 15);

        verifyOnlyPing("/" + SECRET, "status=SUCCESS\nrun_id=" + RUN_ID + "\nitems_written=15");
    }

    @Test
    void failedPingsFailWithTheReason() {
        answer(ok());

        client(url()).failed(RUN_ID, 7, "stopped für heute");

        verifyOnlyPing("/" + SECRET + "/fail",
                "status=FAILED\nrun_id=" + RUN_ID + "\nitems_written=7\nreason=stopped für heute");
    }

    @Test
    void failedLeavesOutWhatIsUnknown() {
        answer(ok());

        client(url()).failed(null, null, "no retailer");

        verifyOnlyPing("/" + SECRET + "/fail", "status=FAILED\nreason=no retailer");
    }

    @Test
    void aTrailingSlashInTheUrlIsIgnored() {
        answer(ok());

        client(url() + "/").started();

        verifyOnlyPing("/" + SECRET + "/start", "status=RUNNING");
    }

    @Test
    void aQueryInTheUrlStaysBehindTheSignal() {
        answer(ok());
        HeartbeatClient client = client(url() + "?create=1");

        client.started();
        client.succeeded(RUN_ID, 15);
        client.failed(RUN_ID, 0, "reason");

        assertThat(monitor.getAllServeEvents()).extracting(event -> event.getRequest().getUrl())
                .containsExactlyInAnyOrder("/" + SECRET + "/start?create=1", "/" + SECRET + "?create=1",
                        "/" + SECRET + "/fail?create=1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/"})
    void aSlashEndingTheQueryIsKeptWhileOneEndingThePathIsDropped(String pathEnd) {
        answer(ok());
        HeartbeatClient client = client(url() + pathEnd + "?token=abc/");

        client.started();
        client.succeeded(RUN_ID, 15);
        client.failed(RUN_ID, 0, "reason");

        assertThat(monitor.getAllServeEvents()).extracting(event -> event.getRequest().getUrl())
                .containsExactlyInAnyOrder("/" + SECRET + "/start?token=abc/", "/" + SECRET + "?token=abc/",
                        "/" + SECRET + "/fail?token=abc/");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void withoutAUrlNothingIsSentOrLogged(String blank, CapturedOutput output) {
        HeartbeatClient client = client(blank);

        client.started();
        client.succeeded(RUN_ID, 15);
        client.failed(RUN_ID, 0, "reason");

        assertThat(monitor.getAllServeEvents()).isEmpty();
        assertThat(output).doesNotContain("Heartbeat ping");
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 404, 500})
    void aNon2xxAnswerIsOneWarningAndNoRetry(int status, CapturedOutput output) {
        answer(aResponse().withStatus(status).withHeader("Location", "/elsewhere"));

        client(url()).started();

        assertThat(monitor.getAllServeEvents()).hasSize(1);
        assertThat(output).contains("WARN", "Heartbeat ping /start answered " + status).doesNotContain(SECRET);
    }

    @Test
    void aTimeoutIsOneWarning(CapturedOutput output) {
        answer(ok().withFixedDelay(1_000));

        client(url()).succeeded(RUN_ID, 15);

        assertThat(output).containsOnlyOnce("Heartbeat ping success failed").doesNotContain(SECRET);
    }

    @Test
    void aBrokenConnectionIsAWarning(CapturedOutput output) {
        answer(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));

        client(url()).started();

        assertThat(output).contains("Heartbeat ping /start failed").doesNotContain(SECRET);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:1/" + SECRET, "not a url " + SECRET, SECRET, "ftp://host/" + SECRET})
    void anUnreachableOrMalformedUrlIsAWarningThatHidesTheUrl(String url, CapturedOutput output) {
        client(url).started();

        assertThat(output).contains("Heartbeat ping /start failed").doesNotContain(SECRET);
    }

    @Test
    void anInterruptedThreadStillPingsAndStaysInterrupted() {
        answer(ok());

        Thread.currentThread().interrupt();
        client(url()).failed(RUN_ID, null, "InterruptedException");

        assertThat(Thread.interrupted()).isTrue();
        verifyOnlyPing("/" + SECRET + "/fail",
                "status=FAILED\nrun_id=" + RUN_ID + "\nreason=InterruptedException");
    }

    @Test
    void thePropertiesDoNotPrintTheUrl() {
        assertThat(properties(url()).toString()).doesNotContain(SECRET).contains("***");
    }
}
