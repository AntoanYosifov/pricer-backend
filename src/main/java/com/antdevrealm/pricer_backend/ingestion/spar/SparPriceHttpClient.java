package com.antdevrealm.pricer_backend.ingestion.spar;

import com.antdevrealm.pricer_backend.ingestion.archive.RawPayloadArchive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

@Component
public class SparPriceClient {

    static final String REMAINING_REQUESTS = "x-remaining-requests";

    private static final Logger log = LoggerFactory.getLogger(SparPriceClient.class);

    private final RestClient restClient;
    private final SparApiProperties properties;
    private final SparPriceParser parser;
    private final RawPayloadArchive archive;
    private final Clock clock;

    public SparPriceClient(RestClient.Builder builder, SparApiProperties properties, SparPriceParser parser,
                           RawPayloadArchive archive, Clock clock) {
        this.properties = properties;
        this.parser = parser;
        this.archive = archive;
        this.clock = clock;

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());

        this.restClient = builder.clone()
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.USER_AGENT, properties.userAgent())
                .build();
    }

    public SparPriceResponse fetch(String articleId, String outletCode) {
        Objects.requireNonNull(articleId, "articleId");
        Objects.requireNonNull(outletCode, "outletCode");

        ResponseEntity<byte[]> response = get(uri(articleId, outletCode), articleId);
        byte[] body = response.getBody() == null ? new byte[0] : response.getBody();

        LocalDate observedOn = LocalDate.now(clock);
        try {
            archive.store(List.of("spar", "price", observedOn.toString(), outletCode, articleId + ".json"), body);
        } catch (IOException | IllegalArgumentException e) {
            throw new SparPriceFetchException(articleId, response.getStatusCode().value(),
                    "could not archive the raw body", e);
        }

        SparPrice price = parser.parse(articleId, new String(body, StandardCharsets.UTF_8));
        return new SparPriceResponse(price, remainingRequests(response.getHeaders(), articleId));
    }

    private URI uri(String articleId, String outletCode) {
        String priceUrl = properties.priceUrl();
        if (priceUrl == null || priceUrl.isBlank()) {
            throw new IllegalStateException("spar.api.price-url is not set: Spar ingestion is opt-in");
        }
        return UriComponentsBuilder.fromUriString(priceUrl)
                .queryParam("articleId", "{articleId}")
                .queryParam("outlet", "{outlet}")
                .encode()
                .buildAndExpand(articleId, outletCode)
                .toUri();
    }

    private ResponseEntity<byte[]> get(URI uri, String articleId) {
        try {
            return restClient.get().uri(uri).retrieve().toEntity(byte[].class);
        } catch (RestClientResponseException e) {
            throw new SparPriceFetchException(articleId, e.getStatusCode().value(), e.getStatusText(), e);
        } catch (RestClientException e) {
            throw new SparPriceFetchException(articleId, null, e.getMessage(), e);
        }
    }

    private static Integer remainingRequests(HttpHeaders headers, String articleId) {
        String value = headers.getFirst(REMAINING_REQUESTS);
        if (value == null) {
            log.warn("Spar price for article {}: no {} header", articleId, REMAINING_REQUESTS);
            return null;
        }
        try {
            int remaining = Integer.parseInt(value.strip());
            if (remaining >= 0) {
                return remaining;
            }
        } catch (NumberFormatException ignored) {
        }
        log.warn("Spar price for article {}: unreadable {} header '{}'", articleId, REMAINING_REQUESTS, value);
        return null;
    }
}
