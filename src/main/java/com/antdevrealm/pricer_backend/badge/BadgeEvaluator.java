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

/** Judges the newest price of one product in one store against that store's own history. */
public final class BadgeEvaluator {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal TWO = new BigDecimal("2");
    private static final int PERCENT_SCALE = 1;

    private BadgeEvaluator() {
    }

    public static BadgeResult evaluate(List<PricePoint> pricePoints, BadgeThresholds badgeThresholds, Clock clock) {
        requireOnePerDate(pricePoints);
        List<PricePoint> newestFirstPricePoints = inWindow(pricePoints, badgeThresholds.windowDays(), LocalDate.now(clock));
        if (newestFirstPricePoints.isEmpty() || !newestFirstPricePoints.getFirst().isPriced()) {
            return new BadgeResult(BadgeType.NO_CURRENT_PRICE, null, null, null, null, 0, null, null, null);
        }

        PricePoint currentPricePoint = newestFirstPricePoints.getFirst();
        List<PricePoint> pricedPricePoints = newestFirstPricePoints.stream().filter(PricePoint::isPriced).toList();
        List<PricePoint> usualPricePoints = withoutCurrentPromotion(pricedPricePoints);

        BigDecimal currentPrice = currentPricePoint.price();
        boolean canJudge = usualPricePoints.size() >= badgeThresholds.minimumDays();
        BigDecimal usualPrice = canJudge ? median(usualPricePoints) : null;
        return new BadgeResult(
                canJudge ? judge(currentPrice, usualPrice, lowest(pricedPricePoints), badgeThresholds.bandPercent())
                        : BadgeType.STILL_LEARNING,
                currentPrice,
                currentPricePoint.date(),
                usualPrice,
                canJudge ? percentBelow(usualPrice, currentPrice) : null,
                usualPricePoints.size(),
                advertisedDiscountPercent(currentPricePoint),
                promotionDaysPercent(pricedPricePoints, badgeThresholds.minimumDays()),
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

    // Otherwise a long promotion pulls the median down to itself and reads as normal.
    private static List<PricePoint> withoutCurrentPromotion(List<PricePoint> newestFirstPricePoints) {
        return newestFirstPricePoints.stream().dropWhile(PricePoint::isPromotion).toList();
    }

    private static BadgeType judge(BigDecimal currentPrice, BigDecimal usualPrice, BigDecimal lowestPrice,
                                   BigDecimal bandPercent) {
        BigDecimal belowUsual = usualPrice.subtract(currentPrice);
        // A price that never changes is always at its own minimum, so the minimum alone proves nothing.
        if (currentPrice.compareTo(lowestPrice) <= 0 && belowUsual.signum() > 0) {
            return BadgeType.LOWEST_SEEN;
        }
        boolean isOutsideBand = belowUsual.abs().multiply(HUNDRED).compareTo(usualPrice.multiply(bandPercent)) > 0;
        if (!isOutsideBand) {
            return BadgeType.NORMAL;
        }
        return belowUsual.signum() > 0 ? BadgeType.GOOD_PRICE : BadgeType.HIGHER_THAN_USUAL;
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
        if (!pricePoint.isPromotion() || regularPrice == null || regularPrice.compareTo(pricePoint.price()) <= 0) {
            return null;
        }
        return percentBelow(regularPrice, pricePoint.price());
    }

    private static BigDecimal promotionDaysPercent(List<PricePoint> pricePoints, int minimumDays) {
        if (pricePoints.size() < minimumDays) {
            return null;
        }
        long promotionDays = pricePoints.stream().filter(PricePoint::isPromotion).count();
        return percent(BigDecimal.valueOf(promotionDays), BigDecimal.valueOf(pricePoints.size()));
    }

    private static BigDecimal percentBelow(BigDecimal referencePrice, BigDecimal price) {
        return percent(referencePrice.subtract(price), referencePrice);
    }

    private static BigDecimal percent(BigDecimal part, BigDecimal whole) {
        return part.multiply(HUNDRED).divide(whole, PERCENT_SCALE, RoundingMode.HALF_UP);
    }
}
