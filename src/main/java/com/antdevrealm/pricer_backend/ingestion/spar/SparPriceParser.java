package com.antdevrealm.pricer_backend.ingestion.spar;

import com.antdevrealm.pricer_backend.ingestion.spar.dto.SparPriceDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Only a payload for another article, a missing or invalid {@code calculatedPrice}, or a body that isn't a JSON
 * object fails the parse. Every other field is optional: an unreadable value becomes {@code null} plus an entry
 * in {@link SparPriceDto#warnings()}, so a broken secondary field never costs the day's price.
 */
@Component
public class SparPriceParser {

    private static final Logger log = LoggerFactory.getLogger(SparPriceParser.class);

    private static final BigDecimal MONEY_MAX = new BigDecimal("99999999.99");
    private static final int MONEY_SCALE = 2;
    private static final Column UNIT_PRICE = new Column(12, 4);
    private static final Column UNIT_QUANTITY = new Column(10, 3);
    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final String NO_PRICE_ERROR_CODE = "10004";

    // Without it the tree holds floats as double: 6.3656499999999999 would arrive as 6.36565.
    private final ObjectMapper mapper = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    public SparPriceDto parse(String requestedArticleId, String body) {
        Objects.requireNonNull(requestedArticleId, "requestedArticleId");
        JsonNode root = read(requestedArticleId, body);

        String payloadId = articleId(requestedArticleId, root.get("articleId"));
        if (!requestedArticleId.equals(payloadId)) {
            throw new SparPriceParseException(requestedArticleId, "payload is for article " + payloadId, null);
        }

        BigDecimal price;
        try {
            price = requiredMoney(root.get("calculatedPrice"));
        } catch (IllegalArgumentException e) {
            throw new SparPriceParseException(requestedArticleId, "calculatedPrice " + e.getMessage(), null);
        }

        Warnings warnings = new Warnings(requestedArticleId);
        JsonNode statt = root.get("stattPrice");
        BigDecimal regularPrice = isAbsent(statt) ? price : warnings.optional("stattPrice", () -> requiredMoney(statt));
        BigDecimal omnibus = warnings.optional("omnibusPrice", () -> optionalMoney(root.get("omnibusPrice")));
        ComparisonPrice comparisonPrice =
                warnings.optional("comparisonPrice", () -> comparison(root.get("comparisonPrice")));
        LocalDate forDate = warnings.optional("forDate", () -> date(root.get("forDate")));

        JsonNode flags = warnings.optional("aktionsKennzeichen", () -> object(root.get("aktionsKennzeichen")));
        JsonNode reduced = flags == null ? null
                : warnings.optional("preisGesenkt", () -> object(flags.get("preisGesenkt")));
        Boolean isReduced = flag(warnings, reduced, "isPreisGesenkt");
        String reason = reduced == null ? null
                : warnings.optional("preisGesenktType", () -> text(reduced.get("preisGesenktType")));

        return new SparPriceDto(
                payloadId,
                price,
                regularPrice,
                omnibus,
                comparisonPrice == null ? null : comparisonPrice.price(),
                comparisonPrice == null ? null : comparisonPrice.quantity(),
                comparisonPrice == null ? null : comparisonPrice.unit(),
                forDate,
                flag(warnings, flags, "inAngebot"),
                flag(warnings, flags, "hasAktionsPrice"),
                flag(warnings, flags, "immerBillig"),
                isReduced,
                reduced == null ? null : warnings.optional("preisGesenktAb", () -> date(reduced.get("preisGesenktAb"))),
                Boolean.TRUE.equals(isReduced) ? reason : null,
                flag(warnings, flags, "mengenRabatt"),
                flag(warnings, flags, "prozentRabatt"),
                flag(warnings, flags, "hasAppVoucher"),
                warnings.list());
    }

    /**
     * Spar's answer when it has no price for the article on that date: a 404 carrying {@code data.errorCode}
     * {@code "10004"}. It looks the same for a delisted article, an unknown id and a date outside the window.
     */
    public boolean isNoPrice(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JacksonException | NumberFormatException e) {
            return false;
        }
        JsonNode code = root == null ? null : root.path("data").path("errorCode");
        return code != null && code.isString() && NO_PRICE_ERROR_CODE.equals(code.stringValue());
    }

    private JsonNode read(String articleId, String body) {
        if (body == null || body.isBlank()) {
            throw new SparPriceParseException(articleId, "response body is empty", null);
        }
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JacksonException e) {
            throw new SparPriceParseException(articleId, "response is not JSON: " + e.getOriginalMessage(), e);
        } catch (NumberFormatException e) {
            throw new SparPriceParseException(articleId, "response holds a number beyond Jackson's limits: " + e.getMessage(), e);
        }
        if (root == null || !root.isObject()) {
            throw new SparPriceParseException(articleId, "response is not a JSON object", null);
        }
        return root;
    }

    private static String articleId(String requestedArticleId, JsonNode node) {
        if (isAbsent(node)) {
            return null;
        }
        if (node.isString()) {
            return node.stringValue();
        }
        if (node.isIntegralNumber()) {
            return node.asString();
        }
        throw new SparPriceParseException(requestedArticleId, "articleId is not a string or an integer: " + node, null);
    }

    private static boolean isAbsent(JsonNode node) {
        return node == null || node.isNull();
    }

    private static BigDecimal optionalMoney(JsonNode node) {
        return isAbsent(node) ? null : requiredMoney(node);
    }

    private static BigDecimal requiredMoney(JsonNode node) {
        if (isAbsent(node)) {
            throw new IllegalArgumentException("is missing");
        }
        BigDecimal value = number(node);
        if (value.signum() < 0) {
            throw new IllegalArgumentException("is negative: " + value);
        }
        if (value.signum() == 0) {
            throw new IllegalArgumentException("is zero");
        }
        if (value.compareTo(MONEY_MAX) > 0) {
            throw new IllegalArgumentException("does not fit numeric(10,2): " + node);
        }
        if (value.stripTrailingZeros().scale() > MONEY_SCALE) {
            throw new IllegalArgumentException("has more than 2 decimals: " + node);
        }
        return value.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);
    }

    private static ComparisonPrice comparison(JsonNode node) {
        JsonNode object = object(node);
        if (object == null) {
            return null;
        }
        return new ComparisonPrice(
                UNIT_PRICE.fit(optionalNumber(object.get("price"))),
                UNIT_QUANTITY.fit(optionalNumber(object.get("quantity"))),
                text(object.get("unit")));
    }

    private static LocalDate date(JsonNode node) {
        String value = text(node);
        if (value == null) {
            return null;
        }
        if (!ISO_DATE.matcher(value).matches()) {
            throw new IllegalArgumentException("is not a YYYY-MM-DD date: '" + value + "'");
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("is not a calendar date: '" + value + "'");
        }
    }

    private static Boolean flag(Warnings warnings, JsonNode parent, String name) {
        if (parent == null) {
            return null;
        }
        JsonNode node = parent.get(name);
        return warnings.optional(name, () -> {
            if (isAbsent(node)) {
                return null;
            }
            if (!node.isBoolean()) {
                throw new IllegalArgumentException("is not a boolean: " + node);
            }
            return node.booleanValue();
        });
    }

    private static JsonNode object(JsonNode node) {
        if (isAbsent(node)) {
            return null;
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException("is not an object: " + node);
        }
        return node;
    }

    private static String text(JsonNode node) {
        if (isAbsent(node)) {
            return null;
        }
        if (!node.isString()) {
            throw new IllegalArgumentException("is not a string: " + node);
        }
        String value = node.stringValue();
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("contains U+0000, which Postgres text cannot store");
        }
        return value;
    }

    private static BigDecimal optionalNumber(JsonNode node) {
        return isAbsent(node) ? null : number(node);
    }

    private static BigDecimal number(JsonNode node) {
        if (!node.isNumber()) {
            throw new IllegalArgumentException("is not a number: " + node);
        }
        return node.decimalValue();
    }

    private record ComparisonPrice(BigDecimal price, BigDecimal quantity, String unit) {
    }

    private record Column(int precision, int scale) {

        // Checked before setScale: 1E10000000 would otherwise expand to ten million digits first.
        BigDecimal fit(BigDecimal value) {
            if (value == null) {
                return null;
            }
            BigDecimal limit = BigDecimal.TEN.pow(precision - scale);
            if (value.abs().compareTo(limit) >= 0) {
                throw new IllegalArgumentException(value + " does not fit numeric(" + precision + "," + scale + ")");
            }
            BigDecimal halfUnit = new BigDecimal(5).scaleByPowerOfTen(-scale - 1);
            if (value.abs().compareTo(halfUnit) < 0) {
                return BigDecimal.ZERO.setScale(scale);
            }
            BigDecimal fitted = value.setScale(scale, RoundingMode.HALF_UP);
            if (fitted.abs().compareTo(limit) >= 0) {
                throw new IllegalArgumentException(value + " does not fit numeric(" + precision + "," + scale + ")");
            }
            return fitted;
        }
    }

    private static final class Warnings {

        private final String articleId;
        private final List<String> list = new ArrayList<>();

        Warnings(String articleId) {
            this.articleId = articleId;
        }

        <T> T optional(String field, Supplier<T> parse) {
            try {
                return parse.get();
            } catch (IllegalArgumentException | ArithmeticException e) {
                String warning = field + " " + e.getMessage() + ": dropped, price kept";
                list.add(warning);
                log.warn("Spar price for article {}: {}", articleId, warning);
                return null;
            }
        }

        List<String> list() {
            return list;
        }
    }
}
