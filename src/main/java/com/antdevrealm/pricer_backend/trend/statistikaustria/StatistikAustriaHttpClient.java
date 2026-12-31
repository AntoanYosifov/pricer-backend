package com.antdevrealm.pricer_backend.trend.statistikaustria;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;

@Component
class StatistikAustriaHttpClient {

    private final RestClient restClient;

    StatistikAustriaHttpClient(RestClient.Builder builder, StatistikAustriaProperties statistikAustriaProperties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(statistikAustriaProperties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(statistikAustriaProperties.readTimeout());

        this.restClient = builder.clone()
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.USER_AGENT, statistikAustriaProperties.userAgent())
                .build();
    }

    String get(String url) {
        if (url == null || url.isBlank()) {
            throw new StatistikAustriaException("the address of a file is not set");
        }
        ResponseEntity<byte[]> response;
        try {
            response = restClient.get().uri(URI.create(url)).retrieve().toEntity(byte[].class);
        } catch (RestClientException | IllegalArgumentException e) {
            throw new StatistikAustriaException("GET " + url + " failed: " + e.getMessage(), e);
        }
        // Redirects are not followed, and RestClient only raises on 4xx and 5xx.
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new StatistikAustriaException("GET " + url + " answered " + response.getStatusCode().value());
        }
        byte[] body = response.getBody();
        return body == null ? "" : new String(body, StandardCharsets.UTF_8);
    }
}
