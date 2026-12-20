package com.antdevrealm.pricer_backend.ingestion.heartbeat;

import com.antdevrealm.pricer_backend.ingestion.value.FailureReason;
import com.antdevrealm.pricer_backend.ingestion.enums.IngestionRunStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/** Pings the external run monitor. One attempt per ping; a ping that fails is logged and never thrown. */
@Component
public class HeartbeatClient {

    private static final Logger log = LoggerFactory.getLogger(HeartbeatClient.class);

    private final RestClient restClient;
    private final String url;

    public HeartbeatClient(RestClient.Builder builder, HeartbeatProperties heartbeatProperties) {
        this.url = heartbeatProperties.url() == null ? "" : heartbeatProperties.url().strip();

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(heartbeatProperties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(heartbeatProperties.readTimeout());

        this.restClient = builder.clone().requestFactory(requestFactory).build();
    }

    public void started() {
        ping("/start", body(IngestionRunStatus.RUNNING, null, null, null));
    }

    public void succeeded(UUID runId, int itemsWritten) {
        ping("", body(IngestionRunStatus.SUCCESS, runId, itemsWritten, null));
    }

    /** {@code runId} and {@code itemsWritten} are null when the run failed before they were known. */
    public void failed(UUID runId, Integer itemsWritten, String reason) {
        ping("/fail", body(IngestionRunStatus.FAILED, runId, itemsWritten, reason));
    }

    private void ping(String signal, String body) {
        if (url.isEmpty()) {
            return;
        }
        String name = signal.isEmpty() ? "success" : signal;
        // An interrupted thread (app shutting down) can't send HTTP, and that is when /fail matters most.
        boolean interrupted = Thread.interrupted();
        try {
            HttpStatusCode status = restClient.post()
                    .uri(uri(signal))
                    .contentType(new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8))
                    .body(body)
                    .exchange((request, response) -> response.getStatusCode());
            if (!status.is2xxSuccessful()) {
                log.warn("Heartbeat ping {} answered {}", name, status.value());
            }
        } catch (RuntimeException e) {
            // Type only: the exception's message and stack trace contain the secret URL.
            log.warn("Heartbeat ping {} failed: {}", name, FailureReason.typesOf(e).text());
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static String body(IngestionRunStatus ingestionRunStatus, UUID runId, Integer itemsWritten, String reason) {
        StringBuilder body = new StringBuilder("status=").append(ingestionRunStatus);
        if (runId != null) {
            body.append("\nrun_id=").append(runId);
        }
        if (itemsWritten != null) {
            body.append("\nitems_written=").append(itemsWritten);
        }
        if (reason != null) {
            body.append("\nreason=").append(reason);
        }
        return body.toString();
    }

    private URI uri(String signal) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(url);
        String path = Objects.requireNonNullElse(builder.build(true).getPath(), "").replaceAll("/+$", "");
        return builder.replacePath(path + signal).build(true).toUri();
    }
}
