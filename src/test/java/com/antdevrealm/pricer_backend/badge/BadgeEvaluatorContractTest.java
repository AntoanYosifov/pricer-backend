package com.antdevrealm.pricer_backend.badge;

import com.antdevrealm.pricer_backend.badge.enums.BadgeType;
import com.antdevrealm.pricer_backend.badge.value.BadgeThresholds;
import com.antdevrealm.pricer_backend.badge.value.PricePoint;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Written from the issue's acceptance criteria only. Extends BadgeEvaluatorTest with the cases it does not
 * reach: exact-boundary arithmetic with non-terminating usual prices, run-ending rules for unavailable days,
 * custom thresholds, and an independent oracle compared over seeded random histories.
 */
class BadgeEvaluatorContractTest {

    private static final ZoneId VIENNA = ZoneId.of("Europe/Vienna");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 21);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-21T09:00:00Z"), VIENNA);
    private static final BadgeThresholds DEFAULTS = new BadgeThresholds(90, 14, new BigDecimal("10"));

    private static BadgeResult evaluate(List<PricePoint> points) {
        return BadgeEvaluator.evaluate(points, DEFAULTS, CLOCK);
    }

    private static LocalDate daysAgo(int days) {
        return TODAY.minusDays(days);
    }

    private static PricePoint priced(int daysAgo, String price) {
        return new PricePoint(daysAgo(daysAgo), new BigDecimal(price), null, null, null);
    }

    private static PricePoint promo(int daysAgo, String price, String regular) {
        return new PricePoint(daysAgo(daysAgo), new BigDecimal(price), new BigDecimal(regular), true, null);
    }

    private static PricePoint unavailable(int daysAgo, Boolean flag) {
        return new PricePoint(daysAgo(daysAgo), null, null, flag, null);
    }

    private static List<PricePoint> repeated(int days, int newestDaysAgo, String price) {
        List<PricePoint> points = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            points.add(priced(newestDaysAgo + i, price));
        }
        return points;
    }

    // ---- promotion run -------------------------------------------------------------------------------

    @Test
    void anUnavailableDayFlaggedNotPromotionDoesNotEndThePromotionRun() {
        List<PricePoint> points = new ArrayList<>(repeated(14, 5, "1.00"));
        points.add(promo(4, "0.50", "1.00"));
        points.add(unavailable(3, Boolean.FALSE));
        points.add(promo(2, "0.50", "1.00"));
        points.add(promo(1, "0.50", "1.00"));
        points.add(promo(0, "0.50", "1.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.daysObserved()).isEqualTo(14);
        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
        assertThat(result.badgeType()).isEqualTo(BadgeType.LOWEST_SEEN);
    }

    @Test
    void aPricedNonPromotionDayInsideTheRunEndsItEvenWhenTheRunIsLongOnBothSides() {
        List<PricePoint> points = new ArrayList<>(repeated(10, 12, "1.00"));
        for (int daysAgo = 11; daysAgo >= 6; daysAgo--) {
            points.add(promo(daysAgo, "0.50", "1.00"));
        }
        points.add(priced(5, "1.00"));
        for (int daysAgo = 4; daysAgo >= 0; daysAgo--) {
            points.add(promo(daysAgo, "0.50", "1.00"));
        }

        BadgeResult result = evaluate(points);

        assertThat(result.daysObserved()).isEqualTo(17);
        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
    }

    @Test
    void aCurrentPromotionPricedAboveTheUsualPriceStillReadsHigherThanUsual() {
        List<PricePoint> points = new ArrayList<>(repeated(14, 1, "1.00"));
        points.add(promo(0, "1.50", "2.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.HIGHER_THAN_USUAL);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("-50.0");
        assertThat(result.advertisedDiscountPercent()).isEqualByComparingTo("25.0");
    }

    @Test
    void aStaleCurrentPromotionEntryBuildsItsRunBackwardsFromItsOwnDate() {
        List<PricePoint> points = new ArrayList<>(repeated(14, 5, "1.00"));
        points.add(promo(4, "0.50", "1.00"));
        points.add(promo(3, "0.50", "1.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.pricedOn()).isEqualTo(daysAgo(3));
        assertThat(result.daysObserved()).isEqualTo(14);
        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
        assertThat(result.badgeType()).isEqualTo(BadgeType.LOWEST_SEEN);
    }

    // ---- lowest seen ---------------------------------------------------------------------------------

    @Test
    void aLowerPriceJustOutsideTheWindowDoesNotBlockLowestSeen() {
        List<PricePoint> points = new ArrayList<>(repeated(13, 1, "2.00"));
        points.add(priced(0, "1.00"));
        points.add(priced(90, "0.10"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.LOWEST_SEEN);
        assertThat(result.daysObserved()).isEqualTo(14);
    }

    @Test
    void atTheMinimumButNotBelowTheUsualPriceIsNormal() {
        List<PricePoint> points = new ArrayList<>(repeated(8, 0, "1.00"));
        points.addAll(repeated(6, 8, "2.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("0");
    }

    // ---- exact arithmetic ----------------------------------------------------------------------------

    /** 14 priced days, median 1.005 (average of 1.00 and 1.01), one early low so the current price is no minimum. */
    private static List<PricePoint> medianOfOnePointZeroZeroFiveWithCurrent(String current) {
        List<PricePoint> points = new ArrayList<>();
        points.add(priced(1, "0.50"));
        points.addAll(repeated(5, 2, "1.00"));
        points.addAll(repeated(7, 7, "1.01"));
        points.add(priced(0, current));
        return points;
    }

    @Test
    void exactlyTenPercentBelowAnAveragedUsualPriceIsNormalAndOneTenThousandthLowerIsGood() {
        BadgeResult onTheBoundary = evaluate(medianOfOnePointZeroZeroFiveWithCurrent("0.9045"));
        BadgeResult justBelow = evaluate(medianOfOnePointZeroZeroFiveWithCurrent("0.9044"));

        assertThat(onTheBoundary.usualPrice()).isEqualByComparingTo("1.005");
        assertThat(onTheBoundary.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(justBelow.badgeType()).isEqualTo(BadgeType.GOOD_PRICE);
    }

    @Test
    void exactlyTenPercentAboveAnAveragedUsualPriceIsNormalAndOneTenThousandthHigherIsHigher() {
        List<PricePoint> onTheBoundary = new ArrayList<>(repeated(7, 1, "1.00"));
        onTheBoundary.addAll(repeated(6, 8, "1.01"));
        List<PricePoint> justAbove = new ArrayList<>(onTheBoundary);
        onTheBoundary.add(priced(0, "1.1055"));
        justAbove.add(priced(0, "1.1056"));

        assertThat(evaluate(onTheBoundary).usualPrice()).isEqualByComparingTo("1.005");
        assertThat(evaluate(onTheBoundary).badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(evaluate(justAbove).badgeType()).isEqualTo(BadgeType.HIGHER_THAN_USUAL);
    }

    @Test
    void aNonTerminatingPercentageDoesNotThrowAndRoundsToOneDecimal() {
        List<PricePoint> points = new ArrayList<>(repeated(12, 2, "7.00"));
        points.add(priced(1, "1.00"));
        points.add(priced(0, "3.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.usualPrice()).isEqualByComparingTo("7.00");
        assertThat(result.percentBelowUsual()).isEqualByComparingTo("57.1");
        assertThat(result.badgeType()).isEqualTo(BadgeType.GOOD_PRICE);
    }

    @Test
    void theCurrentPriceIsReturnedUnrounded() {
        BadgeResult result = evaluate(repeated(14, 0, "1.005"));

        assertThat(result.currentPrice()).isEqualByComparingTo("1.005");
        assertThat(result.usualPrice()).isEqualByComparingTo("1.005");
    }

    @Test
    void everyReturnedPercentageHasAtMostOneDecimal() {
        List<PricePoint> points = new ArrayList<>(repeated(10, 3, "3.00"));
        points.add(promo(2, "2.00", "3.00"));
        points.add(promo(1, "2.00", "3.00"));
        points.add(promo(0, "2.00", "3.00"));
        points.addAll(repeated(7, 13, "3.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.percentBelowUsual().scale()).isLessThanOrEqualTo(1);
        assertThat(result.advertisedDiscountPercent().scale()).isLessThanOrEqualTo(1);
        assertThat(result.promotionDaysPercent().scale()).isLessThanOrEqualTo(1);
        assertThat(result.advertisedDiscountPercent()).isEqualByComparingTo("33.3");
        assertThat(result.promotionDaysPercent()).isEqualByComparingTo("15.0");
    }

    // ---- thresholds ----------------------------------------------------------------------------------

    @Test
    void aBandOfZeroTurnsAnyDeviationIntoAVerdictAndNothingIntoNormal() {
        BadgeThresholds noBand = new BadgeThresholds(90, 14, BigDecimal.ZERO);
        List<PricePoint> flat = repeated(14, 0, "1.00");
        List<PricePoint> higher = new ArrayList<>(repeated(13, 1, "1.00"));
        higher.add(priced(0, "1.01"));
        List<PricePoint> good = new ArrayList<>(repeated(12, 2, "1.00"));
        good.add(priced(1, "0.50"));
        good.add(priced(0, "0.99"));

        assertThat(BadgeEvaluator.evaluate(flat, noBand, CLOCK).badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(BadgeEvaluator.evaluate(higher, noBand, CLOCK).badgeType()).isEqualTo(BadgeType.HIGHER_THAN_USUAL);
        assertThat(BadgeEvaluator.evaluate(good, noBand, CLOCK).badgeType()).isEqualTo(BadgeType.GOOD_PRICE);
    }

    @Test
    void aWindowOfOneDayUsesOnlyToday() {
        BadgeThresholds oneDay = new BadgeThresholds(1, 1, new BigDecimal("10"));
        List<PricePoint> points = List.of(priced(0, "1.00"), priced(1, "5.00"), priced(2, "0.10"));

        BadgeResult result = BadgeEvaluator.evaluate(points, oneDay, CLOCK);

        assertThat(result.daysObserved()).isEqualTo(1);
        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
    }

    // ---- history -------------------------------------------------------------------------------------

    @Test
    void aFutureUnavailableEntryDoesNotMaskTheCurrentPrice() {
        List<PricePoint> points = new ArrayList<>(repeated(14, 0, "1.00"));
        points.add(unavailable(-1, null));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(result.pricedOn()).isEqualTo(TODAY);
    }

    @Test
    void yearsOfOlderHistoryAreIgnored() {
        List<PricePoint> points = new ArrayList<>(repeated(14, 0, "1.00"));
        points.addAll(repeated(3000, 90, "100.00"));

        BadgeResult result = evaluate(points);

        assertThat(result.badgeType()).isEqualTo(BadgeType.NORMAL);
        assertThat(result.daysObserved()).isEqualTo(14);
        assertThat(result.usualPrice()).isEqualByComparingTo("1.00");
    }

    // ---- properties and oracle (fixed seed) ----------------------------------------------------------

    private static final BigDecimal[] PRICE_POOL = {
            bd("0.50"), bd("0.80"), bd("0.89"), bd("0.90"), bd("0.91"), bd("1.00"), bd("1.00"), bd("1.00"),
            bd("1.09"), bd("1.10"), bd("1.11"), bd("1.50")
    };

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    /** Oldest to newest, with streaks of promotion days, gaps and unavailable days (any flag). */
    private static List<PricePoint> randomHistory(Random random, int maxDays) {
        int days = 1 + random.nextInt(maxDays);
        List<PricePoint> points = new ArrayList<>();
        boolean promotionStreak = false;
        for (int daysAgo = days - 1; daysAgo >= 0; daysAgo--) {
            double roll = random.nextDouble();
            if (roll < 0.06) {
                continue;
            }
            if (random.nextDouble() < 0.15) {
                promotionStreak = !promotionStreak;
            }
            if (roll < 0.14) {
                Boolean flag = switch (random.nextInt(3)) {
                    case 0 -> null;
                    case 1 -> Boolean.FALSE;
                    default -> Boolean.TRUE;
                };
                points.add(new PricePoint(daysAgo(daysAgo), null, null, flag, null));
                continue;
            }
            BigDecimal price = PRICE_POOL[random.nextInt(PRICE_POOL.length)];
            Boolean flag = promotionStreak ? Boolean.TRUE : (random.nextBoolean() ? Boolean.FALSE : null);
            BigDecimal regular = random.nextInt(3) == 0 ? null : price.add(BigDecimal.valueOf(random.nextInt(60) - 10, 2));
            LocalDate reduced = random.nextInt(4) == 0 ? daysAgo(random.nextInt(30)) : null;
            points.add(new PricePoint(daysAgo(daysAgo), price, regular, flag, reduced));
        }
        return points;
    }

    private record Expected(BadgeType type, BigDecimal current, LocalDate pricedOn, BigDecimal usual,
                            BigDecimal percent, boolean percentIsNegativeTie, int days,
                            BigDecimal advertised, BigDecimal promotionDays, LocalDate reducedSince) {
    }

    private static BigDecimal pct(BigDecimal numerator, BigDecimal denominator) {
        return numerator.multiply(BigDecimal.valueOf(100)).divide(denominator, MathContext.DECIMAL128);
    }

    private static BigDecimal oneDecimal(BigDecimal value) {
        return value.setScale(1, RoundingMode.HALF_UP);
    }

    /** Written straight from the acceptance criteria, independent of the production code. */
    private static Expected oracle(List<PricePoint> input, BadgeThresholds thresholds) {
        LocalDate first = TODAY.minusDays(thresholds.windowDays() - 1L);
        List<PricePoint> window = input.stream()
                .filter(p -> !p.date().isBefore(first) && !p.date().isAfter(TODAY))
                .sorted(Comparator.comparing(PricePoint::date))
                .toList();
        if (window.isEmpty() || !window.getLast().isPriced()) {
            return new Expected(BadgeType.NO_CURRENT_PRICE, null, null, null, null, false, 0, null, null, null);
        }
        PricePoint current = window.getLast();
        List<PricePoint> priced = window.stream().filter(PricePoint::isPriced).toList();

        Set<LocalDate> run = new HashSet<>();
        if (current.isPromotion()) {
            for (int i = priced.size() - 1; i >= 0 && priced.get(i).isPromotion(); i--) {
                run.add(priced.get(i).date());
            }
        }
        List<BigDecimal> baseline = priced.stream().filter(p -> !run.contains(p.date())).map(PricePoint::price)
                .sorted().toList();

        BigDecimal promotionDays = null;
        if (priced.size() >= 14) {
            long promos = priced.stream().filter(PricePoint::isPromotion).count();
            promotionDays = oneDecimal(pct(BigDecimal.valueOf(promos), BigDecimal.valueOf(priced.size())));
        }
        BigDecimal advertised = null;
        if (current.isPromotion() && current.regularPrice() != null
                && current.regularPrice().compareTo(current.price()) > 0) {
            advertised = oneDecimal(pct(current.regularPrice().subtract(current.price()), current.regularPrice()));
        }
        if (baseline.size() < thresholds.minimumDays()) {
            return new Expected(BadgeType.STILL_LEARNING, current.price(), current.date(), null, null, false,
                    baseline.size(), advertised, promotionDays, current.priceReducedSince());
        }

        int n = baseline.size();
        BigDecimal usual = n % 2 == 1
                ? baseline.get(n / 2)
                : baseline.get(n / 2 - 1).add(baseline.get(n / 2)).divide(BigDecimal.valueOf(2));
        BigDecimal min = priced.stream().map(PricePoint::price).min(Comparator.naturalOrder()).orElseThrow();
        BigDecimal diff = usual.subtract(current.price());
        BigDecimal band = thresholds.bandPercent().multiply(usual);
        BigDecimal scaledDiff = diff.multiply(BigDecimal.valueOf(100));

        BadgeType type;
        if (current.price().compareTo(min) <= 0 && diff.signum() > 0) {
            type = BadgeType.LOWEST_SEEN;
        } else if (scaledDiff.compareTo(band) > 0) {
            type = BadgeType.GOOD_PRICE;
        } else if (scaledDiff.negate().compareTo(band) > 0) {
            type = BadgeType.HIGHER_THAN_USUAL;
        } else {
            type = BadgeType.NORMAL;
        }
        BigDecimal exact = pct(diff, usual);
        boolean negativeTie = exact.signum() < 0
                && exact.multiply(BigDecimal.TEN).remainder(BigDecimal.ONE).abs().compareTo(new BigDecimal("0.5")) == 0;
        return new Expected(type, current.price(), current.date(), usual, oneDecimal(exact), negativeTie, n,
                advertised, promotionDays, current.priceReducedSince());
    }

    private static void assertSame(BigDecimal actual, BigDecimal expected, String what, int round) {
        if (expected == null) {
            assertThat(actual).as("round %d %s", round, what).isNull();
        } else {
            assertThat(actual).as("round %d %s", round, what).isNotNull();
            assertThat(actual).as("round %d %s", round, what).isEqualByComparingTo(expected);
        }
    }

    private static void assertMatchesOracle(BadgeResult actual, Expected expected, int round) {
        assertThat(actual.badgeType()).as("round %d type", round).isEqualTo(expected.type());
        assertSame(actual.currentPrice(), expected.current(), "current", round);
        assertThat(actual.pricedOn()).as("round %d pricedOn", round).isEqualTo(expected.pricedOn());
        assertSame(actual.usualPrice(), expected.usual(), "usual", round);
        if (expected.type() != BadgeType.NO_CURRENT_PRICE) {
            assertThat(actual.daysObserved()).as("round %d days", round).isEqualTo(expected.days());
        }
        if (expected.percentIsNegativeTie()) {
            assertThat(actual.percentBelowUsual()).as("round %d percent (negative tie)", round)
                    .isIn(expected.percent(), expected.percent().add(new BigDecimal("0.1")));
        } else {
            assertSame(actual.percentBelowUsual(), expected.percent(), "percentBelowUsual", round);
        }
        assertSame(actual.advertisedDiscountPercent(), expected.advertised(), "advertised", round);
        assertSame(actual.promotionDaysPercent(), expected.promotionDays(), "promotionDays", round);
        assertThat(actual.priceReducedSince()).as("round %d reducedSince", round).isEqualTo(expected.reducedSince());
    }

    @Test
    void evaluatorAgreesWithAnIndependentOracleOverSeededRandomHistories() {
        Random random = new Random(46_2026_12_21L);
        int[] windows = {90, 30, 20};
        String[] bands = {"10", "5", "25", "0"};
        Map<BadgeType, Integer> seen = new EnumMap<>(BadgeType.class);
        for (int round = 0; round < 3000; round++) {
            BadgeThresholds thresholds = new BadgeThresholds(windows[round % windows.length], 14,
                    new BigDecimal(bands[(round / 3) % bands.length]));
            List<PricePoint> history = randomHistory(random, 130);
            List<PricePoint> shuffled = new ArrayList<>(history);
            Collections.shuffle(shuffled, random);

            BadgeResult actual = BadgeEvaluator.evaluate(shuffled, thresholds, CLOCK);
            Expected expected = oracle(history, thresholds);

            assertMatchesOracle(actual, expected, round);
            seen.merge(actual.badgeType(), 1, Integer::sum);
        }
        for (BadgeType type : BadgeType.values()) {
            assertThat(seen.getOrDefault(type, 0)).as("generator reaches %s", type).isGreaterThan(20);
        }
    }

    @Test
    void entriesOutsideTheWindowAndInTheFutureNeverChangeTheResult() {
        Random random = new Random(20261221L);
        for (int round = 0; round < 500; round++) {
            List<PricePoint> history = randomHistory(random, 89);
            List<PricePoint> extended = new ArrayList<>(history);
            for (int daysAgo = 90; daysAgo < 400; daysAgo += 1 + random.nextInt(3)) {
                extended.add(new PricePoint(daysAgo(daysAgo), bd("0.01"), bd("99.00"), Boolean.TRUE, daysAgo(daysAgo)));
            }
            for (int ahead = 1; ahead <= 30; ahead++) {
                extended.add(new PricePoint(TODAY.plusDays(ahead), random.nextBoolean() ? null : bd("0.01"),
                        null, Boolean.TRUE, null));
            }
            Collections.shuffle(extended, random);

            BadgeResult base = evaluate(history);
            BadgeResult withNoise = evaluate(extended);

            assertThat(withNoise).as("round %d", round).usingRecursiveComparison()
                    .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                    .isEqualTo(base);
        }
    }

    @Test
    void theTypeAlwaysAgreesWithTheRoundedPercentageItReturns() {
        Random random = new Random(7L);
        for (int round = 0; round < 1000; round++) {
            BadgeResult result = evaluate(randomHistory(random, 120));
            BigDecimal percent = result.percentBelowUsual();
            switch (result.badgeType()) {
                case GOOD_PRICE -> assertThat(percent).as("round %d", round).isGreaterThanOrEqualTo(bd("10.0"));
                case HIGHER_THAN_USUAL -> assertThat(percent).as("round %d", round).isLessThanOrEqualTo(bd("-10.0"));
                case NORMAL -> assertThat(percent).as("round %d", round)
                        .isBetween(bd("-10.0"), bd("10.0"));
                case LOWEST_SEEN -> assertThat(percent).as("round %d", round).isGreaterThanOrEqualTo(BigDecimal.ZERO);
                case STILL_LEARNING, NO_CURRENT_PRICE -> assertThat(percent).as("round %d", round).isNull();
            }
        }
    }
}
