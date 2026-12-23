package com.antdevrealm.pricer_backend.ingestion.devhistory;

import com.antdevrealm.pricer_backend.badge.BadgeEvaluator;
import com.antdevrealm.pricer_backend.badge.BadgeResult;
import com.antdevrealm.pricer_backend.badge.enums.BadgeType;
import com.antdevrealm.pricer_backend.badge.value.BadgeThresholds;
import com.antdevrealm.pricer_backend.badge.value.PricePoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class DevPriceHistoryTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);
    private static final ZoneId VIENNA = ZoneId.of("Europe/Vienna");
    private static final Clock CLOCK = Clock.fixed(TODAY.atTime(12, 0).atZone(VIENNA).toInstant(), VIENNA);
    private static final BadgeThresholds THRESHOLDS = new BadgeThresholds(90, 14, new BigDecimal("10"));

    @ParameterizedTest
    @CsvSource({
            DevPriceHistory.LOWEST_SEEN + ",LOWEST_SEEN",
            DevPriceHistory.GOOD_PRICE + ",GOOD_PRICE",
            DevPriceHistory.HIGHER_THAN_USUAL + ",HIGHER_THAN_USUAL",
            DevPriceHistory.STILL_LEARNING + ",STILL_LEARNING",
            DevPriceHistory.NO_CURRENT_PRICE + ",NO_CURRENT_PRICE",
            DevPriceHistory.RAISED_THEN_REDUCED + ",NORMAL"})
    void eachExampleProductShowsItsBadge(String slug, BadgeType badgeType) {
        assertThat(badgeOf(slug).badgeType()).isEqualTo(badgeType);
    }

    @Test
    void aPriceRaisedAndThenReducedClaimsADiscountThatIsNotThere() {
        BadgeResult badge = badgeOf(DevPriceHistory.RAISED_THEN_REDUCED);

        assertThat(badge.advertisedDiscountPercent()).isGreaterThan(new BigDecimal("20"));
        assertThat(badge.currentPrice()).isEqualByComparingTo(badge.usualPrice());
        assertThat(badge.priceReducedSince()).isEqualTo(TODAY.minusDays(3));
    }

    @Test
    void everyOtherProductIsNormalWhateverItsSlug() {
        assertThat(IntStream.range(0, 500).mapToObj(i -> "product-" + i))
                .allSatisfy(slug -> assertThat(badgeOf(slug).badgeType()).as(slug).isEqualTo(BadgeType.NORMAL));
    }

    @ParameterizedTest
    @ValueSource(strings = {DevPriceHistory.LOWEST_SEEN, DevPriceHistory.NO_CURRENT_PRICE, "spaghetti"})
    void coversEachOfThe90DaysUpToTodayOnce(String slug) {
        List<LocalDate> expected = TODAY.minusDays(89).datesUntil(TODAY.plusDays(1)).toList();

        assertThat(DevPriceHistory.of(slug, TODAY)).extracting(DevPrice::date)
                .containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void theSameDayGivesTheSamePrices() {
        assertThat(DevPriceHistory.of("spaghetti", TODAY)).isEqualTo(DevPriceHistory.of("spaghetti", TODAY));
    }

    private static BadgeResult badgeOf(String slug) {
        List<PricePoint> pricePoints = DevPriceHistory.of(slug, TODAY).stream()
                .map(day -> new PricePoint(day.date(), day.price(), day.regularPrice(), day.onPromotion(),
                        day.priceReducedSince()))
                .toList();
        return BadgeEvaluator.evaluate(pricePoints, THRESHOLDS, CLOCK);
    }
}
