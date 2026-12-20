package com.antdevrealm.pricer_backend.ingestion.spar;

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

import java.net.URI;
import java.net.http.HttpClient;
import java.util.Objects;

@Component
public class SparPriceHttpClient {

    static final String REMAINING_REQUESTS = "x-remaining-requests";

    private static final Logger log = LoggerFactory.getLogger(SparPriceHttpClient.class);

    private final RestClient restClient;
    private final String priceUrl;

    public SparPriceHttpClient(RestClient.Builder builder, SparApiProperties sparApiProperties) {
        this.priceUrl = sparApiProperties.priceUrl();

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(sparApiProperties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(sparApiProperties.readTimeout());

        this.restClient = builder.clone()
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.USER_AGENT, sparApiProperties.userAgent())
                .build();
    }

    SparPriceHttpResponse get(String articleId, String outletCode) {
        Objects.requireNonNull(articleId, "articleId");
        Objects.requireNonNull(outletCode, "outletCode");

        ResponseEntity<byte[]> response;
        try {
            response = restClient.get().uri(uri(articleId, outletCode)).retrieve().toEntity(byte[].class);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            HttpHeaders headers = e.getResponseHeaders() == null ? new HttpHeaders() : e.getResponseHeaders();
            Integer remaining = remainingRequests(headers, articleId);
            if (status == 404) {
                return new SparPriceHttpResponse(status, e.getResponseBodyAsByteArray(), remaining);
            }
            throw new SparPriceFetchException(articleId, status, remaining, e.getStatusText(), e);
        } catch (RestClientException e) {
            throw new SparPriceFetchException(articleId, null, null, e.getMessage(), e);
        }
        // RestClient only raises on 4xx/5xx, and redirects are not followed: a 3xx would arrive here as success.
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new SparPriceFetchException(articleId, response.getStatusCode().value(),
                    remainingRequests(response.getHeaders(), articleId), "not a 2xx response", null);
        }

        byte[] body = response.getBody() == null ? new byte[0] : response.getBody();
        return new SparPriceHttpResponse(response.getStatusCode().value(), body,
                remainingRequests(response.getHeaders(), articleId));
    }

    private URI uri(String articleId, String outletCode) {
        if (priceUrl == null || priceUrl.isBlank()) {
            throw new IllegalStateException("spar.api.price-url is not set: Spar ingestion is opt-in");
        }
        if (priceUrl.contains("?")) {
            throw new IllegalStateException("spar.api.price-url must be the route only, without a query");
        }
        return UriComponentsBuilder.fromUriString(priceUrl)
                .queryParam("articleId", "{articleId}")
                .queryParam("outlet", "{outlet}")
                .encode()
                .buildAndExpand(articleId, outletCode)
                .toUri();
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
