package com.antdevrealm.pricer_backend.badge;

import com.antdevrealm.pricer_backend.badge.enums.BadgeType;
import com.antdevrealm.pricer_backend.badge.value.BadgeThresholds;
import com.antdevrealm.pricer_backend.badge.value.PricePoint;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BadgeEvaluatorTest {

    private static final ZoneId VIENNA = ZoneId.of("Europe/Vienna");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 21);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-21T09:00:00Z"), VIENNA);
    private static final BadgeThresholds DEFAULTS = new BadgeThresholds(90, 14, new BigDecimal("10"), 3);

    private static BadgeResult evaluate(List<PricePoint> points) {
        return BadgeEvaluator.evaluate(points, DEFAULTS, CLOCK);
    }

    private static LocalDate daysAgo(int days) {
        return TODAY.minusDays(days);
    }

    private static PricePoint priced(int daysAgo, String price) {
        return new PricePoint(daysAgo(daysAgo), new BigDecimal(price), null, null, null);
    }

    private static PricePoint flagged(int daysAgo, String price, Boolean onPromotion) {
        return new PricePoint(daysAgo(daysAgo), new BigDecimal(price), null, onPromotion, null);
    }

    private static PricePoint promo(int daysAgo, String price, String regular) {
        return new PricePoint(daysAgo(daysAgo), new BigDecimal(price), new BigDecimal(regular), true, null);
    }

    private static PricePoint unavailable(int daysAgo) {
        return new PricePoint(daysAgo(daysAgo), null, null, null, null);
    }

    /** Consecutive days ending today, oldest first; a null price is an unavailable day. */
    private static List<PricePoint> series(String... prices) {
        List<PricePoint> points = new ArrayList<>();
        for (int i = 0; i < prices.length; i++) {
            int daysAgo = prices.length - 1 - i;
            points.add(prices[i] == null ? unavailable(daysAgo) : priced(daysAgo, prices[i]));
        }
        return points;
    }

    private static List<PricePoint> repeated(int days, int newestDaysAgo, String price) {
        List<PricePoint> points = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            points.add(priced(newestDaysAgo + i, price));
        }
        return points;
    }

    private static List<PricePoint> concat(List<PricePoint> first, PricePoint... more) {
        List<PricePoint> all = new ArrayList<>(first);
        all.addAll(List.of(more));
        return all;
    }

    // ---- maximum age ----------------------------------------------------------------------------------

    @Test
    void aPriceSeenThreeDaysAgoIsStillJudged() {
        BadgeResult badgeResult = evaluate(repeated(20, 3, "2.00"));

        assertThat(badgeResult.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(badgeResult.pricedOn()).isEqualTo(daysAgo(3));
    }

    @Test
    void aPriceSeenFourDaysAgoIsNoCurrentPrice() {
        assertThat(evaluate(repeated(20, 4, "2.00"))).isEqualTo(BadgeResult.noCurrentPrice());
    }

    @Test
    void aPromotionIsJudgedOnlyOnTheDayItWasSeen() {
        List<PricePoint> today = concat(repeated(20, 1, "2.00"), flagged(0, "1.00", true));
        List<PricePoint> yesterday = concat(repeated(20, 2, "2.00"), flagged(1, "1.00", true));

        assertThat(evaluate(today).badgeType()).isEqualTo(BadgeType.LOWEST_SEEN);
        assertThat(evaluate(yesterday)).isEqualTo(BadgeResult.noCurrentPrice());
    }

    @Test
    void aPromotionFromYesterdayIsNotEvenLearnedFromAsTheCurrentPrice() {
        assertThat(evaluate(List.of(flagged(1, "1.00", true)))).isEqualTo(BadgeResult.noCurrentPrice());
        assertThat(evaluate(List.of(flagged(0, "1.00", true))).badgeType()).isEqualTo(BadgeType.STILL_LEARNING);
    }

    @Test
    void aPriceWithoutAKnownPromotionIsJudgedForThreeDays() {
        for (Boolean onPromotion : new Boolean[]{false, null}) {
            assertThat(evaluate(concat(repeated(20, 4, "2.00"), flagged(3, "1.00", onPromotion))).badgeType())
                    .as("on promotion: %s", onPromotion).isEqualTo(BadgeType.LOWEST_SEEN);
        }
    }

    @Test
    void theMaximumAgeLimitsOnlyTheCurrentPriceNotTheHistory() {
        BadgeResult badgeResult = evaluate(concat(repeated(20, 30, "2.00"), priced(0, "1.00")));

        assertThat(badgeResult.badgeType()).isEqualTo(BadgeType.LOWEST_SEEN);
        assertThat(badgeResult.usualPrice()).isEqualByComparingTo("2.00");
    }

    // ---- history window -------------------------------------------------------------------------------

    @Test
    void emptyHistoryHasNoCurrentPriceAndNothingElse() {
        BadgeResult result = evaluate(List.of());

        assertThat(result.badgeType()).isEqualTo(BadgeType.NO_CURRENT_PRICE);
        assertThat(result.currentPrice()).isNull();
        assertThat(result.usualPrice()).isNull();
        assertThat(result.percentBelowUsual()).isNull();
        assertThat(result.advertisedDiscountPercent()).isNull();
        assertThat(result.promotionDaysPercent()).isNull();
    }

    @Test
    void noCurrentPriceCarriesNothingButItsType() {
        List<PricePoint> points = new ArrayList<>(repeated(30, 1, "1.00"));
        points.add(new PricePoint(daysAgo(0), null, null, null, daysAgo(5)));

        assertThat(evaluate(points))
                .isEqualTo(new BadgeResult(BadgeType.NO_CURRENT_PRICE, null, null, null, null, 0, null, null, null));
    }

    @Test
    void unavailableNewestPromotionEntryStillMeansNoCurrentPrice() {
        List<PricePoint> points = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            points.add(promo(i, "0.50", "1.00"));
        }
        points.add(new PricePoint(daysAgo(0), null, new BigDecimal("1.00"), true, null));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.NO_CURRENT_PRICE);
        assertThat(result.advertisedDiscountPercent()).isNull();
        assertThat(result.promotionDaysPercent()).isNull();
        assertThat(result.currentPrice()).isNull();
    }

    @Test
    void currentPriceIsTheNewestEntryEvenWhenOlderThanToday() {
        List<PricePoint> points = repeated(14, 3, "1.00");

        BadgeResult result = evaluate(points);

        assertThat(result.pricedOn()).isEqualTo(daysAgo(3));
        assertThat(result.currentPrice()).isEqualByComparingTo("1.00");
        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
    }

    @Test
    void futureEntriesAreIgnored() {
        List<PricePoint> points = concat(repeated(14, 0, "1.00"), priced(-1, "0.10"), priced(-5, "9.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.pricedOn()).isEqualTo(TODAY);
        assertThat(result.currentPrice()).isEqualByComparingTo("1.00");
        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(result.regularDaysObserved()).isEqualTo(14);
    }

    @Test
    void historyWithOnlyFutureEntriesHasNoCurrentPrice() {
        BadgeResult result = evaluate(List.of(priced(-1, "1.00"), priced(-2, "1.00")));

        assertThat(result.badgeType()).isEqualTo(BadgeType.NO_CURRENT_PRICE);
        assertThat(result.currentPrice()).isNull();
    }

    @Test
    void entryNinetyDaysAgoIsOutsideTheWindow() {
        List<PricePoint> points = concat(repeated(13, 0, "1.00"), priced(90, "0.10"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.STILL_LEARNING);
        assertThat(result.regularDaysObserved()).isEqualTo(13);
    }

    @Test
    void entryEightyNineDaysAgoIsInsideTheWindow() {
        List<PricePoint> points = concat(repeated(13, 0, "1.00"), priced(89, "1.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(result.regularDaysObserved()).isEqualTo(14);
    }

    @Test
    void onlyAnEntryOutsideTheWindowMeansNoCurrentPrice() {
        BadgeResult result = evaluate(List.of(priced(90, "1.00"), priced(200, "1.00")));

        assertThat(result.badgeType()).isEqualTo(BadgeType.NO_CURRENT_PRICE);
    }

    @Test
    void windowStartsAtTheClocksViennaDateNotTheUtcDate() {
        Instant justAfterViennaMidnight = Instant.parse("2026-12-20T23:30:00Z");
        List<PricePoint> points = repeated(14, 0, "1.00");

        BadgeResult vienna = BadgeEvaluator.evaluate(points, DEFAULTS, Clock.fixed(justAfterViennaMidnight, VIENNA));
        BadgeResult utc = BadgeEvaluator.evaluate(points, DEFAULTS, Clock.fixed(justAfterViennaMidnight, ZoneId.of("UTC")));

        assertThat(vienna.pricedOn()).isEqualTo(TODAY);
        assertThat(vienna.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(utc.pricedOn()).isEqualTo(TODAY.minusDays(1));
        assertThat(utc.regularDaysObserved()).isEqualTo(13);
        assertThat(utc.badgeType()).isEqualTo(BadgeType.STILL_LEARNING);
    }

    @Test
    void twoEntriesForOneDateAreRefused() {
        List<PricePoint> points = concat(repeated(20, 0, "1.00"), priced(5, "2.00"));

        assertThatThrownBy(() -> evaluate(points)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anUnavailableAndAPricedEntryForOneDateAreRefused() {
        List<PricePoint> points = concat(repeated(20, 0, "1.00"), unavailable(5));

        assertThatThrownBy(() -> evaluate(points)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void twoEntriesForOneDateAreRefusedOutsideTheWindowInTheFutureAndWhenIdentical() {
        for (int daysAgo : new int[]{200, -1, 5}) {
            List<PricePoint> points = concat(repeated(5, 0, "1.00"), priced(daysAgo, "1.00"), priced(daysAgo, "1.00"));

            assertThatThrownBy(() -> evaluate(points)).as("%d days ago", daysAgo)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(TODAY.minusDays(daysAgo).toString());
        }
    }

    @Test
    void inputOrderDoesNotMatterAndTheInputIsNotReordered() {
        List<PricePoint> ordered = new ArrayList<>(series("3", "1", "2", "5", "4", "9", "8", "7", "6", "10", "15", "14", "13", "12", "11"));
        List<PricePoint> shuffled = new ArrayList<>(ordered);
        Collections.shuffle(shuffled, new Random(7));
        List<PricePoint> shuffledBefore = List.copyOf(shuffled);

        BadgeResult fromOrdered = evaluate(ordered);
        BadgeResult fromShuffled = evaluate(shuffled);

        assertThat(shuffled).containsExactlyElementsOf(shuffledBefore);
        assertThat(fromShuffled).usingRecursiveComparison().isEqualTo(fromOrdered);
    }

    // ---- unavailable days -----------------------------------------------------------------------------

    @Test
    void unavailableDaysAreNotObservedDays() {
        List<PricePoint> points = new ArrayList<>();
        for (int daysAgo = 0; daysAgo <= 24; daysAgo++) {
            points.add(daysAgo % 2 == 0 ? priced(daysAgo, "1.00") : unavailable(daysAgo));
        }

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.STILL_LEARNING);
        assertThat(result.regularDaysObserved()).isEqualTo(13);
    }

    @Test
    void fourteenPricedDaysAmongUnavailableOnesAreEnough() {
        List<PricePoint> points = new ArrayList<>();
        for (int daysAgo = 0; daysAgo <= 26; daysAgo++) {
            points.add(daysAgo % 2 == 0 ? priced(daysAgo, "1.00") : unavailable(daysAgo));
        }

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(result.regularDaysObserved()).isEqualTo(14);
        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
    }

    @Test
    void unavailableDaysDoNotDragTheMedianOrMinimumDown() {
        List<PricePoint> points = new ArrayList<>(repeated(14, 0, "2.00"));
        for (int daysAgo = 14; daysAgo < 30; daysAgo++) {
            points.add(unavailable(daysAgo));
        }

        BadgeResult result = evaluate(points);

        assertThat(result.usualPrice()).isEqualByComparingTo("2.00");
        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
    }

    // ---- usual price (median) -------------------------------------------------------------------------

    @Test
    void usualPriceIsTheMiddleValueForAnOddCount() {
        BadgeResult result = evaluate(series("3", "1", "2", "5", "4", "9", "8", "7", "6", "10", "15", "14", "13", "12", "11"));

        assertThat(result.usualPrice()).isEqualByComparingTo("8");
        assertThat(result.regularDaysObserved()).isEqualTo(15);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("-37.5");
        assertThat(result.badgeType()).isEqualTo(BadgeType.HIGHER_THAN_USUAL);
    }

    @Test
    void usualPriceIsTheAverageOfTheMiddleTwoForAnEvenCount() {
        BadgeResult result = evaluate(series("1", "2", "3", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "4"));

        assertThat(result.usualPrice()).isEqualByComparingTo("7.5");
        assertThat(result.regularDaysObserved()).isEqualTo(14);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("46.7");
        assertThat(result.badgeType()).isEqualTo(BadgeType.GOOD_PRICE);
    }

    @Test
    void averageOfMiddleTwoIsNotRoundedToCents() {
        List<PricePoint> points = new ArrayList<>();
        for (int daysAgo = 0; daysAgo < 7; daysAgo++) {
            points.add(priced(daysAgo, "1.01"));
        }
        for (int daysAgo = 7; daysAgo < 14; daysAgo++) {
            points.add(priced(daysAgo, "1.00"));
        }

        BadgeResult result = evaluate(points);

        assertThat(result.usualPrice()).isEqualByComparingTo("1.005");
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("-0.5");
        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
    }

    @Test
    void currentDayIsPartOfTheMedian() {
        List<PricePoint> points = new ArrayList<>(repeated(13, 1, "2.00"));
        points.add(priced(0, "1.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.regularDaysObserved()).isEqualTo(14);
        assertThat(result.usualPrice()).isEqualByComparingTo("2.00");
    }

    // ---- learning -------------------------------------------------------------------------------------

    @Test
    void thirteenPricedDaysAreStillLearning() {
        BadgeResult result = evaluate(repeated(13, 0, "1.00"));

        assertThat(result.badgeType()).isEqualTo(BadgeType.STILL_LEARNING);
        assertThat(result.regularDaysObserved()).isEqualTo(13);
        assertThat(result.currentPrice()).isEqualByComparingTo("1.00");
        assertThat(result.pricedOn()).isEqualTo(TODAY);
        assertThat(result.usualPrice()).isNull();
        assertThat(result.percentBelowUsual()).isNull();
    }

    @Test
    void aSingleDayIsStillLearningNotLowestSeen() {
        BadgeResult result = evaluate(List.of(priced(0, "1.00")));

        assertThat(result.badgeType()).isEqualTo(BadgeType.STILL_LEARNING);
        assertThat(result.regularDaysObserved()).isEqualTo(1);
    }

    @Test
    void stillLearningCountsDaysWithoutTheCurrentPromotionRun() {
        List<PricePoint> points = new ArrayList<>(repeated(10, 3, "1.00"));
        points.add(promo(2, "0.50", "1.00"));
        points.add(promo(1, "0.50", "1.00"));
        points.add(promo(0, "0.50", "1.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.STILL_LEARNING);
        assertThat(result.regularDaysObserved()).isEqualTo(10);
        assertThat(result.currentPrice()).isEqualByComparingTo("0.50");
        assertThat(result.usualPrice()).isNull();
        assertThat(result.percentBelowUsual()).isNull();
    }

    @Test
    void aProductOnPromotionForTheWholeWindowStaysLearningAndSaysWhy() {
        List<PricePoint> points = new ArrayList<>();
        for (int daysAgo = 0; daysAgo < 30; daysAgo++) {
            points.add(promo(daysAgo, "0.50", "1.00"));
        }

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.STILL_LEARNING);
        assertThat(result.regularDaysObserved()).isZero();
        assertThat(result.usualPrice()).isNull();
        assertThat(result.promotionDaysPercent()).isEqualByComparingTo("100.0");
        assertThat(result.advertisedDiscountPercent()).isEqualByComparingTo("50.0");
    }

    @Test
    void theNormalPriceAfterAnEarlyPromotionIsStillLearningNotHigherThanUsual() {
        List<PricePoint> points = new ArrayList<>(repeated(6, 8, "1.00"));
        for (int daysAgo = 7; daysAgo >= 1; daysAgo--) {
            points.add(promo(daysAgo, "0.50", "1.00"));
        }
        points.add(priced(0, "1.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.STILL_LEARNING);
        assertThat(result.regularDaysObserved()).isEqualTo(7);
        assertThat(result.usualPrice()).isNull();
    }

    @Test
    void customMinimumDaysIsHonoured() {
        BadgeThresholds three = new BadgeThresholds(90, 3, new BigDecimal("10"), 3);

        assertThat(BadgeEvaluator.evaluate(repeated(2, 0, "1.00"), three, CLOCK).badgeType())
                .isEqualTo(BadgeType.STILL_LEARNING);
        assertThat(BadgeEvaluator.evaluate(repeated(3, 0, "1.00"), three, CLOCK).badgeType())
                .isEqualTo(BadgeType.NORMAL);
    }

    @Test
    void customWindowAndBandAreHonoured() {
        BadgeThresholds thresholds = new BadgeThresholds(7, 3, new BigDecimal("20"), 3);
        List<PricePoint> points = new ArrayList<>();
        points.add(priced(7, "0.10"));
        points.add(priced(6, "1.00"));
        points.add(priced(5, "0.50"));
        points.add(priced(4, "1.00"));
        points.add(priced(3, "1.00"));
        points.add(priced(2, "1.00"));
        points.add(priced(1, "1.00"));
        points.add(priced(0, "0.85"));

        BadgeResult result = BadgeEvaluator.evaluate(points, thresholds, CLOCK);

        assertThat(result.regularDaysObserved()).isEqualTo(7);
        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("15.0");
        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
    }

    // ---- badge decision -------------------------------------------------------------------------------

    @Test
    void lowestSeenBeatsGoodPrice() {
        List<PricePoint> points = new ArrayList<>(repeated(13, 1, "2.00"));
        points.add(priced(0, "1.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.LOWEST_SEEN);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("50.0");
    }

    @Test
    void lowestSeenAlsoWhenTiedWithAnEarlierMinimum() {
        List<PricePoint> points = new ArrayList<>(repeated(12, 2, "2.00"));
        points.add(priced(1, "1.00"));
        points.add(priced(0, "1.00"));

        assertThat(evaluate(points).badgeType()).isEqualTo(BadgeType.LOWEST_SEEN);
    }

    @Test
    void lowestSeenAlsoAppliesWithinTheBand() {
        List<PricePoint> points = new ArrayList<>(repeated(13, 1, "1.00"));
        points.add(priced(0, "0.95"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.LOWEST_SEEN);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("5.0");
    }

    @Test
    void aPriceThatNeverChangedIsNormalNotLowestSeen() {
        BadgeResult result = evaluate(repeated(30, 0, "1.99"));

        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(result.usualPrice()).isEqualByComparingTo("1.99");
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("0");
    }

    @Test
    void goodPriceWhenMoreThanTenPercentBelowUsualButNotTheMinimum() {
        List<PricePoint> points = new ArrayList<>(repeated(12, 2, "1.00"));
        points.add(priced(1, "0.50"));
        points.add(priced(0, "0.80"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.GOOD_PRICE);
        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("20.0");
    }

    @Test
    void exactlyTenPercentBelowUsualIsNormal() {
        BadgeResult result = evaluate(usualThenLowYesterdayThenCurrent("0.90"));

        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("10.0");
    }

    @Test
    void justOverTenPercentBelowUsualIsGoodPrice() {
        BadgeResult result = evaluate(usualThenLowYesterdayThenCurrent("0.89"));

        assertThat(result.badgeType()).isEqualTo(BadgeType.GOOD_PRICE);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("11.0");
    }

    @Test
    void decisionUsesExactValuesNotTheRoundedPercentOverTheBand() {
        BadgeResult result = evaluate(usualThenLowYesterdayThenCurrent("0.8999"));

        assertThat(result.badgeType()).isEqualTo(BadgeType.GOOD_PRICE);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("10.0");
    }

    @Test
    void justUnderTenPercentBelowUsualIsNormal() {
        BadgeResult result = evaluate(usualThenLowYesterdayThenCurrent("0.9001"));

        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("10.0");
    }

    @Test
    void exactlyTenPercentAboveUsualIsNormal() {
        List<PricePoint> points = new ArrayList<>(repeated(13, 1, "1.00"));
        points.add(priced(0, "1.10"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("-10.0");
    }

    @Test
    void justOverTenPercentAboveUsualIsHigherThanUsual() {
        List<PricePoint> points = new ArrayList<>(repeated(13, 1, "1.00"));
        points.add(priced(0, "1.11"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.HIGHER_THAN_USUAL);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("-11.0");
    }

    @Test
    void decisionUsesExactValuesAboveTheBand() {
        List<PricePoint> points = new ArrayList<>(repeated(13, 1, "1.00"));
        points.add(priced(0, "1.1001"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.HIGHER_THAN_USUAL);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("-10.0");
    }

    @Test
    void percentBelowUsualRoundsHalfUpToOneDecimal() {
        BadgeResult result = evaluate(usual4ThenLowYesterdayThenCurrent("3.51"));

        assertThat(result.usualPrice()).isEqualByComparingTo("4.00");
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("12.3");
    }

    @Test
    void customBandPercentChangesTheDecision() {
        BadgeThresholds tight = new BadgeThresholds(90, 14, new BigDecimal("5"), 3);
        List<PricePoint> points = new ArrayList<>(repeated(12, 2, "1.00"));
        points.add(priced(1, "0.50"));
        points.add(priced(0, "0.93"));

        assertThat(BadgeEvaluator.evaluate(points, tight, CLOCK).badgeType()).isEqualTo(BadgeType.GOOD_PRICE);
        assertThat(evaluate(points).badgeType()).isEqualTo(BadgeType.NORMAL);
    }

    @Test
    void aNegativePercentageRoundsHalfAwayFromZero() {
        BadgeResult result = evaluate(usual4ThenLowYesterdayThenCurrent("4.49"));

        assertThat(result.percentBelowUsual()).isEqualByComparingTo("-12.3");
    }

    // ---- promotion handling in the usual price --------------------------------------------------------

    @Test
    void theCurrentPromotionRunIsLeftOutOfTheUsualPrice() {
        List<PricePoint> points = new ArrayList<>();
        for (int daysAgo = 28; daysAgo >= 15; daysAgo--) {
            points.add(flagged(daysAgo, "1.00", null));
        }
        for (int daysAgo = 14; daysAgo >= 0; daysAgo--) {
            points.add(promo(daysAgo, "0.50", "1.00"));
        }

        BadgeResult result = evaluate(points);

        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
        assertThat(result.regularDaysObserved()).isEqualTo(14);
        assertThat(result.badgeType()).isEqualTo(BadgeType.LOWEST_SEEN);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("50.0");
        assertThat(result.advertisedDiscountPercent()).isEqualByComparingTo("50.0");
        assertThat(result.promotionDaysPercent()).isEqualByComparingTo("51.7");
    }

    @Test
    void lowestSeenIncludesTheCurrentPromotionRunSoAnEarlierRunDayCanBeLower() {
        List<PricePoint> points = new ArrayList<>(repeated(14, 2, "1.00"));
        points.add(promo(1, "0.40", "1.00"));
        points.add(promo(0, "0.50", "1.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
        assertThat(result.regularDaysObserved()).isEqualTo(14);
        assertThat(result.badgeType()).isEqualTo(BadgeType.GOOD_PRICE);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("50.0");
    }

    @Test
    void aPricedDayMarkedFalseEndsThePromotionRunSoEarlierPromotionsStayIn() {
        BadgeResult result = evaluate(earlierPromotionsThenBreakerThenCurrentRun(Boolean.FALSE));

        assertThat(result.regularDaysObserved()).isEqualTo(14);
        assertThat(result.usualPrice()).isEqualByComparingTo("0.60");
        assertThat(result.badgeType()).isEqualTo(BadgeType.LOWEST_SEEN);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("16.7");
    }

    @Test
    void aPricedDayMarkedNullEndsThePromotionRunToo() {
        BadgeResult result = evaluate(earlierPromotionsThenBreakerThenCurrentRun(null));

        assertThat(result.regularDaysObserved()).isEqualTo(14);
        assertThat(result.usualPrice()).isEqualByComparingTo("0.60");
    }

    @Test
    void missingAndUnavailableDaysDoNotEndThePromotionRun() {
        List<PricePoint> points = new ArrayList<>(repeated(14, 6, "1.00"));
        points.add(promo(5, "0.50", "1.00"));
        points.add(promo(4, "0.50", "1.00"));
        points.add(unavailable(2));
        points.add(promo(1, "0.50", "1.00"));
        points.add(promo(0, "0.50", "1.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.regularDaysObserved()).isEqualTo(14);
        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
        assertThat(result.badgeType()).isEqualTo(BadgeType.LOWEST_SEEN);
    }

    @Test
    void earlierPromotionsStayInWhenTheCurrentPriceIsNotAPromotion() {
        for (Boolean currentFlag : new Boolean[]{Boolean.FALSE, null}) {
            List<PricePoint> points = new ArrayList<>(repeated(13, 16, "1.00"));
            for (int daysAgo = 15; daysAgo >= 1; daysAgo--) {
                points.add(promo(daysAgo, "0.50", "1.00"));
            }
            points.add(flagged(0, "0.95", currentFlag));

            BadgeResult result = evaluate(points);

            assertThat(result.regularDaysObserved()).as("flag %s", currentFlag).isEqualTo(14);
            assertThat(result.usualPrice()).as("flag %s", currentFlag).isEqualByComparingTo("0.50");
            assertThat(result.badgeType()).as("flag %s", currentFlag).isEqualTo(BadgeType.HIGHER_THAN_USUAL);
            assertThat(result.percentBelowUsual()).as("flag %s", currentFlag).isEqualByComparingTo("-90.0");
        }
    }

    // ---- promotion facts ------------------------------------------------------------------------------

    @Test
    void advertisedDiscountIsSetOnlyForAPromotionWithAHigherRegularPrice() {
        List<PricePoint> base = repeated(20, 1, "2.00");

        assertThat(evaluate(concat(base, promo(0, "1.50", "2.00"))).advertisedDiscountPercent())
                .isEqualByComparingTo("25.0");
        assertThat(evaluate(concat(base, promo(0, "2.00", "2.00"))).advertisedDiscountPercent()).isNull();
        assertThat(evaluate(concat(base, promo(0, "2.50", "2.00"))).advertisedDiscountPercent()).isNull();
        assertThat(evaluate(concat(base, new PricePoint(daysAgo(0), new BigDecimal("1.50"), null, true, null)))
                .advertisedDiscountPercent()).isNull();
        assertThat(evaluate(concat(base, new PricePoint(daysAgo(0), new BigDecimal("1.50"), new BigDecimal("2.00"), false, null)))
                .advertisedDiscountPercent()).isNull();
        assertThat(evaluate(concat(base, new PricePoint(daysAgo(0), new BigDecimal("1.50"), new BigDecimal("2.00"), null, null)))
                .advertisedDiscountPercent()).isNull();
    }

    @Test
    void advertisedDiscountIsRoundedHalfUpToOneDecimalAndSetWhileLearning() {
        List<PricePoint> points = concat(repeated(4, 1, "3.00"), promo(0, "2.00", "3.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.STILL_LEARNING);
        assertThat(result.advertisedDiscountPercent()).isEqualByComparingTo("33.3");
        assertThat(result.promotionDaysPercent()).isNull();
    }

    @Test
    void advertisedDiscountUsesTheCurrentEntryNotAnOlderOne() {
        List<PricePoint> points = new ArrayList<>(repeated(20, 2, "2.00"));
        points.add(promo(1, "1.00", "2.00"));
        points.add(priced(0, "2.00"));

        assertThat(evaluate(points).advertisedDiscountPercent()).isNull();
    }

    @Test
    void promotionDaysPercentIsNullBelowFourteenPricedDays() {
        List<PricePoint> points = new ArrayList<>(repeated(8, 5, "1.00"));
        for (int daysAgo = 4; daysAgo >= 0; daysAgo--) {
            points.add(promo(daysAgo, "0.50", "1.00"));
        }

        assertThat(evaluate(points).promotionDaysPercent()).isNull();
    }

    @Test
    void promotionDaysPercentIsSetAtFourteenPricedDaysAlsoWhileLearning() {
        List<PricePoint> points = new ArrayList<>(repeated(9, 5, "1.00"));
        for (int daysAgo = 4; daysAgo >= 0; daysAgo--) {
            points.add(promo(daysAgo, "0.50", "1.00"));
        }

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.STILL_LEARNING);
        assertThat(result.regularDaysObserved()).isEqualTo(9);
        assertThat(result.promotionDaysPercent()).isEqualByComparingTo("35.7");
    }

    @Test
    void promotionDaysPercentFollowsTheConfiguredMinimumDays() {
        BadgeThresholds three = new BadgeThresholds(90, 3, new BigDecimal("10"), 3);
        List<PricePoint> twoDays = List.of(priced(1, "1.00"), promo(0, "0.50", "1.00"));
        List<PricePoint> threeDays = concat(twoDays, priced(2, "1.00"));

        assertThat(BadgeEvaluator.evaluate(twoDays, three, CLOCK).promotionDaysPercent()).isNull();
        assertThat(BadgeEvaluator.evaluate(threeDays, three, CLOCK).promotionDaysPercent()).isEqualByComparingTo("33.3");
    }

    @Test
    void promotionDaysPercentIsZeroNotNullWhenNothingWasOnPromotion() {
        BadgeResult result = evaluate(repeated(14, 0, "1.00"));

        assertThat(result.promotionDaysPercent()).isNotNull();
        assertThat(result.promotionDaysPercent()).isEqualByComparingTo("0");
    }

    @Test
    void promotionDaysPercentCountsPastAndCurrentPromotionsOverPricedDaysOnly() {
        List<PricePoint> points = new ArrayList<>();
        for (int daysAgo = 29; daysAgo >= 20; daysAgo--) {
            points.add(new PricePoint(daysAgo(daysAgo), null, new BigDecimal("1.00"), true, null));
        }
        for (int daysAgo = 19; daysAgo >= 15; daysAgo--) {
            points.add(promo(daysAgo, "0.60", "1.00"));
        }
        for (int daysAgo = 14; daysAgo >= 3; daysAgo--) {
            points.add(flagged(daysAgo, "1.00", false));
        }
        for (int daysAgo = 2; daysAgo >= 0; daysAgo--) {
            points.add(promo(daysAgo, "0.60", "1.00"));
        }

        BadgeResult result = evaluate(points);

        assertThat(result.promotionDaysPercent()).isEqualByComparingTo("40.0");
    }

    @Test
    void priceReducedSinceIsPassedThroughFromTheCurrentEntryOnly() {
        LocalDate currentClaim = LocalDate.of(2026, 12, 10);
        List<PricePoint> points = new ArrayList<>();
        for (int daysAgo = 20; daysAgo >= 1; daysAgo--) {
            points.add(new PricePoint(daysAgo(daysAgo), new BigDecimal("1.00"), null, null, LocalDate.of(2026, 1, 1)));
        }
        points.add(new PricePoint(daysAgo(0), new BigDecimal("1.00"), null, null, currentClaim));

        assertThat(evaluate(points).priceReducedSince()).isEqualTo(currentClaim);
    }

    @Test
    void priceReducedSinceIsPassedThroughWhileLearningAndIsNullWhenAbsent() {
        LocalDate claim = LocalDate.of(2026, 12, 10);

        BadgeResult learning = evaluate(List.of(new PricePoint(daysAgo(0), new BigDecimal("1.00"), null, null, claim)));
        BadgeResult absent = evaluate(List.of(priced(0, "1.00")));

        assertThat(learning.badgeType()).isEqualTo(BadgeType.STILL_LEARNING);
        assertThat(learning.priceReducedSince()).isEqualTo(claim);
        assertThat(absent.priceReducedSince()).isNull();
    }

    @Test
    void priceReducedSinceNeverChangesTheBadgeOrTheHistory() {
        List<PricePoint> without = new ArrayList<>(repeated(13, 1, "1.00"));
        without.add(priced(0, "0.80"));
        List<PricePoint> with = new ArrayList<>(repeated(13, 1, "1.00"));
        with.add(new PricePoint(daysAgo(0), new BigDecimal("0.80"), null, null, daysAgo(2)));

        BadgeResult plain = evaluate(without);
        BadgeResult claimed = evaluate(with);

        assertThat(claimed.badgeType()).isEqualTo(plain.badgeType());
        assertThat(claimed.regularDaysObserved()).isEqualTo(plain.regularDaysObserved());
        assertThat(claimed.usualPrice()).isEqualByComparingTo(plain.usualPrice());
        assertThat(claimed.percentBelowUsual()).isEqualByComparingTo(plain.percentBelowUsual());
    }

    // ---- properties (fixed seed) ----------------------------------------------------------------------

    @Test
    void shufflingTheInputNeverChangesTheResult() {
        Random random = new Random(20261221L);
        Comparator<BigDecimal> byValue = Comparator.nullsFirst(BigDecimal::compareTo);
        for (int round = 0; round < 300; round++) {
            List<PricePoint> history = randomHistory(random);
            List<PricePoint> shuffled = new ArrayList<>(history);
            Collections.shuffle(shuffled, random);

            BadgeResult expected = evaluate(history);
            BadgeResult actual = evaluate(shuffled);

            assertThat(actual).as("round %d", round)
                    .usingRecursiveComparison()
                    .withComparatorForType(byValue, BigDecimal.class)
                    .isEqualTo(expected);
        }
    }

    @Test
    void multiplyingEveryPriceByTheSameFactorChangesNeitherTypeNorPercentages() {
        Random random = new Random(20261221L);
        String[] factors = {"3", "0.5", "12.5", "100"};
        Map<BadgeType, Integer> seen = new EnumMap<>(BadgeType.class);
        for (int round = 0; round < 300; round++) {
            List<PricePoint> history = randomHistory(random);
            BigDecimal factor = new BigDecimal(factors[round % factors.length]);
            List<PricePoint> scaled = history.stream().map(p -> scale(p, factor)).toList();

            BadgeResult base = evaluate(history);
            BadgeResult other = evaluate(scaled);
            seen.merge(base.badgeType(), 1, Integer::sum);

            assertThat(other.badgeType()).as("round %d type", round).isEqualTo(base.badgeType());
            assertThat(other.regularDaysObserved()).as("round %d days", round).isEqualTo(base.regularDaysObserved());
            assertSameValue(other.percentBelowUsual(), base.percentBelowUsual(), "below usual", round);
            assertSameValue(other.advertisedDiscountPercent(), base.advertisedDiscountPercent(), "advertised", round);
            assertSameValue(other.promotionDaysPercent(), base.promotionDaysPercent(), "promotion days", round);
            if (base.usualPrice() != null) {
                assertThat(other.usualPrice()).as("round %d usual", round)
                        .isEqualByComparingTo(base.usualPrice().multiply(factor));
            }
        }
        long decided = seen.entrySet().stream()
                .filter(e -> e.getKey() != BadgeType.STILL_LEARNING && e.getKey() != BadgeType.NO_CURRENT_PRICE)
                .mapToInt(Map.Entry::getValue).sum();
        assertThat(decided).as("the generator must reach real badges, not only the trivial types").isGreaterThan(100);
    }

    // ---- helpers --------------------------------------------------------------------------------------

    private static void assertSameValue(BigDecimal actual, BigDecimal expected, String what, int round) {
        if (expected == null) {
            assertThat(actual).as("round %d %s", round, what).isNull();
        } else {
            assertThat(actual).as("round %d %s", round, what).isEqualByComparingTo(expected);
        }
    }

    private static PricePoint scale(PricePoint p, BigDecimal factor) {
        return new PricePoint(
                p.date(),
                p.price() == null ? null : p.price().multiply(factor),
                p.regularPrice() == null ? null : p.regularPrice().multiply(factor),
                p.onPromotion(),
                p.priceReducedSince());
    }

    private static List<PricePoint> randomHistory(Random random) {
        int days = 1 + random.nextInt(120);
        List<PricePoint> points = new ArrayList<>();
        for (int daysAgo = 0; daysAgo < days; daysAgo++) {
            double roll = random.nextDouble();
            if (roll < 0.08) {
                continue;
            }
            if (roll < 0.16) {
                points.add(unavailable(daysAgo));
                continue;
            }
            BigDecimal price = BigDecimal.valueOf(100 + random.nextInt(60), 2);
            Boolean flag = switch (random.nextInt(3)) {
                case 0 -> null;
                case 1 -> Boolean.FALSE;
                default -> Boolean.TRUE;
            };
            BigDecimal regular = random.nextBoolean() ? price.add(BigDecimal.valueOf(random.nextInt(50), 2)) : null;
            points.add(new PricePoint(daysAgo(daysAgo), price, regular, flag, null));
        }
        return points;
    }

    /** 14 priced days: twelve at 1.00, a low of 0.50 yesterday, then the given current price. */
    private static List<PricePoint> usualThenLowYesterdayThenCurrent(String current) {
        List<PricePoint> points = new ArrayList<>(repeated(12, 2, "1.00"));
        points.add(priced(1, "0.50"));
        points.add(priced(0, current));
        return points;
    }

    /** 14 priced days: twelve at 4.00, a low of 1.00 yesterday, then the given current price. */
    private static List<PricePoint> usual4ThenLowYesterdayThenCurrent(String current) {
        List<PricePoint> points = new ArrayList<>(repeated(12, 2, "4.00"));
        points.add(priced(1, "1.00"));
        points.add(priced(0, current));
        return points;
    }

    /** 13 normal days at 1.00, 16 promotion days at 0.60, one breaker day at 1.00, then a current promotion run at 0.50. */
    private static List<PricePoint> earlierPromotionsThenBreakerThenCurrentRun(Boolean breakerFlag) {
        List<PricePoint> points = new ArrayList<>(repeated(13, 21, "1.00"));
        for (int daysAgo = 20; daysAgo >= 5; daysAgo--) {
            points.add(promo(daysAgo, "0.60", "1.00"));
        }
        points.add(flagged(4, "1.00", breakerFlag));
        for (int daysAgo = 3; daysAgo >= 0; daysAgo--) {
            points.add(promo(daysAgo, "0.50", "1.00"));
        }
        return points;
    }
}
