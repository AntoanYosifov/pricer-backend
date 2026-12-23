package com.antdevrealm.pricer_backend.ingestion.devhistory;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Invents a price history that ends today. A few products each show one badge state, the others stay around their
 * usual price. The slug decides everything, so the same day always gives the same prices.
 */
final class DevPriceHistory {

    static final int DAYS = 90;

    static final String LOWEST_SEEN = "butter";
    static final String GOOD_PRICE = "vollmilch";
    static final String HIGHER_THAN_USUAL = "kaffee-gemahlen";
    static final String STILL_LEARNING = "tomaten";
    static final String NO_CURRENT_PRICE = "huehnerfilet";
    /** Raised for two weeks, then "reduced" to the old price: the store claims a discount that isn't one. */
    static final String RAISED_THEN_REDUCED = "olivenoel";

    private static final int DAYS_WHILE_LEARNING = 6;

    private DevPriceHistory() {
    }

    static List<DevPrice> of(String slug, LocalDate today) {
        int days = slug.equals(STILL_LEARNING) ? DAYS_WHILE_LEARNING : DAYS;
        int usualCents = 79 + Math.floorMod(slug.hashCode(), 60) * 10;
        return IntStream.range(0, days)
                .mapToObj(daysAgo -> priceOn(slug, usualCents, today, daysAgo))
                .toList();
    }

    private static DevPrice priceOn(String slug, int usualCents, LocalDate today, int daysAgo) {
        LocalDate date = today.minusDays(daysAgo);
        DevPrice usualDevPrice = regular(date, usualCents);
        return switch (slug) {
            case LOWEST_SEEN -> daysAgo < 3 ? promotion(date, percentOf(usualCents, 80), usualCents) : usualDevPrice;
            case GOOD_PRICE -> {
                if (daysAgo < 3) {
                    yield regular(date, percentOf(usualCents, 85));
                }
                yield isBetween(daysAgo, 40, 46)
                        ? promotion(date, percentOf(usualCents, 75), usualCents) : usualDevPrice;
            }
            case HIGHER_THAN_USUAL -> daysAgo < 10 ? regular(date, percentOf(usualCents, 120)) : usualDevPrice;
            case STILL_LEARNING -> usualDevPrice;
            case NO_CURRENT_PRICE -> daysAgo < 2 ? unavailable(date) : usualDevPrice;
            case RAISED_THEN_REDUCED -> {
                int raisedCents = percentOf(usualCents, 130);
                if (daysAgo < 4) {
                    yield new DevPrice(date, euros(usualCents), euros(raisedCents), true, today.minusDays(3));
                }
                yield daysAgo < 18 ? regular(date, raisedCents) : usualDevPrice;
            }
            default -> ordinaryPriceOn(slug, usualCents, date, daysAgo);
        };
    }

    private static DevPrice ordinaryPriceOn(String slug, int usualCents, LocalDate date, int daysAgo) {
        return switch (Math.floorMod(slug.hashCode(), 4)) {
            case 0 -> regular(date, daysAgo < 45 ? percentOf(usualCents, 104) : usualCents);
            case 1 -> isBetween(daysAgo, 24, 30)
                    ? promotion(date, percentOf(usualCents, 80), usualCents) : regular(date, usualCents);
            case 2 -> isBetween(daysAgo, 50, 51) ? unavailable(date) : regular(date, usualCents);
            default -> regular(date, usualCents);
        };
    }

    private static DevPrice regular(LocalDate date, int cents) {
        return new DevPrice(date, euros(cents), euros(cents), false, null);
    }

    private static DevPrice promotion(LocalDate date, int cents, int regularCents) {
        return new DevPrice(date, euros(cents), euros(regularCents), true, null);
    }

    private static DevPrice unavailable(LocalDate date) {
        return new DevPrice(date, null, null, false, null);
    }

    private static boolean isBetween(int daysAgo, int newest, int oldest) {
        return daysAgo >= newest && daysAgo <= oldest;
    }

    private static int percentOf(int cents, int percent) {
        return (cents * percent + 50) / 100;
    }

    private static BigDecimal euros(int cents) {
        return BigDecimal.valueOf(cents, 2);
    }
}
