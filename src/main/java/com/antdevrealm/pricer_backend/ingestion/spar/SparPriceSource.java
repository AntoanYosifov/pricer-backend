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

    private final SparPriceHttpClient sparPriceHttpClient;
    private final RawPayloadArchive rawPayloadArchive;
    private final SparPriceParser sparPriceParser;
    private final Clock clock;

    public SparPriceSource(SparPriceHttpClient sparPriceHttpClient, RawPayloadArchive rawPayloadArchive,
                           SparPriceParser sparPriceParser, Clock clock) {
        this.sparPriceHttpClient = sparPriceHttpClient;
        this.rawPayloadArchive = rawPayloadArchive;
        this.sparPriceParser = sparPriceParser;
        this.clock = clock;
    }

    public SparPriceResponse fetch(String articleId, String outletCode) {
        SparPriceHttpResponse sparPriceHttpResponse = sparPriceHttpClient.get(articleId, outletCode);
        String body = new String(sparPriceHttpResponse.body(), StandardCharsets.UTF_8);

        if (sparPriceHttpResponse.isNotFound()) {
            if (!sparPriceParser.isNoPrice(body)) {
                throw new SparPriceFetchException(articleId, sparPriceHttpResponse.status(),
                        sparPriceHttpResponse.remainingRequests(), "404 without Spar's no-price code", null);
            }
            archive(articleId, outletCode, articleId + ".no-price.json", sparPriceHttpResponse);
            return new SparPriceResponse.NoPrice(articleId, sparPriceHttpResponse.remainingRequests());
        }

        archive(articleId, outletCode, articleId + ".json", sparPriceHttpResponse);
        SparPriceDto sparPriceDto;
        try {
            sparPriceDto = sparPriceParser.parse(articleId, body);
        } catch (SparPriceParseException e) {
            e.attachRemainingRequests(sparPriceHttpResponse.remainingRequests());
            throw e;
        }
        return new SparPriceResponse.Priced(sparPriceDto, sparPriceHttpResponse.remainingRequests());
    }

    private void archive(String articleId, String outletCode, String fileName,
                         SparPriceHttpResponse sparPriceHttpResponse) {
        LocalDate observedOn = LocalDate.now(clock);
        try {
            rawPayloadArchive.store(List.of("spar", "price", observedOn.toString(), outletCode, fileName),
                    sparPriceHttpResponse.body());
        } catch (IOException | IllegalArgumentException e) {
            throw new SparPriceFetchException(articleId, null, sparPriceHttpResponse.remainingRequests(),
                    "could not archive the raw body", e);
        }
    }
}
