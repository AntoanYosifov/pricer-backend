package com.antdevrealm.pricer_backend.ingestion.spar;

import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Objects;

@Component
public class SparPriceParser {

    private static final int MONEY_PRECISION = 10;
    private static final int MONEY_SCALE = 2;
    private static final int UNIT_PRICE_SCALE = 4;
    private static final int UNIT_QUANTITY_SCALE = 3;

    private final ObjectMapper mapper = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    public SparPrice parse(String requestedArticleId, String body) {
        Objects.requireNonNull(requestedArticleId, "requestedArticleId");
        Payload payload = read(requestedArticleId, body);

        if (!requestedArticleId.equals(payload.articleId())) {
            throw new SparPriceParseException(requestedArticleId,
                    "payload is for article " + payload.articleId(), null);
        }
        if (payload.calculatedPrice() == null) {
            throw new SparPriceParseException(requestedArticleId, "calculatedPrice is missing", null);
        }

        BigDecimal price = money(requestedArticleId, "calculatedPrice", payload.calculatedPrice());
        if (price.signum() == 0) {
            throw new SparPriceParseException(requestedArticleId, "calculatedPrice is zero", null);
        }
        BigDecimal statt = money(requestedArticleId, "stattPrice", payload.stattPrice());
        BigDecimal omnibus = money(requestedArticleId, "omnibusPrice", payload.omnibusPrice());

        ComparisonPrice comparison = payload.comparisonPrice();
        Flags flags = payload.aktionsKennzeichen() == null ? Flags.NONE : payload.aktionsKennzeichen();
        PreisGesenkt reduced = flags.preisGesenkt() == null ? PreisGesenkt.NONE : flags.preisGesenkt();
        boolean isReduced = Boolean.TRUE.equals(reduced.isPreisGesenkt());

        return new SparPrice(
                payload.articleId(),
                price,
                statt != null ? statt : price,
                omnibus,
                comparison == null ? null : scaled(comparison.price(), UNIT_PRICE_SCALE),
                comparison == null ? null : scaled(comparison.quantity(), UNIT_QUANTITY_SCALE),
                comparison == null ? null : comparison.unit(),
                payload.forDate(),
                flags.inAngebot(),
                flags.hasAktionsPrice(),
                flags.immerBillig(),
                reduced.isPreisGesenkt(),
                reduced.preisGesenktAb(),
                isReduced ? reduced.preisGesenktType() : null,
                flags.mengenRabatt(),
                flags.prozentRabatt(),
                flags.hasAppVoucher());
    }

    private Payload read(String articleId, String body) {
        if (body == null || body.isBlank()) {
            throw new SparPriceParseException(articleId, "response body is empty", null);
        }
        Payload payload;
        try {
            payload = mapper.readValue(body, Payload.class);
        } catch (JacksonException e) {
            throw new SparPriceParseException(articleId, "response is not a price payload: " + e.getOriginalMessage(), e);
        }
        if (payload == null) {
            throw new SparPriceParseException(articleId, "response body is JSON null", null);
        }
        return payload;
    }

    private static BigDecimal money(String articleId, String field, BigDecimal value) {
        if (value == null) {
            return null;
        }
        if (value.signum() < 0) {
            throw new SparPriceParseException(articleId, field + " is negative: " + value, null);
        }
        BigDecimal scaled;
        try {
            scaled = value.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw new SparPriceParseException(articleId, field + " has more than 2 decimals: " + value, e);
        }
        if (scaled.precision() > MONEY_PRECISION) {
            throw new SparPriceParseException(articleId, field + " does not fit numeric(10,2): " + value, null);
        }
        return scaled;
    }

    private static BigDecimal scaled(BigDecimal value, int scale) {
        return value == null ? null : value.setScale(scale, RoundingMode.HALF_UP);
    }

    private record Payload(
            String articleId,
            BigDecimal calculatedPrice,
            BigDecimal stattPrice,
            BigDecimal omnibusPrice,
            LocalDate forDate,
            ComparisonPrice comparisonPrice,
            Flags aktionsKennzeichen) {
    }

    private record ComparisonPrice(BigDecimal price, BigDecimal quantity, String unit) {
    }

    private record Flags(
            Boolean inAngebot,
            Boolean hasAktionsPrice,
            Boolean immerBillig,
            Boolean mengenRabatt,
            Boolean prozentRabatt,
            Boolean hasAppVoucher,
            PreisGesenkt preisGesenkt) {

        static final Flags NONE = new Flags(null, null, null, null, null, null, null);
    }

    private record PreisGesenkt(Boolean isPreisGesenkt, LocalDate preisGesenktAb, String preisGesenktType) {

        static final PreisGesenkt NONE = new PreisGesenkt(null, null, null);
    }
}
