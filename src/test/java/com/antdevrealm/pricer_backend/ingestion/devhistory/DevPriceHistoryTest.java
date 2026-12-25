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
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class DevPriceHistoryTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);
    private static final ZoneId VIENNA = ZoneId.of("Europe/Vienna");
    private static final BadgeThresholds THRESHOLDS = new BadgeThresholds(90, 14, new BigDecimal("10"), 3);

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

    /** Fixed numbers: comparing the code with itself would not notice prices that change with every app start. */
    @Test
    void oliveOilIsRaisedForTwoWeeksAndThenReducedToItsOldPrice() {
        List<DevPrice> newestFirst = DevPriceHistory.of(DevPriceHistory.RAISED_THEN_REDUCED, TODAY);

        assertThat(newestFirst.subList(0, 4)).allSatisfy(day -> {
            assertThat(day.price()).isEqualTo("1.89");
            assertThat(day.regularPrice()).isEqualTo("2.46");
            assertThat(day.onPromotion()).isTrue();
        });
        assertThat(newestFirst.subList(4, 18)).allSatisfy(day -> assertThat(day.price()).isEqualTo("2.46"));
        assertThat(newestFirst.subList(18, 90)).allSatisfy(day -> assertThat(day.price()).isEqualTo("1.89"));
    }

    // ---- adversarial additions (qa-tester, issue #50) ----

    /** Three years of start dates, with a leap day, every month end and every clock change. */
    private static final List<LocalDate> START_DATES =
            LocalDate.of(2026, 1, 1).datesUntil(LocalDate.of(2029, 1, 1)).toList();

    private static final Map<String, BadgeType> EXAMPLES = Map.of(
            DevPriceHistory.LOWEST_SEEN, BadgeType.LOWEST_SEEN,
            DevPriceHistory.GOOD_PRICE, BadgeType.GOOD_PRICE,
            DevPriceHistory.HIGHER_THAN_USUAL, BadgeType.HIGHER_THAN_USUAL,
            DevPriceHistory.STILL_LEARNING, BadgeType.STILL_LEARNING,
            DevPriceHistory.NO_CURRENT_PRICE, BadgeType.NO_CURRENT_PRICE,
            DevPriceHistory.RAISED_THEN_REDUCED, BadgeType.NORMAL);

    @Test
    void theExamplesKeepTheirBadgesWhicheverDayTheAppStarts() {
        List<String> wrong = new ArrayList<>();
        for (LocalDate today : START_DATES) {
            EXAMPLES.forEach((slug, expected) -> {
                BadgeType actual = badgeOf(slug, today).badgeType();
                if (actual != expected) {
                    wrong.add(today + " " + slug + " " + actual);
                }
            });
        }

        assertThat(wrong).isEmpty();
    }

    @Test
    void theRaisedThenReducedClaimHoldsWhicheverDayTheAppStarts() {
        assertThat(START_DATES).allSatisfy(today -> {
            BadgeResult badge = badgeOf(DevPriceHistory.RAISED_THEN_REDUCED, today);
            assertThat(badge.advertisedDiscountPercent()).isPositive();
            assertThat(badge.currentPrice()).isEqualByComparingTo(badge.usualPrice());
            assertThat(badge.priceReducedSince()).isBetween(today.minusDays(89), today);
        });
    }

    @Test
    void thePriceWasNormalThenRaisedThenBroughtBackOnTheClaimedDay() {
        List<DevPrice> days = DevPriceHistory.of(DevPriceHistory.RAISED_THEN_REDUCED, TODAY).stream()
                .filter(day -> day.price() != null)
                .sorted(Comparator.comparing(DevPrice::date))
                .toList();
        DevPrice current = days.getLast();
        List<LocalDate> raised = days.stream()
                .filter(day -> day.price().compareTo(current.price()) > 0)
                .map(DevPrice::date)
                .toList();

        assertThat(raised).isNotEmpty();
        assertThat(days).filteredOn(day -> day.date().isBefore(raised.getFirst())).isNotEmpty()
                .allSatisfy(day -> assertThat(day.price()).isEqualByComparingTo(current.price()));
        assertThat(days).filteredOn(day -> day.date().isAfter(raised.getLast())).isNotEmpty()
                .allSatisfy(day -> assertThat(day.price()).isEqualByComparingTo(current.price()));
        assertThat(current.priceReducedSince()).isEqualTo(raised.getLast().plusDays(1));
        assertThat(current.regularPrice()).isGreaterThan(current.price());
    }

    /** Any slug must give prices that the columns and the badge can take. The odd ones have extreme hash codes. */
    @Test
    void everyInventedDayIsAPossibleShopPrice() throws IOException {
        List<String> slugs = new ArrayList<>(seedSlugs());
        slugs.addAll(List.of("", "polygenelubricants", "öl"));
        IntStream.range(0, 2000).forEach(i -> slugs.add("product-" + i));
        List<String> impossible = new ArrayList<>();

        for (String slug : slugs) {
            for (DevPrice day : DevPriceHistory.of(slug, TODAY)) {
                BigDecimal price = day.price();
                BigDecimal regular = day.regularPrice();
                boolean wholeCents = price == null || price.signum() > 0 && price.stripTrailingZeros().scale() <= 2;
                boolean regularNotBelowPrice = price == null || regular == null || regular.compareTo(price) >= 0;
                boolean promotionIsCheaper = !Boolean.TRUE.equals(day.onPromotion())
                        || price != null && regular != null && regular.compareTo(price) > 0;
                boolean noUnclaimedDiscount = Boolean.TRUE.equals(day.onPromotion()) || day.priceReducedSince() != null
                        || price == null || regular == null || regular.compareTo(price) == 0;
                boolean claimNotInTheFuture = day.priceReducedSince() == null
                        || !day.priceReducedSince().isAfter(day.date());
                if (!(wholeCents && regularNotBelowPrice && promotionIsCheaper && noUnclaimedDiscount
                        && claimNotInTheFuture)) {
                    impossible.add(slug + " " + day);
                }
            }
        }

        assertThat(impossible).isEmpty();
    }

    @Test
    void theSeedProductsShowPastPromotionsAndUnavailableDaysWhicheverDayTheAppStarts() throws IOException {
        Set<String> slugs = seedSlugs();
        for (LocalDate today : START_DATES.stream().filter(date -> date.getDayOfMonth() % 5 == 1).toList()) {
            LocalDate weekAgo = today.minusDays(7);
            long promoted = slugs.stream()
                    .filter(slug -> DevPriceHistory.of(slug, today).stream()
                            .anyMatch(day -> day.date().isBefore(weekAgo) && Boolean.TRUE.equals(day.onPromotion())))
                    .count();
            long unavailable = slugs.stream()
                    .filter(slug -> DevPriceHistory.of(slug, today).stream()
                            .anyMatch(day -> day.date().isBefore(weekAgo) && day.price() == null))
                    .count();

            assertThat(promoted).as("promoted on %s", today).isGreaterThan(1);
            assertThat(unavailable).as("unavailable on %s", today).isGreaterThan(1);
        }
    }

    static Set<String> seedSlugs() throws IOException {
        String yaml = new ClassPathResource("seed/products.yaml").getContentAsString(StandardCharsets.UTF_8);
        Set<String> slugs = Pattern.compile("(?m)^\\s*- slug:\\s*([a-z0-9-]+)\\s*$").matcher(yaml).results()
                .map(match -> match.group(1))
                .collect(Collectors.toSet());
        assertThat(slugs).containsAll(EXAMPLES.keySet());
        return slugs;
    }

    private static BadgeResult badgeOf(String slug) {
        return badgeOf(slug, TODAY);
    }

    private static BadgeResult badgeOf(String slug, LocalDate today) {
        List<PricePoint> pricePoints = DevPriceHistory.of(slug, today).stream()
                .map(day -> new PricePoint(day.date(), day.price(), day.regularPrice(), day.onPromotion(),
                        day.priceReducedSince()))
                .toList();
        Clock clock = Clock.fixed(today.atTime(12, 0).atZone(VIENNA).toInstant(), VIENNA);
        return BadgeEvaluator.evaluate(pricePoints, THRESHOLDS, clock);
    }
}
