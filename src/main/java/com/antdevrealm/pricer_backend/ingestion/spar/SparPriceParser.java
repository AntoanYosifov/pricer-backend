package com.antdevrealm.pricer_backend.ingestion.spar;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.type.LogicalType;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Component
public class SparPriceParser {

    private static final Logger log = LoggerFactory.getLogger(SparPriceParser.class);

    private static final int MONEY_PRECISION = 10;
    private static final int MONEY_SCALE = 2;
    private static final int UNIT_PRICE_SCALE = 4;
    private static final int UNIT_QUANTITY_SCALE = 3;
    private static final int UNIT_PRICE_PRECISION = 12;
    private static final int UNIT_QUANTITY_PRECISION = 10;

    private final ObjectMapper mapper = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            // Default coercion would turn "inAngebot": 5 into true: an invented promo fact.
            .withCoercionConfig(LogicalType.Boolean, cfg -> cfg
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.String, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.EmptyString, CoercionAction.Fail))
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
        BigDecimal statt = money(requestedArticleId, "stattPrice", payload.stattPrice());
        BigDecimal omnibus = money(requestedArticleId, "omnibusPrice", payload.omnibusPrice());

        List<String> warnings = new ArrayList<>();
        ComparisonPrice comparison = comparison(requestedArticleId, payload.comparisonPrice(), warnings);
        Flags flags = payload.aktionsKennzeichen() == null ? Flags.NONE : payload.aktionsKennzeichen();
        PreisGesenkt reduced = flags.preisGesenkt() == null ? PreisGesenkt.NONE : flags.preisGesenkt();
        boolean isReduced = Boolean.TRUE.equals(reduced.isPreisGesenkt());

        return new SparPrice(
                payload.articleId(),
                price,
                statt != null ? statt : price,
                omnibus,
                comparison == null ? null : comparison.price(),
                comparison == null ? null : comparison.quantity(),
                comparison == null ? null : comparison.unit(),
                date(requestedArticleId, "forDate", payload.forDate()),
                flags.inAngebot(),
                flags.hasAktionsPrice(),
                flags.immerBillig(),
                reduced.isPreisGesenkt(),
                date(requestedArticleId, "preisGesenktAb", reduced.preisGesenktAb()),
                isReduced ? reduced.preisGesenktType() : null,
                flags.mengenRabatt(),
                flags.prozentRabatt(),
                flags.hasAppVoucher(),
                warnings);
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
        if (value.signum() == 0) {
            throw new SparPriceParseException(articleId, field + " is zero", null);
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

    // Text, not LocalDate: Jackson would read a bare number as an epoch day and invent a date.
    private static LocalDate date(String articleId, String field, String value) {
        if (value == null) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new SparPriceParseException(articleId, field + " is not a YYYY-MM-DD date: '" + value + "'", e);
        }
    }

    private ComparisonPrice comparison(String articleId, JsonNode node, List<String> warnings) {
        if (node == null || node.isNull()) {
            return null;
        }
        try {
            ComparisonPrice raw = mapper.treeToValue(node, ComparisonPrice.class);
            return new ComparisonPrice(
                    scaled(raw.price(), UNIT_PRICE_SCALE, UNIT_PRICE_PRECISION),
                    scaled(raw.quantity(), UNIT_QUANTITY_SCALE, UNIT_QUANTITY_PRECISION),
                    raw.unit());
        } catch (JacksonException | IllegalArgumentException e) {
            String warning = "unreadable comparisonPrice " + node + " dropped, price kept: " + e.getMessage();
            warnings.add(warning);
            log.warn("Spar price for article {}: {}", articleId, warning);
            return null;
        }
    }

    private static BigDecimal scaled(BigDecimal value, int scale, int precision) {
        if (value == null) {
            return null;
        }
        BigDecimal scaled = value.setScale(scale, RoundingMode.HALF_UP);
        if (scaled.precision() > precision) {
            throw new IllegalArgumentException(value + " does not fit numeric(" + precision + "," + scale + ")");
        }
        return scaled;
    }

    private record Payload(
            String articleId,
            BigDecimal calculatedPrice,
            BigDecimal stattPrice,
            BigDecimal omnibusPrice,
            String forDate,
            JsonNode comparisonPrice,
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

    private record PreisGesenkt(Boolean isPreisGesenkt, String preisGesenktAb, String preisGesenktType) {

        static final PreisGesenkt NONE = new PreisGesenkt(null, null, null);
    }
}
