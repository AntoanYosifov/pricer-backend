package com.antdevrealm.pricer_backend.ingestion.spar;

import com.antdevrealm.pricer_backend.ingestion.spar.dto.SparPriceDto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Contract tests for {@link SparPriceParser}, written from issue #22 and the docs only.
 * Every failure case is a "mutation" of a body that parses cleanly (see {@link #VALID}), so the
 * only defect in the input is the one under test and the typed exception can only come from it.
 */
class SparPriceParserTest {

    private static final String ID = "1407969";

    private static final String VALID = """
            {"articleId":"1407969","calculatedPrice":1.59,"forDate":"2026-11-14",
             "comparisonPrice":{"price":6.36,"quantity":1,"unit":"KG"}}""";

    private final SparPriceParser parser = new SparPriceParser();

    private SparPriceDto parse(String body) {
        return parser.parse(ID, body);
    }

    private static String body(String fields) {
        return "{\"articleId\":\"" + ID + "\"," + fields + "}";
    }

    private static String promo(String flags) {
        return body("\"calculatedPrice\":1.59,\"aktionsKennzeichen\":{" + flags + "}");
    }

    private void assertTypedFailure(String requestedId, String body) {
        assertThatThrownBy(() -> parser.parse(requestedId, body))
                .isInstanceOf(SparPriceParseException.class)
                .hasMessageContaining(requestedId)
                .satisfies(e -> assertThat(((SparPriceParseException) e).articleId()).isEqualTo(requestedId));
    }

    private void assertTypedFailure(String body) {
        assertTypedFailure(ID, body);
    }

    // review fixes, PR #23

    @Test
    void comparisonPriceIsRoundedFromTheExactDecimalNeverThroughADouble() {
        SparPriceDto p = parse(body(cmp("6.3656499999999999", "1")));

        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("6.3656"));
    }

    @Test
    void hugeExponentInCalculatedPriceFailsWithoutExpandingIt() {
        assertTimeoutPreemptively(Duration.ofMillis(500),
                () -> assertTypedFailure(body("\"calculatedPrice\":1E10000000")));
    }

    @Test
    void hugeExponentInComparisonPriceIsDroppedWithoutExpandingIt() {
        assertTimeoutPreemptively(Duration.ofMillis(500),
                () -> assertDropped(body(cmp("1E10000000", "1")), "comparisonPrice", SparPriceDto::sourceUnitPrice));
    }

    @ParameterizedTest
    @ValueSource(strings = {"+10000-01-01", "-0001-01-01", "+2026-11-14", "２０２６-11-14"})
    void forDateWithASignedOrNonAsciiYearIsDropped(String forDate) {
        assertDropped(body("\"calculatedPrice\":1.59,\"forDate\":\"" + forDate + "\""), "forDate",
                SparPriceDto::sourcePriceDate);
    }

    @Test
    void comparisonPriceSentAsAStringIsDroppedNeverARawException() {
        assertDropped(body(cmp("\"1E999999999\"", "1")), "comparisonPrice", SparPriceDto::sourceUnitPrice);
    }

    @Test
    void droppedStattPriceLeavesRegularPriceNullNotTheShelfPrice() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.19,\"stattPrice\":\"1,59\""));

        assertThat(p.price()).isEqualTo(new BigDecimal("1.19"));
        assertThat(p.regularPrice()).isNull();
    }

    @Test
    void everyBrokenSecondaryFieldIsReportedSeparately() {
        SparPriceDto p = parse("""
                {"articleId":"1407969","calculatedPrice":1.59,"stattPrice":"x","omnibusPrice":-1,
                 "forDate":"14.11.2026","comparisonPrice":"x",
                 "aktionsKennzeichen":{"inAngebot":5,"immerBillig":true}}""");

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.everydayLowPrice()).isTrue();
        assertThat(p.warnings()).extracting(w -> w.substring(0, w.indexOf(' ')))
                .containsExactlyInAnyOrder("stattPrice", "omnibusPrice", "forDate", "comparisonPrice", "inAngebot");
    }

    private SparPriceDto assertDropped(String body, String field, Function<SparPriceDto, Object> droppedValue) {
        SparPriceDto p = parse(body);
        assertThat(p.price()).isNotNull();
        assertThat(droppedValue.apply(p)).isNull();
        assertThat(p.warnings()).singleElement().asString().startsWith(field + " ");
        return p;
    }

    @Test
    void negativeStattPriceIsDroppedAndThePriceKept() {
        assertDropped(body("\"calculatedPrice\":1.19,\"stattPrice\":-1.59"), "stattPrice", SparPriceDto::regularPrice);
    }

    @Test
    void negativeOmnibusPriceIsDroppedAndThePriceKept() {
        assertDropped(body("\"calculatedPrice\":1.19,\"omnibusPrice\":-1.49"), "omnibusPrice", SparPriceDto::omnibusPrice);
    }

    @Test
    void nanCalculatedPriceFails() {
        assertTypedFailure(body("\"calculatedPrice\":NaN"));
    }

    @Test
    void priceWrittenWithTrailingZeroDecimalsIsAcceptedAtScaleTwo() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.500"));
        assertThat(p.price()).isEqualTo(new BigDecimal("1.50"));
        assertThat(p.price().scale()).isEqualTo(2);
    }

    @Test
    void reducedWithoutTypeKeepsReasonNull() {
        SparPriceDto p = parse(promo("\"preisGesenkt\":{\"isPreisGesenkt\":true}"));
        assertThat(p.priceReduced()).isTrue();
        assertThat(p.priceReductionReason()).isNull();
    }

    @Test
    void controlBodyParses() {
        assertThat(parse(VALID)).isNotNull();
    }

    // ---------------------------------------------------------------- mapping: hand-written bodies

    @Test
    void bodyWithComparisonPriceMapsPriceAndSourceUnitPriceWithPinnedScales() {
        SparPriceDto p = parse("""
                {"articleId":"1407969","calculatedPrice":1.59,"forDate":"2026-11-14",
                 "comparisonPrice":{"price":6.36,"quantity":1,"unit":"KG"}}""");

        assertThat(p.articleId()).isEqualTo(ID);
        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.price().scale()).isEqualTo(2);
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.omnibusPrice()).isNull();
        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("6.3600"));
        assertThat(p.sourceUnitPrice().scale()).isEqualTo(4);
        assertThat(p.sourceUnitQuantity()).isEqualTo(new BigDecimal("1.000"));
        assertThat(p.sourceUnitQuantity().scale()).isEqualTo(3);
        assertThat(p.sourceUnit()).isEqualTo("KG");
        assertThat(p.sourcePriceDate()).isEqualTo(LocalDate.of(2026, 11, 14));
    }

    @Test
    void promoWithoutComparisonPriceStillProducesRecord() {
        SparPriceDto p = parser.parse("1000001", """
                {"articleId":"1000001","calculatedPrice":1.19,"stattPrice":1.59,"omnibusPrice":1.49,
                 "forDate":"2026-11-14",
                 "aktionsKennzeichen":{"inAngebot":true,"hasAktionsPrice":true}}""");

        assertThat(p).isNotNull();
        assertThat(p.articleId()).isEqualTo("1000001");
        assertThat(p.price()).isEqualTo(new BigDecimal("1.19"));
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.omnibusPrice()).isEqualTo(new BigDecimal("1.49"));
        assertThat(p.sourceUnitPrice()).isNull();
        assertThat(p.sourceUnitQuantity()).isNull();
        assertThat(p.sourceUnit()).isNull();
        assertThat(p.onPromotion()).isTrue();
        assertThat(p.hasPromotionPrice()).isTrue();
    }

    @Test
    void bodyWithLitreComparisonPriceMapsPriceAndUnit() {
        SparPriceDto p = parser.parse("1234567", """
                {"articleId":"1234567","calculatedPrice":0.42,
                 "comparisonPrice":{"price":0.28,"quantity":1,"unit":"L"}}""");

        assertThat(p.price()).isEqualTo(new BigDecimal("0.42"));
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("0.42"));
        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("0.2800"));
        assertThat(p.sourceUnit()).isEqualTo("L");
    }

    // ---------------------------------------------------------------- mapping: regular price

    @Test
    void regularPriceFallsBackToCalculatedPriceWhenStattPriceAbsent() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59"));
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("1.59"));
    }

    @Test
    void regularPriceFallsBackToCalculatedPriceWhenStattPriceIsNull() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,\"stattPrice\":null"));
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("1.59"));
    }

    @Test
    void regularPriceUsesStattPriceWhenPresent() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.19,\"stattPrice\":1.59"));
        assertThat(p.price()).isEqualTo(new BigDecimal("1.19"));
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("1.59"));
    }

    @Test
    void omnibusPriceNullWhenAbsentOrNull() {
        assertThat(parse(body("\"calculatedPrice\":1.59")).omnibusPrice()).isNull();
        assertThat(parse(body("\"calculatedPrice\":1.59,\"omnibusPrice\":null")).omnibusPrice()).isNull();
    }

    // ---------------------------------------------------------------- money and scale

    @ParameterizedTest
    @ValueSource(strings = {"1.7", "2", "1.70", "0.5", "12.3", "100"})
    void moneyIsPinnedToScaleTwoForCalculatedStattAndOmnibus(String raw) {
        SparPriceDto p = parse(body("\"calculatedPrice\":" + raw + ",\"stattPrice\":" + raw
                + ",\"omnibusPrice\":" + raw));

        BigDecimal expected = new BigDecimal(raw).setScale(2);
        assertThat(p.price()).isEqualTo(expected);
        assertThat(p.price().scale()).isEqualTo(2);
        assertThat(p.regularPrice()).isEqualTo(expected);
        assertThat(p.regularPrice().scale()).isEqualTo(2);
        assertThat(p.omnibusPrice()).isEqualTo(expected);
        assertThat(p.omnibusPrice().scale()).isEqualTo(2);
    }

    @Test
    void fallbackRegularPriceAlsoHasScaleTwo() {
        SparPriceDto p = parse(body("\"calculatedPrice\":2"));
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("2.00"));
        assertThat(p.regularPrice().scale()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.599", "1.005", "1.591", "0.001", "1.5999999"})
    void calculatedPriceWithMoreThanTwoDecimalsFailsInsteadOfRounding(String raw) {
        assertTypedFailure(body("\"calculatedPrice\":" + raw));
    }

    @Test
    void stattPriceWithMoreThanTwoDecimalsIsDroppedAndThePriceKept() {
        assertDropped(body("\"calculatedPrice\":1.19,\"stattPrice\":1.599"), "stattPrice", SparPriceDto::regularPrice);
    }

    @Test
    void omnibusPriceWithMoreThanTwoDecimalsIsDroppedAndThePriceKept() {
        assertDropped(body("\"calculatedPrice\":1.19,\"omnibusPrice\":1.495"), "omnibusPrice", SparPriceDto::omnibusPrice);
    }

    @Test
    void sourceUnitPriceIsRoundedHalfUpToScaleFour() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,"
                + "\"comparisonPrice\":{\"price\":6.36565,\"quantity\":1,\"unit\":\"KG\"}"));
        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("6.3657"));
        assertThat(p.sourceUnitPrice().scale()).isEqualTo(4);
    }

    @Test
    void sourceUnitPriceRoundsDownBelowTheHalf() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,"
                + "\"comparisonPrice\":{\"price\":6.36554,\"quantity\":1,\"unit\":\"KG\"}"));
        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("6.3655"));
    }

    @Test
    void sourceUnitQuantityIsRoundedHalfUpToScaleThree() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,"
                + "\"comparisonPrice\":{\"price\":6.36,\"quantity\":0.2505,\"unit\":\"KG\"}"));
        assertThat(p.sourceUnitQuantity()).isEqualTo(new BigDecimal("0.251"));
        assertThat(p.sourceUnitQuantity().scale()).isEqualTo(3);
    }

    @Test
    void sourceUnitFieldsWithFewDecimalsAreStillPaddedToTheColumnScales() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,"
                + "\"comparisonPrice\":{\"price\":6,\"quantity\":0.25,\"unit\":\"KG\"}"));
        assertThat(p.sourceUnitPrice().scale()).isEqualTo(4);
        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("6.0000"));
        assertThat(p.sourceUnitQuantity().scale()).isEqualTo(3);
        assertThat(p.sourceUnitQuantity()).isEqualTo(new BigDecimal("0.250"));
    }

    // Postgres cannot store U+0000 in text: one such value would fail the whole write batch.
    @Test
    void nulCharacterInTheComparisonUnitDropsTheComparisonPriceAndKeepsThePrice() {
        SparPriceDto p = assertDropped(body("\"calculatedPrice\":1.59,"
                        + "\"comparisonPrice\":{\"price\":6.36,\"quantity\":1,\"unit\":\"K\\u0000g\"}"),
                "comparisonPrice", SparPriceDto::sourceUnit);
        assertThat(p.sourceUnitPrice()).isNull();
    }

    @Test
    void nulCharacterInThePriceReductionReasonIsDroppedAndThePriceKept() {
        assertDropped(promo("\"preisGesenkt\":{\"isPreisGesenkt\":true,\"preisGesenktType\":\"MW\\u0000ST\"}"),
                "preisGesenktType", SparPriceDto::priceReductionReason);
    }

    @Test
    void sourceUnitIsPassedThroughUnchanged() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,"
                + "\"comparisonPrice\":{\"price\":6.36,\"quantity\":1,\"unit\":\"Kg \"}"));
        assertThat(p.sourceUnit()).isEqualTo("Kg ");
    }

    // ---------------------------------------------------------------- comparisonPrice absence

    @Test
    void absentComparisonPriceYieldsThreeNullsAndARecord() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59"));
        assertThat(p).isNotNull();
        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.sourceUnitPrice()).isNull();
        assertThat(p.sourceUnitQuantity()).isNull();
        assertThat(p.sourceUnit()).isNull();
    }

    @Test
    void explicitNullComparisonPriceIsTreatedLikeAbsent() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,\"comparisonPrice\":null"));
        assertThat(p).isNotNull();
        assertThat(p.sourceUnitPrice()).isNull();
        assertThat(p.sourceUnitQuantity()).isNull();
        assertThat(p.sourceUnit()).isNull();
    }

    // ---------------------------------------------------------------- forDate

    @Test
    void forDateMapsToSourcePriceDate() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,\"forDate\":\"2026-02-28\""));
        assertThat(p.sourcePriceDate()).isEqualTo(LocalDate.of(2026, 2, 28));
    }

    @Test
    void absentForDateYieldsNullSourcePriceDate() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59"));
        assertThat(p.sourcePriceDate()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-13-45", "14.11.2026", "not-a-date", "2026-02-30"})
    void malformedForDateIsDroppedAndThePriceKept(String forDate) {
        assertDropped(body("\"calculatedPrice\":1.59,\"forDate\":\"" + forDate + "\""), "forDate",
                SparPriceDto::sourcePriceDate);
    }

    // ---------------------------------------------------------------- promo flags

    @Test
    void eachPromoFlagMapsToItsOwnField() {
        SparPriceDto p = parse(promo("""
                "inAngebot":true,"hasAktionsPrice":false,"immerBillig":true,
                "mengenRabatt":false,"prozentRabatt":true,"hasAppVoucher":false,
                "preisGesenkt":{"isPreisGesenkt":true,"preisGesenktAb":"2026-07-01","preisGesenktType":"KA"}"""));

        assertThat(p.onPromotion()).isTrue();
        assertThat(p.hasPromotionPrice()).isFalse();
        assertThat(p.everydayLowPrice()).isTrue();
        assertThat(p.multibuyDiscount()).isFalse();
        assertThat(p.percentageDiscount()).isTrue();
        assertThat(p.appVoucher()).isFalse();
        assertThat(p.priceReduced()).isTrue();
        assertThat(p.priceReducedSince()).isEqualTo(LocalDate.of(2026, 7, 1));
        assertThat(p.priceReductionReason()).isEqualTo("KA");
    }

    @Test
    void promoFlagMappingSurvivesTheInvertedPattern() {
        SparPriceDto p = parse(promo("""
                "inAngebot":false,"hasAktionsPrice":true,"immerBillig":false,
                "mengenRabatt":true,"prozentRabatt":false,"hasAppVoucher":true,
                "preisGesenkt":{"isPreisGesenkt":false}"""));

        assertThat(p.onPromotion()).isFalse();
        assertThat(p.hasPromotionPrice()).isTrue();
        assertThat(p.everydayLowPrice()).isFalse();
        assertThat(p.multibuyDiscount()).isTrue();
        assertThat(p.percentageDiscount()).isFalse();
        assertThat(p.appVoucher()).isTrue();
        assertThat(p.priceReduced()).isFalse();
    }

    @Test
    void priceReductionReasonIsNullWhenNotReducedEvenIfPayloadSaysKA() {
        SparPriceDto p = parse(promo("""
                "preisGesenkt":{"isPreisGesenkt":false,"preisGesenktType":"KA"}"""));

        assertThat(p.priceReduced()).isFalse();
        assertThat(p.priceReductionReason()).isNull();
    }

    @Test
    void priceReductionReasonIsKeptRawWhenReduced() {
        SparPriceDto p = parse(promo("""
                "preisGesenkt":{"isPreisGesenkt":true,"preisGesenktAb":"2026-07-01","preisGesenktType":"MWST"}"""));

        assertThat(p.priceReductionReason()).isEqualTo("MWST");
    }

    @Test
    void absentAktionsKennzeichenLeavesEveryFlagNullNeverFalse() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59"));

        assertThat(p.onPromotion()).isNull();
        assertThat(p.hasPromotionPrice()).isNull();
        assertThat(p.everydayLowPrice()).isNull();
        assertThat(p.priceReduced()).isNull();
        assertThat(p.priceReducedSince()).isNull();
        assertThat(p.priceReductionReason()).isNull();
        assertThat(p.multibuyDiscount()).isNull();
        assertThat(p.percentageDiscount()).isNull();
        assertThat(p.appVoucher()).isNull();
    }

    @Test
    void emptyAktionsKennzeichenLeavesEveryFlagNullNeverFalse() {
        SparPriceDto p = parse(promo(""));

        assertThat(p.onPromotion()).isNull();
        assertThat(p.hasPromotionPrice()).isNull();
        assertThat(p.everydayLowPrice()).isNull();
        assertThat(p.priceReduced()).isNull();
        assertThat(p.multibuyDiscount()).isNull();
        assertThat(p.percentageDiscount()).isNull();
        assertThat(p.appVoucher()).isNull();
    }

    @Test
    void aFlagTheSourceDoesNotSendStaysNullWhileSentOnesAreKept() {
        SparPriceDto p = parse(promo("\"inAngebot\":true"));

        assertThat(p.onPromotion()).isTrue();
        assertThat(p.hasPromotionPrice()).isNull();
        assertThat(p.everydayLowPrice()).isNull();
        assertThat(p.multibuyDiscount()).isNull();
        assertThat(p.percentageDiscount()).isNull();
        assertThat(p.appVoucher()).isNull();
        assertThat(p.priceReduced()).isNull();
    }

    @Test
    void explicitNullFlagStaysNull() {
        SparPriceDto p = parse(promo("\"inAngebot\":null,\"immerBillig\":null"));

        assertThat(p.onPromotion()).isNull();
        assertThat(p.everydayLowPrice()).isNull();
    }

    // ---------------------------------------------------------------- unknown properties

    @Test
    void unknownPropertiesAtEveryLevelAreIgnored() {
        SparPriceDto p = parse("""
                {"articleId":"1407969","calculatedPrice":1.59,"brandNewField":{"x":[1,2,3]},
                 "comparisonPrice":{"price":6.36,"quantity":1,"unit":"KG","extra":"?"},
                 "aktionsKennzeichen":{"inAngebot":true,"neuesFlag":true,
                   "preisGesenkt":{"isPreisGesenkt":false,"novel":1}}}""");

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.sourceUnit()).isEqualTo("KG");
        assertThat(p.onPromotion()).isTrue();
        assertThat(p.priceReduced()).isFalse();
    }

    // ---------------------------------------------------------------- determinism

    @Test
    void parsingTheSameBodyTwiceGivesEqualRecords() {
        assertThat(parse(VALID)).isEqualTo(parse(VALID));
    }

    // ---------------------------------------------------------------- fail loudly: JSON

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "not json", "{", "{\"articleId\":\"1407969\",\"calculatedPrice\":1.59",
            "<html>502 Bad Gateway</html>"})
    void bodyThatIsNotValidJsonFailsWithTypedException(String garbage) {
        assertTypedFailure(garbage);
    }

    @Test
    void literalJsonNullBodyFailsWithTypedExceptionNotNullPointer() {
        assertTypedFailure("null");
    }

    @Test
    void jsonArrayBodyFailsWithTypedException() {
        assertTypedFailure("[]");
    }

    @Test
    void jsonStringBodyFailsWithTypedException() {
        assertTypedFailure("\"1.59\"");
    }

    @Test
    void trailingGarbageAfterAValidObjectIsNotValidJson() {
        assertTypedFailure(VALID + " trailing-garbage");
    }

    @Test
    void nullBodyFailsWithTypedException() {
        assertTypedFailure(ID, null);
    }

    // ---------------------------------------------------------------- fail loudly: calculatedPrice

    @Test
    void missingCalculatedPriceFails() {
        assertTypedFailure(body("\"forDate\":\"2026-11-14\""));
    }

    @Test
    void nullCalculatedPriceFails() {
        assertTypedFailure(body("\"calculatedPrice\":null"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-0.01", "-1", "-1.59", "-1000000"})
    void negativeCalculatedPriceFails(String raw) {
        assertTypedFailure(body("\"calculatedPrice\":" + raw));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"abc\"", "\"1,59\"", "true", "{}", "[]", "\"\""})
    void nonNumericCalculatedPriceFailsWithTypedException(String raw) {
        assertTypedFailure(body("\"calculatedPrice\":" + raw));
    }

    @Test
    void errorBodyWithoutPriceNeverBecomesARecord() {
        assertTypedFailure("{\"status\":404,\"error\":\"Not Found\",\"message\":\"article unknown\"}");
    }

    @Test
    void errorBodyCarryingTheRequestedArticleIdButNoPriceStillFails() {
        assertTypedFailure("{\"articleId\":\"1407969\",\"error\":\"Not Found\"}");
    }

    @Test
    void emptyObjectNeverBecomesAnAllNullRecord() {
        assertTypedFailure("{}");
    }

    @Test
    void unavailableLookingPayloadWithoutPriceFailsInsteadOfBecomingUnavailable() {
        assertTypedFailure(body("\"status\":\"UNAVAILABLE\",\"calculatedPrice\":null,\"stattPrice\":1.59"));
    }

    // ---------------------------------------------------------------- fail loudly: articleId

    @Test
    void payloadArticleIdDifferingFromTheRequestedOneFails() {
        assertTypedFailure(ID, "{\"articleId\":\"9999999\",\"calculatedPrice\":1.59}");
    }

    @Test
    void mismatchDoesNotNormaliseLeadingZeros() {
        assertTypedFailure("0012345", "{\"articleId\":\"12345\",\"calculatedPrice\":1.59}");
    }

    @Test
    void mismatchDoesNotTrimWhitespace() {
        assertTypedFailure(ID, "{\"articleId\":\" 1407969\",\"calculatedPrice\":1.59}");
    }

    @Test
    void articleIdComparisonIsExactNotAPrefixMatch() {
        assertTypedFailure("1407969", "{\"articleId\":\"14079691\",\"calculatedPrice\":1.59}");
    }

    @Test
    void missingPayloadArticleIdFailsBecauseItCannotConfirmTheRequestedOne() {
        assertTypedFailure("{\"calculatedPrice\":1.59}");
    }

    @Test
    void nullPayloadArticleIdFails() {
        assertTypedFailure("{\"articleId\":null,\"calculatedPrice\":1.59}");
    }

    @Test
    void numericPayloadArticleIdMatchingTheRequestedOneIsAccepted() {
        SparPriceDto p = parse("{\"articleId\":1407969,\"calculatedPrice\":1.59}");
        assertThat(p.articleId()).isEqualTo(ID);
    }

    @Test
    void thirteenDigitArticleIdRoundTripsAsTheOpaqueString() {
        SparPriceDto p = parser.parse("2020001016297", "{\"articleId\":\"2020001016297\",\"calculatedPrice\":1.59}");
        assertThat(p.articleId()).isEqualTo("2020001016297");
    }

    @Test
    void exceptionNamesTheRequestedArticleIdInMessageAndAccessor() {
        assertThatThrownBy(() -> parser.parse("7654321", "not json"))
                .isInstanceOf(SparPriceParseException.class)
                .hasMessageContaining("7654321")
                .satisfies(e -> assertThat(((SparPriceParseException) e).articleId()).isEqualTo("7654321"));
    }

    static Stream<Arguments> goodBodiesForNegativeControl() {
        return Stream.of(
                Arguments.of(VALID),
                Arguments.of(body("\"calculatedPrice\":0.42")),
                Arguments.of(body("\"calculatedPrice\":1.59,\"stattPrice\":1.99,\"omnibusPrice\":1.49")));
    }

    @ParameterizedTest
    @MethodSource("goodBodiesForNegativeControl")
    void wellFormedBodiesNeverThrow(String body) {
        assertThat(parse(body)).isNotNull();
    }

    private static String fixture(String name) {
        try (var in = SparPriceParserTest.class.getResourceAsStream("/fixtures/spar/" + name)) {
            assertThat(in).as("fixture %s", name).isNotNull();
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Test
    void realButterFixtureMapsPriceAndComparisonPrice() {
        SparPriceDto p = parser.parse("2020001016297", fixture("price-butter-2020001016297.json"));

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.omnibusPrice()).isNull();
        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("6.3600"));
        assertThat(p.sourceUnitQuantity()).isEqualTo(new BigDecimal("1.000"));
        assertThat(p.sourceUnit()).isEqualTo("kg");
        assertThat(p.sourcePriceDate()).isEqualTo(LocalDate.of(2026, 11, 14));
        assertThat(p.everydayLowPrice()).isTrue();
        assertThat(p.onPromotion()).isFalse();
        assertThat(p.priceReduced()).isFalse();
        assertThat(p.priceReductionReason()).isNull();
    }

    @Test
    void realBananaPromoFixtureMapsStattAndOmnibusWithoutComparisonPrice() {
        SparPriceDto p = parser.parse("6942526", fixture("price-bananas-promo-6942526.json"));

        assertThat(p.price()).isEqualTo(new BigDecimal("1.49"));
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.omnibusPrice()).isEqualTo(new BigDecimal("1.49"));
        assertThat(p.sourceUnitPrice()).isNull();
        assertThat(p.sourceUnitQuantity()).isNull();
        assertThat(p.sourceUnit()).isNull();
        assertThat(p.onPromotion()).isTrue();
        assertThat(p.hasPromotionPrice()).isTrue();
        assertThat(p.everydayLowPrice()).isFalse();
    }

    @Test
    void realWaterFixtureKeepsShelfPriceWithoutDeposit() {
        SparPriceDto p = parser.parse("2020005350939", fixture("price-water-2020005350939.json"));

        assertThat(p.price()).isEqualTo(new BigDecimal("0.42"));
        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("0.2800"));
        assertThat(p.sourceUnit()).isEqualTo("l");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.0", "0.00", "-0"})
    void zeroCalculatedPriceFails(String raw) {
        assertTypedFailure(body("\"calculatedPrice\":" + raw));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00"})
    void zeroStattOrOmnibusPriceIsDroppedAndThePriceKept(String raw) {
        assertDropped(body("\"calculatedPrice\":1.49,\"stattPrice\":" + raw), "stattPrice", SparPriceDto::regularPrice);
        assertDropped(body("\"calculatedPrice\":1.49,\"omnibusPrice\":" + raw), "omnibusPrice", SparPriceDto::omnibusPrice);
    }

    @ParameterizedTest
    @ValueSource(strings = {"123456789.12", "100000000", "1E400"})
    void moneyBeyondNumericTenTwoFailsForThePriceAndIsDroppedElsewhere(String raw) {
        assertTypedFailure(body("\"calculatedPrice\":" + raw));
        assertDropped(body("\"calculatedPrice\":1.59,\"stattPrice\":" + raw), "stattPrice", SparPriceDto::regularPrice);
        assertDropped(body("\"calculatedPrice\":1.59,\"omnibusPrice\":" + raw), "omnibusPrice", SparPriceDto::omnibusPrice);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"abc\"",
            "42",
            "[]",
            "{\"price\":\"abc\",\"quantity\":1,\"unit\":\"kg\"}",
            "{\"price\":6.36,\"quantity\":{},\"unit\":\"kg\"}",
            "{\"price\":123456789.12345,\"quantity\":1,\"unit\":\"kg\"}",
            "{\"price\":6.36,\"quantity\":12345678.9,\"unit\":\"kg\"}"
    })
    void brokenComparisonPriceIsDroppedAndThePriceIsKept(String comparison) {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,\"comparisonPrice\":" + comparison));

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.sourceUnitPrice()).isNull();
        assertThat(p.sourceUnitQuantity()).isNull();
        assertThat(p.sourceUnit()).isNull();
        assertThat(p.warnings()).singleElement().asString().contains("comparisonPrice");
    }

    @Test
    void cleanPayloadHasNoWarnings() {
        assertThat(parse(VALID).warnings()).isEmpty();
        assertThat(parser.parse("6942526", fixture("price-bananas-promo-6942526.json")).warnings()).isEmpty();
    }

    @Test
    void absentComparisonPriceIsNotAWarning() {
        assertThat(parse(body("\"calculatedPrice\":1.59")).warnings()).isEmpty();
        assertThat(parse(body("\"calculatedPrice\":1.59,\"comparisonPrice\":null")).warnings()).isEmpty();
    }

    @Test
    void largestNumericTenTwoValueIsAccepted() {
        assertThat(parse(body("\"calculatedPrice\":99999999.99")).price())
                .isEqualTo(new BigDecimal("99999999.99"));
    }

    // ---------------------------------------------------------------- round 2: adversarial additions

    private static String cmp(String price, String quantity) {
        return "\"calculatedPrice\":1.59,\"comparisonPrice\":{\"price\":" + price + ",\"quantity\":" + quantity
                + ",\"unit\":\"kg\"}";
    }

    // numeric(12,4) / numeric(10,3): rounding HALF_UP can push a value over the column bound

    @Test
    void sourceUnitPriceThatRoundsUpPastNumeric124IsDroppedAndThePriceKept() {
        SparPriceDto p = parse(body(cmp("99999999.99995", "1")));

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.sourceUnitPrice()).isNull();
        assertThat(p.sourceUnitQuantity()).isNull();
        assertThat(p.sourceUnit()).isNull();
    }

    @Test
    void sourceUnitQuantityThatRoundsUpPastNumeric103IsDroppedAndThePriceKept() {
        SparPriceDto p = parse(body(cmp("6.36", "9999999.9995")));

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.sourceUnitPrice()).isNull();
        assertThat(p.sourceUnitQuantity()).isNull();
        assertThat(p.sourceUnit()).isNull();
    }

    @Test
    void largestSourceUnitValuesThatFitTheColumnsAreKept() {
        SparPriceDto p = parse(body(cmp("99999999.9999", "9999999.999")));

        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("99999999.9999"));
        assertThat(p.sourceUnitPrice().scale()).isEqualTo(4);
        assertThat(p.sourceUnitQuantity()).isEqualTo(new BigDecimal("9999999.999"));
        assertThat(p.sourceUnitQuantity().scale()).isEqualTo(3);
        assertThat(p.sourceUnit()).isEqualTo("kg");
    }

    @Test
    void sourceUnitPriceBelowTheOverflowRoundingBoundaryIsKept() {
        SparPriceDto p = parse(body(cmp("99999999.99994", "1")));

        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("99999999.9999"));
    }

    @Test
    void partialComparisonPriceWithOnlyThePricePassesThroughAsIs() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,\"comparisonPrice\":{\"price\":6.36}"));

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("6.3600"));
        assertThat(p.sourceUnitQuantity()).isNull();
        assertThat(p.sourceUnit()).isNull();
    }

    @Test
    void emptyComparisonPriceObjectKeepsThePriceAndNeverFails() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,\"comparisonPrice\":{}"));

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.sourceUnitPrice()).isNull();
        assertThat(p.sourceUnitQuantity()).isNull();
        assertThat(p.sourceUnit()).isNull();
    }

    @Test
    void negativeComparisonPricePassesThroughAsIsAtColumnScale() {
        SparPriceDto p = parse(body(cmp("-6.36", "1")));

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("-6.3600"));
    }

    @Test
    void sourceUnitKeepsNonAsciiTextUnchanged() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,"
                + "\"comparisonPrice\":{\"price\":6.36,\"quantity\":1,\"unit\":\"Stück\"}"));

        assertThat(p.sourceUnit()).isEqualTo("Stück");
    }

    // money: scientific notation and exact decimal parsing

    @ParameterizedTest
    @ValueSource(strings = {"159E-2", "1.59E0", "0.159E1", "1590E-3"})
    void scientificNotationThatEqualsTwoDecimalsIsAcceptedAtScaleTwo(String raw) {
        SparPriceDto p = parse(body("\"calculatedPrice\":" + raw));

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.price().scale()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"19.99", "0.29", "0.07", "4.35", "1.15", "8.2", "0.57"})
    void moneyIsParsedExactlyWithNoBinaryFloatNoise(String raw) {
        SparPriceDto p = parse(body("\"calculatedPrice\":" + raw));

        assertThat(p.price()).isEqualTo(new BigDecimal(raw).setScale(2));
    }

    @Test
    void calculatedPriceWithBinaryFloatNoiseFailsInsteadOfRoundingToTwoDecimals() {
        assertTypedFailure(body("\"calculatedPrice\":0.30000000000000004"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Infinity", "-Infinity", "+1.59", "01.59", ".59", "1.", "0x10", "1,59"})
    void nonJsonNumberLiteralsInCalculatedPriceFail(String raw) {
        assertTypedFailure(body("\"calculatedPrice\":" + raw));
    }

    @Test
    void duplicateCalculatedPriceKeyTakesTheLastValue() {
        SparPriceDto p = parse("{\"articleId\":\"1407969\",\"calculatedPrice\":9.99,\"calculatedPrice\":1.59}");

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
    }

    // exponent bombs: must fail or degrade fast, never hang or run out of memory

    @ParameterizedTest
    @ValueSource(strings = {"1E999999999", "1E-999999999", "9E2147483647", "1E-2147483648"})
    void extremeExponentInCalculatedPriceFailsFast(String raw) {
        assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> assertTypedFailure(body("\"calculatedPrice\":" + raw)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1E999999999", "1E-999999999"})
    void extremeExponentInStattOrOmnibusPriceIsDroppedFast(String raw) {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertDropped(body("\"calculatedPrice\":1.59,\"stattPrice\":" + raw), "stattPrice", SparPriceDto::regularPrice);
            assertDropped(body("\"calculatedPrice\":1.59,\"omnibusPrice\":" + raw), "omnibusPrice",
                    SparPriceDto::omnibusPrice);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"1E999999999", "1E-999999999"})
    void extremeExponentInComparisonPriceNeverCostsThePriceAndNeverHangs(String raw) {
        SparPriceDto p = assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> parse(body(cmp(raw, raw))));

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        if (p.sourceUnitPrice() != null) {
            assertThat(p.sourceUnitPrice().scale()).isEqualTo(4);
        }
    }

    @Test
    void numberLiteralFarBeyondAnyPriceInCalculatedPriceFailsTyped() {
        assertTypedFailure(body("\"calculatedPrice\":" + "9".repeat(5000)));
    }

    @Test
    void numberLiteralFarBeyondAnyPriceInComparisonPriceFailsTheWholeParse() {
        assertTypedFailure(body(cmp("9".repeat(5000), "1")));
    }

    @Test
    void extremelyDeepNestingFailsTypedInsteadOfOverflowingTheStack() {
        String deep = "[".repeat(100_000);
        assertTypedFailure(body("\"calculatedPrice\":1.59,\"junk\":" + deep));
    }

    @Test
    void extremelyDeepNestingInsideAnUnknownObjectFailsTyped() {
        String deep = "{\"a\":".repeat(100_000);
        assertTypedFailure(body("\"calculatedPrice\":1.59,\"junk\":" + deep));
    }

    // JSON strictness

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"articleId\":\"1407969\",\"calculatedPrice\":1.59,}",
            "{'articleId':'1407969','calculatedPrice':1.59}",
            "{articleId:\"1407969\",calculatedPrice:1.59}",
            "{\"articleId\":\"1407969\",/* c */\"calculatedPrice\":1.59}",
            "{\"articleId\":\"1407969\",\"calculatedPrice\":1.59} {\"x\":1}",
            "{\"articleId\":\"1407969\" \"calculatedPrice\":1.59}"
    })
    void nonStrictJsonDialectsAreRejectedAsTypedFailures(String json) {
        assertTypedFailure(json);
    }

    @Test
    void prettyPrintedBodyWithSurroundingWhitespaceParses() {
        SparPriceDto p = parse("\n\t  {\n  \"articleId\" : \"1407969\" ,\n  \"calculatedPrice\" : 1.59\n}\n\n");

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
    }

    // articleId

    @ParameterizedTest
    @ValueSource(strings = {"{}", "[]", "[\"1407969\"]", "{\"id\":\"1407969\"}", "1407969.0", "1.407969E6"})
    void payloadArticleIdOfTheWrongJsonShapeFailsTyped(String rawId) {
        assertTypedFailure("{\"articleId\":" + rawId + ",\"calculatedPrice\":1.59}");
    }

    @Test
    void articleIdComparisonIsCaseSensitive() {
        assertTypedFailure("ab12cd", "{\"articleId\":\"AB12CD\",\"calculatedPrice\":1.59}");
    }

    @Test
    void requestedIdWithTrailingWhitespaceDoesNotMatchTheTrimmedPayloadId() {
        assertTypedFailure("1407969 ", "{\"articleId\":\"1407969\",\"calculatedPrice\":1.59}");
    }

    @Test
    void mismatchingArticleIdFailsEvenWhenTheRestOfThePayloadIsPerfect() {
        assertTypedFailure("2020001016297", """
                {"articleId":"2020005350939","calculatedPrice":0.42,"forDate":"2026-11-14",
                 "comparisonPrice":{"price":0.28,"quantity":1,"unit":"l"}}""");
    }

    @Test
    void nullRequestedArticleIdNeverYieldsARecordEvenWhenThePayloadHasNoId() {
        assertThatThrownBy(() -> parser.parse(null, "{\"calculatedPrice\":1.59}"))
                .isInstanceOfAny(SparPriceParseException.class, NullPointerException.class,
                        IllegalArgumentException.class);
    }

    @Test
    void nullRequestedArticleIdNeverYieldsARecordEvenWhenThePayloadIdIsNull() {
        assertThatThrownBy(() -> parser.parse(null, "{\"articleId\":null,\"calculatedPrice\":1.59}"))
                .isInstanceOfAny(SparPriceParseException.class, NullPointerException.class,
                        IllegalArgumentException.class);
    }

    @Test
    void realButterFixtureRequestedUnderTheBananaIdFails() {
        assertTypedFailure("6942526", fixture("price-butter-2020001016297.json"));
    }

    // forDate

    @ParameterizedTest
    @ValueSource(strings = {"2025-02-29", "2026-04-31", "2026-00-10", "2026-11-00", "2026-1-5", "", " "})
    void impossibleOrSloppyForDateIsDropped(String forDate) {
        assertDropped(body("\"calculatedPrice\":1.59,\"forDate\":\"" + forDate + "\""), "forDate",
                SparPriceDto::sourcePriceDate);
    }

    @Test
    void leapDayForDateIsAccepted() {
        SparPriceDto p = parse(body("\"calculatedPrice\":1.59,\"forDate\":\"2028-02-29\""));

        assertThat(p.sourcePriceDate()).isEqualTo(LocalDate.of(2028, 2, 29));
    }

    @Test
    void nullForDateYieldsNullSourcePriceDate() {
        assertThat(parse(body("\"calculatedPrice\":1.59,\"forDate\":null")).sourcePriceDate()).isNull();
    }

    @Test
    void numericForDateIsDroppedNeverAnInventedDate() {
        assertDropped(body("\"calculatedPrice\":1.59,\"forDate\":20261114"), "forDate", SparPriceDto::sourcePriceDate);
    }

    // promo flags

    @Test
    void nullPreisGesenktLeavesTheThreeReducedFieldsNull() {
        SparPriceDto p = parse(promo("\"inAngebot\":true,\"preisGesenkt\":null"));

        assertThat(p.onPromotion()).isTrue();
        assertThat(p.priceReduced()).isNull();
        assertThat(p.priceReducedSince()).isNull();
        assertThat(p.priceReductionReason()).isNull();
    }

    @Test
    void emptyPreisGesenktObjectLeavesThePriceReducedFlagNullNotFalse() {
        SparPriceDto p = parse(promo("\"preisGesenkt\":{}"));

        assertThat(p.priceReduced()).isNull();
        assertThat(p.priceReductionReason()).isNull();
    }

    @Test
    void reasonStaysNullWhenReducedFlagIsAbsentEvenIfThePayloadSaysKA() {
        SparPriceDto p = parse(promo("\"preisGesenkt\":{\"preisGesenktType\":\"KA\"}"));

        assertThat(p.priceReduced()).isNull();
        assertThat(p.priceReductionReason()).isNull();
    }

    @Test
    void reasonStaysNullWhenReducedFlagIsExplicitNullEvenIfThePayloadSaysKA() {
        SparPriceDto p = parse(promo("\"preisGesenkt\":{\"isPreisGesenkt\":null,\"preisGesenktType\":\"KA\"}"));

        assertThat(p.priceReduced()).isNull();
        assertThat(p.priceReductionReason()).isNull();
    }

    @Test
    void priceReducedSinceIsStoredRawEvenWhenNotReduced() {
        SparPriceDto p = parse(promo(
                "\"preisGesenkt\":{\"isPreisGesenkt\":false,\"preisGesenktAb\":\"2026-07-01\",\"preisGesenktType\":\"KA\"}"));

        assertThat(p.priceReduced()).isFalse();
        assertThat(p.priceReducedSince()).isEqualTo(LocalDate.of(2026, 7, 1));
        assertThat(p.priceReductionReason()).isNull();
    }

    @Test
    void reductionReasonIsKeptVerbatimIncludingUnknownCodes() {
        SparPriceDto p = parse(promo(
                "\"preisGesenkt\":{\"isPreisGesenkt\":true,\"preisGesenktType\":\"neu-Code 7\"}"));

        assertThat(p.priceReductionReason()).isEqualTo("neu-Code 7");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"yes\"", "\"\"", "5", "[]", "{}", "[true]"})
    void aGarbageFlagValueIsDroppedNeverFalse(String raw) {
        SparPriceDto p = assertDropped(promo("\"immerBillig\":true,\"inAngebot\":" + raw), "inAngebot",
                SparPriceDto::onPromotion);
        assertThat(p.everydayLowPrice()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"x\"", "5", "true", "[]", "[{\"inAngebot\":true}]"})
    void aktionsKennzeichenOfTheWrongShapeDropsEveryFlag(String raw) {
        SparPriceDto p = assertDropped(body("\"calculatedPrice\":1.59,\"aktionsKennzeichen\":" + raw),
                "aktionsKennzeichen", SparPriceDto::onPromotion);
        assertThat(p.hasPromotionPrice()).isNull();
        assertThat(p.everydayLowPrice()).isNull();
        assertThat(p.multibuyDiscount()).isNull();
        assertThat(p.percentageDiscount()).isNull();
        assertThat(p.appVoucher()).isNull();
        assertThat(p.priceReduced()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"x\"", "5", "true", "[]"})
    void preisGesenktOfTheWrongShapeDropsOnlyTheReductionFields(String raw) {
        SparPriceDto p = assertDropped(promo("\"inAngebot\":true,\"preisGesenkt\":" + raw), "preisGesenkt",
                SparPriceDto::priceReduced);
        assertThat(p.priceReducedSince()).isNull();
        assertThat(p.priceReductionReason()).isNull();
        assertThat(p.onPromotion()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"garbage\"", "\"2026-13-01\"", "\"01.07.2026\"", "20260701"})
    void aMalformedPriceReducedSinceIsDroppedAndTheFlagKept(String raw) {
        SparPriceDto p = assertDropped(promo(
                "\"preisGesenkt\":{\"isPreisGesenkt\":true,\"preisGesenktAb\":" + raw + "}"), "preisGesenktAb",
                SparPriceDto::priceReducedSince);
        assertThat(p.priceReduced()).isTrue();
    }

    // real fixtures: every promo field, not just the ones the issue names

    @Test
    void realBananaPromoFixtureMapsAllNineFlagsWithNullReasonDespiteKaInPayload() {
        SparPriceDto p = parser.parse("6942526", fixture("price-bananas-promo-6942526.json"));

        assertThat(p.onPromotion()).isTrue();
        assertThat(p.hasPromotionPrice()).isTrue();
        assertThat(p.everydayLowPrice()).isFalse();
        assertThat(p.multibuyDiscount()).isFalse();
        assertThat(p.percentageDiscount()).isFalse();
        assertThat(p.appVoucher()).isFalse();
        assertThat(p.priceReduced()).isFalse();
        assertThat(p.priceReducedSince()).isNull();
        assertThat(p.priceReductionReason()).isNull();
        assertThat(p.sourcePriceDate()).isEqualTo(LocalDate.of(2026, 11, 14));
        assertThat(p.price().scale()).isEqualTo(2);
        assertThat(p.regularPrice().scale()).isEqualTo(2);
        assertThat(p.omnibusPrice().scale()).isEqualTo(2);
    }

    @Test
    void realWaterFixtureMapsDateFlagsAndOmnibus() {
        SparPriceDto p = parser.parse("2020005350939", fixture("price-water-2020005350939.json"));

        assertThat(p.articleId()).isEqualTo("2020005350939");
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("0.42"));
        assertThat(p.omnibusPrice()).isNull();
        assertThat(p.sourceUnitQuantity()).isEqualTo(new BigDecimal("1.000"));
        assertThat(p.sourcePriceDate()).isEqualTo(LocalDate.of(2026, 11, 14));
        assertThat(p.everydayLowPrice()).isTrue();
        assertThat(p.onPromotion()).isFalse();
        assertThat(p.priceReduced()).isFalse();
        assertThat(p.priceReductionReason()).isNull();
    }

    // state and concurrency

    @Test
    void aFailedParseLeavesNoStateThatPoisonsTheNextParse() {
        assertTypedFailure("{\"articleId\":\"1407969\",\"calculatedPrice\":-1}");

        assertThat(parse(VALID).price()).isEqualTo(new BigDecimal("1.59"));
    }

    @Test
    void oneParserInstanceGivesIdenticalResultsUnderConcurrentUse() throws Exception {
        SparPriceDto expected = parse(VALID);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<SparPriceDto>> futures = new ArrayList<>();
            for (int i = 0; i < 400; i++) {
                Callable<SparPriceDto> task = () -> parse(VALID);
                futures.add(pool.submit(task));
            }
            for (Future<SparPriceDto> f : futures) {
                assertThat(f.get()).isEqualTo(expected);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void realNoPriceBodyIsRecognised() throws IOException {
        assertThat(parser.isNoPrice(Files.readString(Path.of("src/test/resources/fixtures/spar/price-no-price-404.json")))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"data\":{\"errorCode\":\"10005\"}}",
            "{\"data\":{\"errorCode\":10004}}",
            "{\"errorCode\":\"10004\"}",
            "{\"data\":\"10004\"}",
            "{\"error\":\"nope\"}",
            "[]",
            "<html>Attention Required! | Cloudflare</html>",
            "",
            "   "
    })
    void anythingButDataErrorCodeTextTenThousandFourIsNotNoPrice(String body) {
        assertThat(parser.isNoPrice(body)).isFalse();
    }

    @Test
    void nullBodyIsNotNoPrice() {
        assertThat(parser.isNoPrice(null)).isFalse();
    }
}
