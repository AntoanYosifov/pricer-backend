package com.antdevrealm.pricer_backend.ingestion.spar;

import com.antdevrealm.pricer_backend.ingestion.archive.RawPayloadArchive;
import com.antdevrealm.pricer_backend.ingestion.spar.dto.SparPriceDto;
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
        String body = new String(response.body(), StandardCharsets.UTF_8);

        if (response.isNotFound()) {
            if (!parser.isNoPrice(body)) {
                throw new SparPriceFetchException(articleId, response.status(), response.remainingRequests(),
                        "404 without Spar's no-price code", null);
            }
            archive(articleId, outletCode, articleId + ".no-price.json", response);
            return new SparPriceResponse.NoPrice(articleId, response.remainingRequests());
        }

        archive(articleId, outletCode, articleId + ".json", response);
        SparPriceDto price;
        try {
            price = parser.parse(articleId, body);
        } catch (SparPriceParseException e) {
            e.attachRemainingRequests(response.remainingRequests());
            throw e;
        }
        return new SparPriceResponse.Priced(price, response.remainingRequests());
    }

    private void archive(String articleId, String outletCode, String fileName, SparPriceHttpResponse response) {
        LocalDate observedOn = LocalDate.now(clock);
        try {
            archive.store(List.of("spar", "price", observedOn.toString(), outletCode, fileName), response.body());
        } catch (IOException | IllegalArgumentException e) {
            throw new SparPriceFetchException(articleId, null, response.remainingRequests(),
                    "could not archive the raw body", e);
        }
    }
}
