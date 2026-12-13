package com.antdevrealm.pricer_backend.ingestion.spar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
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

    private SparPrice parse(String body) {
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

    @Test
    void negativeStattPriceFails() {
        assertTypedFailure(body("\"calculatedPrice\":1.19,\"stattPrice\":-1.59"));
    }

    @Test
    void negativeOmnibusPriceFails() {
        assertTypedFailure(body("\"calculatedPrice\":1.19,\"omnibusPrice\":-1.49"));
    }

    @Test
    void nanCalculatedPriceFails() {
        assertTypedFailure(body("\"calculatedPrice\":NaN"));
    }

    @Test
    void priceWrittenWithTrailingZeroDecimalsIsAcceptedAtScaleTwo() {
        SparPrice p = parse(body("\"calculatedPrice\":1.500"));
        assertThat(p.price()).isEqualTo(new BigDecimal("1.50"));
        assertThat(p.price().scale()).isEqualTo(2);
    }

    @Test
    void reducedWithoutTypeKeepsReasonNull() {
        SparPrice p = parse(promo("\"preisGesenkt\":{\"isPreisGesenkt\":true}"));
        assertThat(p.priceReduced()).isTrue();
        assertThat(p.priceReductionReason()).isNull();
    }

    @Test
    void controlBodyParses() {
        assertThat(parse(VALID)).isNotNull();
    }

    // ---------------------------------------------------------------- mapping: fixtures-shaped

    @Test
    void butterMapsPriceAndSourceUnitPriceWithPinnedScales() {
        SparPrice p = parse("""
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
    void bananasPromoWithoutComparisonPriceStillProducesRecord() {
        SparPrice p = parser.parse("2020001016297", """
                {"articleId":"2020001016297","calculatedPrice":1.19,"stattPrice":1.59,"omnibusPrice":1.49,
                 "forDate":"2026-11-14",
                 "aktionsKennzeichen":{"inAngebot":true,"hasAktionsPrice":true}}""");

        assertThat(p).isNotNull();
        assertThat(p.articleId()).isEqualTo("2020001016297");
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
    void waterKeepsShelfPriceWithoutDeposit() {
        SparPrice p = parser.parse("1234567", """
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
        SparPrice p = parse(body("\"calculatedPrice\":1.59"));
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("1.59"));
    }

    @Test
    void regularPriceFallsBackToCalculatedPriceWhenStattPriceIsNull() {
        SparPrice p = parse(body("\"calculatedPrice\":1.59,\"stattPrice\":null"));
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("1.59"));
    }

    @Test
    void regularPriceUsesStattPriceWhenPresent() {
        SparPrice p = parse(body("\"calculatedPrice\":1.19,\"stattPrice\":1.59"));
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
        SparPrice p = parse(body("\"calculatedPrice\":" + raw + ",\"stattPrice\":" + raw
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
        SparPrice p = parse(body("\"calculatedPrice\":2"));
        assertThat(p.regularPrice()).isEqualTo(new BigDecimal("2.00"));
        assertThat(p.regularPrice().scale()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.599", "1.005", "1.591", "0.001", "1.5999999"})
    void calculatedPriceWithMoreThanTwoDecimalsFailsInsteadOfRounding(String raw) {
        assertTypedFailure(body("\"calculatedPrice\":" + raw));
    }

    @Test
    void stattPriceWithMoreThanTwoDecimalsFails() {
        assertTypedFailure(body("\"calculatedPrice\":1.19,\"stattPrice\":1.599"));
    }

    @Test
    void omnibusPriceWithMoreThanTwoDecimalsFails() {
        assertTypedFailure(body("\"calculatedPrice\":1.19,\"omnibusPrice\":1.495"));
    }

    @Test
    void sourceUnitPriceIsRoundedHalfUpToScaleFour() {
        SparPrice p = parse(body("\"calculatedPrice\":1.59,"
                + "\"comparisonPrice\":{\"price\":6.36565,\"quantity\":1,\"unit\":\"KG\"}"));
        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("6.3657"));
        assertThat(p.sourceUnitPrice().scale()).isEqualTo(4);
    }

    @Test
    void sourceUnitPriceRoundsDownBelowTheHalf() {
        SparPrice p = parse(body("\"calculatedPrice\":1.59,"
                + "\"comparisonPrice\":{\"price\":6.36554,\"quantity\":1,\"unit\":\"KG\"}"));
        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("6.3655"));
    }

    @Test
    void sourceUnitQuantityIsRoundedHalfUpToScaleThree() {
        SparPrice p = parse(body("\"calculatedPrice\":1.59,"
                + "\"comparisonPrice\":{\"price\":6.36,\"quantity\":0.2505,\"unit\":\"KG\"}"));
        assertThat(p.sourceUnitQuantity()).isEqualTo(new BigDecimal("0.251"));
        assertThat(p.sourceUnitQuantity().scale()).isEqualTo(3);
    }

    @Test
    void sourceUnitFieldsWithFewDecimalsAreStillPaddedToTheColumnScales() {
        SparPrice p = parse(body("\"calculatedPrice\":1.59,"
                + "\"comparisonPrice\":{\"price\":6,\"quantity\":0.25,\"unit\":\"KG\"}"));
        assertThat(p.sourceUnitPrice().scale()).isEqualTo(4);
        assertThat(p.sourceUnitPrice()).isEqualTo(new BigDecimal("6.0000"));
        assertThat(p.sourceUnitQuantity().scale()).isEqualTo(3);
        assertThat(p.sourceUnitQuantity()).isEqualTo(new BigDecimal("0.250"));
    }

    @Test
    void sourceUnitIsPassedThroughUnchanged() {
        SparPrice p = parse(body("\"calculatedPrice\":1.59,"
                + "\"comparisonPrice\":{\"price\":6.36,\"quantity\":1,\"unit\":\"Kg \"}"));
        assertThat(p.sourceUnit()).isEqualTo("Kg ");
    }

    // ---------------------------------------------------------------- comparisonPrice absence

    @Test
    void absentComparisonPriceYieldsThreeNullsAndARecord() {
        SparPrice p = parse(body("\"calculatedPrice\":1.59"));
        assertThat(p).isNotNull();
        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.sourceUnitPrice()).isNull();
        assertThat(p.sourceUnitQuantity()).isNull();
        assertThat(p.sourceUnit()).isNull();
    }

    @Test
    void explicitNullComparisonPriceIsTreatedLikeAbsent() {
        SparPrice p = parse(body("\"calculatedPrice\":1.59,\"comparisonPrice\":null"));
        assertThat(p).isNotNull();
        assertThat(p.sourceUnitPrice()).isNull();
        assertThat(p.sourceUnitQuantity()).isNull();
        assertThat(p.sourceUnit()).isNull();
    }

    // ---------------------------------------------------------------- forDate

    @Test
    void forDateMapsToSourcePriceDate() {
        SparPrice p = parse(body("\"calculatedPrice\":1.59,\"forDate\":\"2026-02-28\""));
        assertThat(p.sourcePriceDate()).isEqualTo(LocalDate.of(2026, 2, 28));
    }

    @Test
    void absentForDateYieldsNullSourcePriceDate() {
        SparPrice p = parse(body("\"calculatedPrice\":1.59"));
        assertThat(p.sourcePriceDate()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-13-45", "14.11.2026", "not-a-date", "2026-02-30"})
    void malformedForDateFailsWithTypedException(String forDate) {
        assertTypedFailure(body("\"calculatedPrice\":1.59,\"forDate\":\"" + forDate + "\""));
    }

    // ---------------------------------------------------------------- promo flags

    @Test
    void eachPromoFlagMapsToItsOwnField() {
        SparPrice p = parse(promo("""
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
        SparPrice p = parse(promo("""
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
        SparPrice p = parse(promo("""
                "preisGesenkt":{"isPreisGesenkt":false,"preisGesenktType":"KA"}"""));

        assertThat(p.priceReduced()).isFalse();
        assertThat(p.priceReductionReason()).isNull();
    }

    @Test
    void priceReductionReasonIsKeptRawWhenReduced() {
        SparPrice p = parse(promo("""
                "preisGesenkt":{"isPreisGesenkt":true,"preisGesenktAb":"2026-07-01","preisGesenktType":"MWST"}"""));

        assertThat(p.priceReductionReason()).isEqualTo("MWST");
    }

    @Test
    void absentAktionsKennzeichenLeavesEveryFlagNullNeverFalse() {
        SparPrice p = parse(body("\"calculatedPrice\":1.59"));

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
        SparPrice p = parse(promo(""));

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
        SparPrice p = parse(promo("\"inAngebot\":true"));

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
        SparPrice p = parse(promo("\"inAngebot\":null,\"immerBillig\":null"));

        assertThat(p.onPromotion()).isNull();
        assertThat(p.everydayLowPrice()).isNull();
    }

    // ---------------------------------------------------------------- unknown properties

    @Test
    void unknownPropertiesAtEveryLevelAreIgnored() {
        SparPrice p = parse("""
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
        SparPrice p = parse("{\"articleId\":1407969,\"calculatedPrice\":1.59}");
        assertThat(p.articleId()).isEqualTo(ID);
    }

    @Test
    void thirteenDigitArticleIdRoundTripsAsTheOpaqueString() {
        SparPrice p = parser.parse("2020001016297", "{\"articleId\":\"2020001016297\",\"calculatedPrice\":1.59}");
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
        SparPrice p = parser.parse("2020001016297", fixture("price-butter-2020001016297.json"));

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
        SparPrice p = parser.parse("6942526", fixture("price-bananas-promo-6942526.json"));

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
        SparPrice p = parser.parse("2020005350939", fixture("price-water-2020005350939.json"));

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
    @ValueSource(strings = {"123456789.12", "100000000", "1E400"})
    void moneyBeyondNumericTenTwoFails(String raw) {
        assertTypedFailure(body("\"calculatedPrice\":" + raw));
        assertTypedFailure(body("\"calculatedPrice\":1.59,\"stattPrice\":" + raw));
        assertTypedFailure(body("\"calculatedPrice\":1.59,\"omnibusPrice\":" + raw));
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
        SparPrice p = parse(body("\"calculatedPrice\":1.59,\"comparisonPrice\":" + comparison));

        assertThat(p.price()).isEqualTo(new BigDecimal("1.59"));
        assertThat(p.sourceUnitPrice()).isNull();
        assertThat(p.sourceUnitQuantity()).isNull();
        assertThat(p.sourceUnit()).isNull();
    }

    @Test
    void largestNumericTenTwoValueIsAccepted() {
        assertThat(parse(body("\"calculatedPrice\":99999999.99")).price())
                .isEqualTo(new BigDecimal("99999999.99"));
    }
}
