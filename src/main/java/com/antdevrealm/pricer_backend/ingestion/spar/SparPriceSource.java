package com.antdevrealm.pricer_backend.ingestion.spar;

import com.antdevrealm.pricer_backend.ingestion.archive.RawPayloadArchive;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

@Component
public class SparPriceSource {

    private final SparPriceHttpClient httpClient;
    private final RawPayloadArchive archive;
    private final SparPriceParser parser;
    private final Clock clock;

    public SparPriceSource(SparPriceHttpClient httpClient, RawPayloadArchive archive, SparPriceParser parser,
                           Clock clock) {
        this.httpClient = httpClient;
        this.archive = archive;
        this.parser = parser;
        this.clock = clock;
    }

    public SparPriceResponse fetch(String articleId, String outletCode) {
        SparPriceHttpResponse response = httpClient.get(articleId, outletCode);

        LocalDate observedOn = LocalDate.now(clock);
        try {
            archive.store(List.of("spar", "price", observedOn.toString(), outletCode, articleId + ".json"),
                    response.body());
        } catch (IOException | IllegalArgumentException e) {
            throw new SparPriceFetchException(articleId, null, "could not archive the raw body", e);
        }

        SparPrice price = parser.parse(articleId, new String(response.body(), StandardCharsets.UTF_8));
        return new SparPriceResponse(price, response.remainingRequests());
    }
}
