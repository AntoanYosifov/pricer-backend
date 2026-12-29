package com.antdevrealm.pricer_backend.badge;

import com.antdevrealm.pricer_backend.badge.enums.BadgeType;
import com.antdevrealm.pricer_backend.badge.value.BadgeThresholds;
import com.antdevrealm.pricer_backend.badge.value.PricePoint;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class BadgeEvaluator {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal TWO = new BigDecimal("2");
    private static final int PERCENT_SCALE = 1;

    private BadgeEvaluator() {
    }

    /**
     * The newest price point in the window is the current price, unless it is older than the maximum age: when fetching a
     * product keeps failing, its last known price would otherwise be judged for weeks. A promotion is current only on
     * the day it was seen, because it can end from one day to the next. While it is a promotion, the days of that promotion are
     * left out of the usual price: a long promotion would otherwise become its own usual price and read as normal.
     * Only days without a promotion count towards the minimum: after an early promotion, the normal price would otherwise
     * read as higher than usual.
     *
     * @throws IllegalArgumentException if two price points share a date, also outside the window
     */
    public static BadgeResult evaluate(List<PricePoint> pricePoints, BadgeThresholds badgeThresholds, Clock clock) {
        requireOnePerDate(pricePoints);
        LocalDate today = LocalDate.now(clock);
        List<PricePoint> newestFirstPricePoints = inWindow(pricePoints, badgeThresholds.windowDays(), today);
        if (!startsWithCurrentPrice(newestFirstPricePoints, badgeThresholds.maximumAgeDays(), today)) {
            return BadgeResult.noCurrentPrice();
        }

        List<PricePoint> pricedPricePoints = newestFirstPricePoints.stream().filter(PricePoint::isPriced).toList();
        List<PricePoint> usualPricePoints = withoutCurrentPromotion(pricedPricePoints);
        PricePoint currentPricePoint = pricedPricePoints.getFirst();
        BigDecimal advertisedDiscountPercent = advertisedDiscountPercent(currentPricePoint);
        BigDecimal promotionDaysPercent = promotionDaysPercent(pricedPricePoints, badgeThresholds.minimumDays());
        int regularDaysObserved = countRegularDays(pricedPricePoints);
        if (regularDaysObserved < badgeThresholds.minimumDays()) {
            return BadgeResult.stillLearning(currentPricePoint, regularDaysObserved, advertisedDiscountPercent,
                    promotionDaysPercent);
        }

        BigDecimal currentPrice = currentPricePoint.price();
        BigDecimal usualPrice = median(usualPricePoints);
        return new BadgeResult(
                judge(currentPrice, usualPrice, lowest(pricedPricePoints), badgeThresholds.bandPercent()),
                currentPrice,
                currentPricePoint.date(),
                usualPrice,
                percentBelow(usualPrice, currentPrice),
                regularDaysObserved,
                advertisedDiscountPercent,
                promotionDaysPercent,
                currentPricePoint.priceReducedSince());
    }

    private static void requireOnePerDate(List<PricePoint> pricePoints) {
        Set<LocalDate> dates = new HashSet<>();
        for (PricePoint pricePoint : pricePoints) {
            if (!dates.add(pricePoint.date())) {
                throw new IllegalArgumentException("two price points for " + pricePoint.date());
            }
        }
    }

    private static List<PricePoint> inWindow(List<PricePoint> pricePoints, int windowDays, LocalDate today) {
        LocalDate firstDay = today.minusDays(windowDays - 1L);
        return pricePoints.stream()
                .filter(pricePoint -> !pricePoint.date().isBefore(firstDay) && !pricePoint.date().isAfter(today))
                .sorted(Comparator.comparing(PricePoint::date).reversed())
                .toList();
    }

    private static boolean startsWithCurrentPrice(List<PricePoint> newestFirstPricePoints, int maximumAgeDays,
                                                  LocalDate today) {
        if (newestFirstPricePoints.isEmpty()) {
            return false;
        }
        PricePoint newestPricePoint = newestFirstPricePoints.getFirst();
        LocalDate oldestAllowedDate = newestPricePoint.isKnownPromotion() ? today : today.minusDays(maximumAgeDays);
        return newestPricePoint.isPriced() && !newestPricePoint.date().isBefore(oldestAllowedDate);
    }

    private static List<PricePoint> withoutCurrentPromotion(List<PricePoint> pricedPricePoints) {
        return pricedPricePoints.stream().dropWhile(PricePoint::isKnownPromotion).toList();
    }

    private static int countRegularDays(List<PricePoint> pricedPricePoints) {
        return (int) pricedPricePoints.stream().filter(pricePoint -> !pricePoint.isKnownPromotion()).count();
    }

    private static BadgeType judge(BigDecimal currentPrice, BigDecimal usualPrice, BigDecimal lowestPrice,
                                   BigDecimal bandPercent) {
        boolean isBelowUsual = currentPrice.compareTo(usualPrice) < 0;
        boolean isLowest = currentPrice.compareTo(lowestPrice) <= 0;
        if (isLowest && isBelowUsual) {
            return BadgeType.LOWEST_SEEN;
        }
        if (isWithinBand(currentPrice, usualPrice, bandPercent)) {
            return BadgeType.NORMAL;
        }
        return isBelowUsual ? BadgeType.GOOD_PRICE : BadgeType.HIGHER_THAN_USUAL;
    }

    private static boolean isWithinBand(BigDecimal currentPrice, BigDecimal usualPrice, BigDecimal bandPercent) {
        BigDecimal difference = usualPrice.subtract(currentPrice).abs();
        return difference.multiply(HUNDRED).compareTo(usualPrice.multiply(bandPercent)) <= 0;
    }

    private static BigDecimal median(List<PricePoint> pricePoints) {
        List<BigDecimal> prices = pricePoints.stream().map(PricePoint::price).sorted().toList();
        int middle = prices.size() / 2;
        if (prices.size() % 2 == 1) {
            return prices.get(middle);
        }
        return prices.get(middle - 1).add(prices.get(middle)).divide(TWO);
    }

    private static BigDecimal lowest(List<PricePoint> pricePoints) {
        return pricePoints.stream().map(PricePoint::price).min(Comparator.naturalOrder()).orElseThrow();
    }

    private static BigDecimal advertisedDiscountPercent(PricePoint pricePoint) {
        BigDecimal regularPrice = pricePoint.regularPrice();
        if (!pricePoint.isKnownPromotion() || regularPrice == null || regularPrice.compareTo(pricePoint.price()) <= 0) {
            return null;
        }
        return percentBelow(regularPrice, pricePoint.price());
    }

    private static BigDecimal promotionDaysPercent(List<PricePoint> pricePoints, int minimumDays) {
        if (pricePoints.size() < minimumDays) {
            return null;
        }
        long promotionDays = pricePoints.stream().filter(PricePoint::isKnownPromotion).count();
        return percent(BigDecimal.valueOf(promotionDays), BigDecimal.valueOf(pricePoints.size()));
    }

    private static BigDecimal percentBelow(BigDecimal referencePrice, BigDecimal price) {
        return percent(referencePrice.subtract(price), referencePrice);
    }

    private static BigDecimal percent(BigDecimal part, BigDecimal whole) {
        return part.multiply(HUNDRED).divide(whole, PERCENT_SCALE, RoundingMode.HALF_UP);
    }
}
