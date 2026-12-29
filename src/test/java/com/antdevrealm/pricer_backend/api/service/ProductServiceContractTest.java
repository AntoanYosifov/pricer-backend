package com.antdevrealm.pricer_backend.api.service;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.api.dto.BadgeDto;
import com.antdevrealm.pricer_backend.api.dto.DailyPriceDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDetailsDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDto;
import com.antdevrealm.pricer_backend.api.dto.StoreDetailsDto;
import com.antdevrealm.pricer_backend.api.dto.StorePriceDto;
import com.antdevrealm.pricer_backend.badge.enums.BadgeType;
import com.antdevrealm.pricer_backend.catalog.repository.ProductRepository;
import com.antdevrealm.pricer_backend.price.repository.PriceObservationRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** Written from the acceptance criteria of issues #53, #55 and #56. Extends ProductServiceTest, does not repeat it. */
@IntegrationTest
@Transactional
class ProductServiceContractTest {

    @Autowired
    EntityManagerFactory entityManagerFactory;

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-25T09:00:00Z"), ZoneId.of("Europe/Vienna"));
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 25);
    private static final BadgeDto NO_CURRENT_PRICE = new BadgeDto(BadgeType.NO_CURRENT_PRICE, null, null);
    private static final BadgeProperties AGREED = new BadgeProperties(90, 14, new BigDecimal("10"), 3);

    @Autowired
    ProductRepository productRepo;
    @Autowired
    PriceObservationRepository priceObservationRepo;
    @Autowired
    JdbcTemplate jdbc;

    UUID category;
    UUID spar;
    UUID sparOutlet;
    UUID butter;

    @BeforeEach
    void setUp() {
        category = id("INSERT INTO category (slug) VALUES ('dairy') RETURNING id");
        spar = retailer("spar");
        sparOutlet = outlet(spar, "8999", true);
    }

    @Test
    void productsAreOrderedBySlugNotByNameOrInsertionOrder() {
        product("cc", "Alpha");
        product("aa", "Zulu");
        product("dd", "Alpha");
        product("bb", "Mike");

        assertThat(findAll(AGREED)).extracting(ProductDto::slug).containsExactly("aa", "bb", "cc", "dd");
    }

    @Test
    void aStoreThatWasNeverObservedIsListedWithoutAPrice() {
        butterListing();

        assertThat(onlyStore(AGREED))
                .extracting(StorePriceDto::retailerCode, StorePriceDto::price, StorePriceDto::observedOn,
                        StorePriceDto::badge)
                .containsExactly("spar", null, null, NO_CURRENT_PRICE);
    }

    @Test
    void aStoreWhoseRetailerHasNoDefaultOutletIsStillListed() {
        UUID billa = retailer("billa");
        UUID billaOutlet = outlet(billa, "shop", false);
        observe(listing(product("butter", "Butter"), billa, "b"), billaOutlet, 0, "1.00");

        assertThat(onlyStore(AGREED))
                .extracting(StorePriceDto::retailerCode, StorePriceDto::price, StorePriceDto::observedOn,
                        StorePriceDto::badge)
                .containsExactly("billa", null, null, NO_CURRENT_PRICE);
    }

    @Test
    void aPriceAtAnotherRetailersDefaultOutletIsNotTheStoresPrice() {
        UUID billaOutlet = outlet(retailer("billa"), "online", true);
        butterListing();
        observe(butter, sparOutlet, 1, "1.70");
        observe(butter, billaOutlet, 0, "0.50");

        assertThat(onlyStore(AGREED)).extracting(StorePriceDto::price, StorePriceDto::observedOn)
                .containsExactly(new BigDecimal("1.70"), TODAY.minusDays(1));
    }

    @Test
    void aFutureRowDoesNotReplaceTodaysPrice() {
        butterListing();
        observe(butter, sparOutlet, 0, "1.70");
        observe(butter, sparOutlet, -1, "9.99");
        observe(butter, sparOutlet, -30, null);

        assertThat(onlyStore(AGREED)).extracting(StorePriceDto::price, StorePriceDto::observedOn)
                .containsExactly(new BigDecimal("1.70"), TODAY);
    }

    @Test
    void anOldUnavailableDayKeepsItsDateAndShowsNoEarlierPrice() {
        butterListing();
        observeDays(butter, 11, 20, "1.70");
        observe(butter, sparOutlet, 10, null);

        assertThat(onlyStore(AGREED))
                .extracting(StorePriceDto::price, StorePriceDto::observedOn, StorePriceDto::badge)
                .containsExactly(null, TODAY.minusDays(10), NO_CURRENT_PRICE);
    }

    @Test
    void aPriceAfterAnUnavailableDayIsShownAndGapsAreNotCountedAsZero() {
        butterListing();
        observeDays(butter, 2, 14, "2.00");
        observe(butter, sparOutlet, 1, null);
        observe(butter, sparOutlet, 0, "2.00");

        assertThat(onlyStore(AGREED))
                .extracting(StorePriceDto::price, StorePriceDto::observedOn, StorePriceDto::badge)
                .containsExactly(new BigDecimal("2.00"), TODAY,
                        new BadgeDto(BadgeType.NORMAL, new BigDecimal("2.00"), new BigDecimal("0.0")));
    }

    @Test
    void aPriceOfZeroIsShownButNotJudged() {
        butterListing();
        observe(butter, sparOutlet, 0, "0.00");

        assertThat(onlyStore(AGREED)).extracting(StorePriceDto::price, StorePriceDto::badge)
                .containsExactly(new BigDecimal("0.00"), NO_CURRENT_PRICE);
    }

    @Test
    void historyOlderThanTheWindowDoesNotMoveTheUsualPrice() {
        butterListing();
        observeDays(butter, 90, 40, "5.00");
        observeDays(butter, 0, 14, "1.00");

        assertThat(onlyStore(AGREED).badge())
                .isEqualTo(new BadgeDto(BadgeType.NORMAL, new BigDecimal("1.00"), new BigDecimal("0.0")));
    }

    @Test
    void daysOutsideTheWindowDoNotCountTowardsTheMinimum() {
        butterListing();
        observeDays(butter, 90, 40, "1.00");
        observeDays(butter, 0, 13, "1.00");

        assertThat(onlyStore(AGREED).badge()).isEqualTo(new BadgeDto(BadgeType.STILL_LEARNING, null, null));
    }

    @Test
    void theNinetiethDayCountsTowardsTheMinimum() {
        butterListing();
        observeDays(butter, 0, 13, "1.00");
        observe(butter, sparOutlet, 89, "1.00");

        assertThat(onlyStore(AGREED).badge().type()).isEqualTo(BadgeType.NORMAL);
    }

    @Test
    void theWindowIsTheConfiguredOne() {
        butterListing();
        observe(butter, sparOutlet, 30, "1.00");

        assertThat(onlyStore(new BadgeProperties(31, 14, BigDecimal.TEN, 3)).observedOn())
                .isEqualTo(TODAY.minusDays(30));
        assertThat(onlyStore(new BadgeProperties(30, 14, BigDecimal.TEN, 3)).observedOn()).isNull();
    }

    @Test
    void theMinimumDaysAreTheConfiguredOnes() {
        butterListing();
        observeDays(butter, 0, 5, "1.00");

        assertThat(onlyStore(new BadgeProperties(90, 5, BigDecimal.TEN, 3)).badge().type())
                .isEqualTo(BadgeType.NORMAL);
        assertThat(onlyStore(new BadgeProperties(90, 6, BigDecimal.TEN, 3)).badge().type())
                .isEqualTo(BadgeType.STILL_LEARNING);
    }

    @Test
    void theBandIsTheConfiguredOne() {
        butterListing();
        observeDays(butter, 1, 14, "2.00");
        observe(butter, sparOutlet, 0, "2.50");

        assertThat(onlyStore(AGREED).badge())
                .isEqualTo(new BadgeDto(BadgeType.HIGHER_THAN_USUAL, new BigDecimal("2.00"), new BigDecimal("-25.0")));
        assertThat(onlyStore(new BadgeProperties(90, 14, new BigDecimal("30"), 3)).badge().type())
                .isEqualTo(BadgeType.NORMAL);
    }

    @Test
    void theMaximumAgeIsTheConfiguredOne() {
        butterListing();
        observeDays(butter, 2, 14, "1.00");

        assertThat(onlyStore(new BadgeProperties(90, 14, BigDecimal.TEN, 2)).badge().type())
                .isEqualTo(BadgeType.NORMAL);
        assertThat(onlyStore(new BadgeProperties(90, 14, BigDecimal.TEN, 1)))
                .extracting(StorePriceDto::price, StorePriceDto::observedOn, StorePriceDto::badge)
                .containsExactly(new BigDecimal("1.00"), TODAY.minusDays(2), NO_CURRENT_PRICE);
    }

    @Test
    void theBadgeFollowsTheStoredHistoryOfEachRequestAndIsNotSaved() {
        butterListing();
        observeDays(butter, 1, 14, "2.00");
        observe(butter, sparOutlet, 0, "2.00");
        List<Map<String, Object>> columnsBefore = badgeColumns();
        assertThat(onlyStore(AGREED).badge().type()).isEqualTo(BadgeType.NORMAL);

        jdbc.update("UPDATE price_observation SET price = 1.00 WHERE observed_on = ?", TODAY);

        assertThat(onlyStore(AGREED).badge().type()).isEqualTo(BadgeType.LOWEST_SEEN);
        assertThat(columnsBefore).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_observation", Integer.class)).isEqualTo(15);
    }

    @Test
    void theHistoryNeverTakesAPriceFromAnotherRetailersDefaultOutlet() {
        UUID billaOutlet = outlet(retailer("billa"), "online", true);
        butterListing();
        observe(butter, sparOutlet, 1, "1.70");
        observe(butter, billaOutlet, 0, "0.50");
        observe(butter, billaOutlet, 2, "0.60");

        assertThat(onlyDetailsStore(AGREED).history())
                .containsExactly(new DailyPriceDto(TODAY.minusDays(1), new BigDecimal("1.70"), null));
    }

    @Test
    void aStoreWhoseRetailerHasNoDefaultOutletHasAnEmptyHistory() {
        UUID billa = retailer("billa");
        UUID billaOutlet = outlet(billa, "shop", false);
        observe(listing(product("butter", "Butter"), billa, "b"), billaOutlet, 0, "1.00");

        assertThat(onlyDetailsStore(AGREED))
                .extracting(StoreDetailsDto::retailerCode, StoreDetailsDto::price, StoreDetailsDto::history)
                .containsExactly("billa", null, List.of());
    }

    @Test
    void twoListingsOfOneRetailerKeepTheirOwnHistoryAndTheOrderOfTheList() {
        UUID product = product("butter", "Butter");
        UUID second = listing(product, spar, "2");
        UUID first = listing(product, spar, "1");
        jdbc.update("UPDATE retailer_product SET url = 'https://example.org/' || external_id");
        observe(second, sparOutlet, 0, "2.22");
        observe(first, sparOutlet, 1, "1.11");

        ProductDetailsDto details = details(AGREED);

        assertThat(details.stores())
                .extracting(StoreDetailsDto::url, StoreDetailsDto::history)
                .containsExactlyInAnyOrder(
                        tuple("https://example.org/1",
                                List.of(new DailyPriceDto(TODAY.minusDays(1), new BigDecimal("1.11"), null))),
                        tuple("https://example.org/2",
                                List.of(new DailyPriceDto(TODAY, new BigDecimal("2.22"), null))));
        assertThat(details.stores()).extracting(StoreDetailsDto::url)
                .containsExactlyElementsOf(findAll(AGREED).getFirst().stores().stream().map(StorePriceDto::url).toList());
    }

    @Test
    void interleavedAndRewrittenRowsStillGiveEachStoreItsOwnDaysOldestFirst() {
        UUID product = product("butter", "Butter");
        UUID billa = retailer("billa");
        UUID billaOutlet = outlet(billa, "online", true);
        UUID hofer = retailer("hofer");
        UUID hoferOutlet = outlet(hofer, "online", true);
        UUID atSpar = listing(product, spar, "s");
        UUID atBilla = listing(product, billa, "b");
        UUID atHofer = listing(product, hofer, "h");
        observe(atSpar, sparOutlet, 3, "1.03");
        observe(atBilla, billaOutlet, 0, "2.00");
        observe(atHofer, hoferOutlet, 7, "3.07");
        observe(atSpar, sparOutlet, 9, "1.09");
        observe(atBilla, billaOutlet, 8, "2.08");
        observe(atSpar, sparOutlet, 0, "1.00");
        observe(atHofer, hoferOutlet, 1, "3.01");
        observe(atSpar, sparOutlet, 5, "1.05");
        jdbc.update("UPDATE price_observation SET price = 1.55 WHERE price = 1.05");

        assertThat(details(AGREED).stores())
                .extracting(StoreDetailsDto::retailerCode,
                        store -> store.history().stream().map(day -> day.observedOn() + "=" + day.price()).toList())
                .containsExactly(
                        tuple("billa", List.of("2026-12-17=2.08", "2026-12-25=2.00")),
                        tuple("hofer", List.of("2026-12-18=3.07", "2026-12-24=3.01")),
                        tuple("spar",
                                List.of("2026-12-16=1.09", "2026-12-20=1.55", "2026-12-22=1.03", "2026-12-25=1.00")));
    }

    @Test
    void aZeroPriceInTheHistoryIsAPriceNotAGap() {
        butterListing();
        observe(butter, sparOutlet, 1, "0.00");
        observe(butter, sparOutlet, 0, null);

        assertThat(onlyDetailsStore(AGREED).history()).containsExactly(
                new DailyPriceDto(TODAY.minusDays(1), new BigDecimal("0.00"), null),
                new DailyPriceDto(TODAY, null, null));
    }

    @Test
    void onPromotionIsNeverDerivedFromTheOtherPromotionFactsOrTheRegularPrice() {
        butterListing();
        observeWithEveryOtherPromotionFact(2, true, false);
        observeWithEveryOtherPromotionFact(1, null, true);
        observeWithEveryOtherPromotionFact(0, false, true);

        assertThat(onlyDetailsStore(AGREED).history()).extracting(DailyPriceDto::onPromotion)
                .containsExactly(true, null, false);
    }

    @Test
    void unavailableDaysObeyTheSameWindowAsPrices() {
        butterListing();
        observe(butter, sparOutlet, -1, null);
        observe(butter, sparOutlet, 89, null);
        observe(butter, sparOutlet, 90, null);

        assertThat(onlyDetailsStore(AGREED).history())
                .containsExactly(new DailyPriceDto(TODAY.minusDays(89), null, null));
    }

    @Test
    void theHistoryCoversTheSameConfiguredWindowAsTheBadge() {
        butterListing();
        observeDays(butter, 0, 30, "1.00");
        observeDays(butter, 30, 40, "2.00");

        StoreDetailsDto store = onlyDetailsStore(new BadgeProperties(30, 14, BigDecimal.TEN, 3));

        assertThat(store.history()).hasSize(30).first().extracting(DailyPriceDto::observedOn)
                .isEqualTo(TODAY.minusDays(29));
        assertThat(store.badge()).isEqualTo(new BadgeDto(BadgeType.NORMAL, new BigDecimal("1.00"), new BigDecimal("0.0")));
    }

    @Test
    void anUnknownSlugTakesAtMostTwoStatements() {
        butterListing();
        observe(butter, sparOutlet, 0, "1.00");

        assertThat(statementsOf(() -> assertThat(service(AGREED).findBySlug("margarine")).isEmpty()))
                .isBetween(1L, 2L);
    }

    @Test
    void aProductNoRetailerSellsTakesAtMostTwoStatements() {
        product("butter", "Butter");

        assertThat(statementsOf(() -> assertThat(details(AGREED).stores()).isEmpty())).isBetween(1L, 2L);
    }

    @Test
    void theDetailsFetchNoRowsOfOtherProducts() {
        butterListing();
        observe(butter, sparOutlet, 0, "1.00");
        observe(butter, sparOutlet, 1, "1.00");
        for (int number = 0; number < 5; number++) {
            observeDays(listing(product("butter-" + number, "Other"), spar, "other-" + number), 0, 10, "1.00");
        }

        // one listing row and two price rows belong to butter
        assertThat(rowsReadBy(() -> details(AGREED))).isEqualTo(3);
    }

    @Test
    void onlyThePricesOfTheProductsOnALaterFilteredPageAreRead() {
        observeDays(listing(product("a-milk", "Milk"), spar, "a"), 0, 30, "1.00");
        observeDays(listing(product("b-milk", "Milk"), spar, "b"), 0, 7, "1.00");
        observeDays(listing(product("c-milk", "Milk"), spar, "c"), 0, 40, "1.00");
        observeDays(listing(product("b-bread", "Bread"), spar, "bread"), 0, 50, "1.00");

        assertThat(priceRowsReadBy(() -> service(AGREED).findPage("milk", "dairy", 1, 1))).isEqualTo(7);
        assertThat(priceRowsReadBy(() -> service(AGREED).findPage("milk", "dairy", 3, 1))).isZero();
        assertThat(priceRowsReadBy(() -> service(AGREED).findPage("kaviar", "", 0, 20))).isZero();
    }

    @Test
    void theSearchIgnoresTheCaseOfGermanLettersWhicheverSideIsUpper() {
        product("a", "ÄPFEL AUS ÖSTERREICH ÜBER ALLES");
        product("b", "GROẞE EIER");
        product("c", "Süßrahmbutter");

        assertThat(searchSlugs("äpfel")).containsExactly("a");
        assertThat(searchSlugs("österreich")).containsExactly("a");
        assertThat(searchSlugs("über")).containsExactly("a");
        assertThat(searchSlugs("große")).containsExactly("b");
        assertThat(searchSlugs("SÜßRAHM")).containsExactly("c");
        assertThat(searchSlugs("SÜẞRAHM")).containsExactly("c");
    }

    @Test
    void theSearchIgnoresCaseWhateverTheDefaultLocaleOfTheMachineIs() {
        product("milch", "MILCH");
        product("oil", "Olive Oil");
        Locale before = Locale.getDefault();
        // Turkish lower-cases I to a dotless i, the classic way a case-blind search stops matching.
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        try {
            assertThat(searchSlugs("MILCH")).containsExactly("milch");
            assertThat(searchSlugs("milch")).containsExactly("milch");
            assertThat(searchSlugs("OIL")).containsExactly("oil");
        } finally {
            Locale.setDefault(before);
        }
    }

    private List<String> searchSlugs(String search) {
        return service(AGREED).findPage(search, "", 0, 20).products().stream().map(ProductDto::slug).toList();
    }

    private long priceRowsReadBy(Runnable call) {
        Statistics statistics = enabledStatistics();
        try {
            call.run();
            return Arrays.stream(statistics.getQueries())
                    .filter(query -> query.contains("PriceObservationEntity"))
                    .mapToLong(query -> statistics.getQueryStatistics(query).getExecutionRowCount())
                    .sum();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    private ProductService service(BadgeProperties badgeProperties) {
        return new ProductService(productRepo, priceObservationRepo, badgeProperties, CLOCK);
    }

    private ProductDetailsDto details(BadgeProperties badgeProperties) {
        return service(badgeProperties).findBySlug("butter").orElseThrow();
    }

    private StoreDetailsDto onlyDetailsStore(BadgeProperties badgeProperties) {
        List<StoreDetailsDto> stores = details(badgeProperties).stores();
        assertThat(stores).hasSize(1);
        return stores.getFirst();
    }

    private void observeWithEveryOtherPromotionFact(int daysAgo, Boolean onPromotion, boolean otherFacts) {
        jdbc.update("INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, "
                        + "price, regular_price, on_promotion, has_promotion_price, everyday_low_price, price_reduced, "
                        + "price_reduced_since, multibuy_discount, percentage_discount, app_voucher) "
                        + "VALUES (?, ?, ?, now(), 'OK', 1.00, 2.00, ?, ?, ?, ?, ?, ?, ?, ?)",
                butter, sparOutlet, TODAY.minusDays(daysAgo), onPromotion, otherFacts, otherFacts, otherFacts,
                TODAY.minusDays(20), otherFacts, otherFacts, otherFacts);
    }

    private long statementsOf(Runnable call) {
        Statistics statistics = enabledStatistics();
        try {
            call.run();
            assertThat(statistics.getEntityLoadCount()).isZero();
            return statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    private long rowsReadBy(Runnable call) {
        Statistics statistics = enabledStatistics();
        try {
            call.run();
            return Arrays.stream(statistics.getQueries())
                    .mapToLong(query -> statistics.getQueryStatistics(query).getExecutionRowCount())
                    .sum();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    private Statistics enabledStatistics() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        return statistics;
    }

    private List<Map<String, Object>> badgeColumns() {
        return jdbc.queryForList("SELECT table_name, column_name FROM information_schema.columns "
                + "WHERE table_schema = 'public' AND (column_name LIKE '%badge%' OR table_name LIKE '%badge%')");
    }

    private void butterListing() {
        butter = listing(product("butter", "Butter"), spar, "butter");
    }

    private List<ProductDto> findAll(BadgeProperties badgeProperties) {
        return new ProductService(productRepo, priceObservationRepo, badgeProperties, CLOCK).findPage("", "", 0, 100).products();
    }

    private StorePriceDto onlyStore(BadgeProperties badgeProperties) {
        List<ProductDto> productDtos = findAll(badgeProperties);
        assertThat(productDtos).hasSize(1);
        assertThat(productDtos.getFirst().stores()).hasSize(1);
        return productDtos.getFirst().stores().getFirst();
    }

    private void observeDays(UUID listing, int newestDaysAgo, int days, String price) {
        for (int i = 0; i < days; i++) {
            observe(listing, sparOutlet, newestDaysAgo + i, price);
        }
    }

    private void observe(UUID listing, UUID outlet, int daysAgo, String price) {
        jdbc.update("INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, price) "
                        + "VALUES (?, ?, ?, now(), ?, ?)", listing, outlet, TODAY.minusDays(daysAgo),
                price == null ? "UNAVAILABLE" : "OK", price == null ? null : new BigDecimal(price));
    }

    private UUID retailer(String code) {
        return id("INSERT INTO retailer (code, name, website_url) VALUES (?, ?, 'https://example.org') RETURNING id",
                code, code);
    }

    private UUID outlet(UUID retailer, String externalCode, boolean isDefault) {
        return id("INSERT INTO outlet (retailer_id, external_code, name, is_default) VALUES (?, ?, 'Outlet', ?) RETURNING id",
                retailer, externalCode, isDefault);
    }

    private UUID product(String slug, String name) {
        return id("INSERT INTO product (slug, name, category_id, unit_type) VALUES (?, ?, ?, 'WEIGHT') RETURNING id",
                slug, name, category);
    }

    private UUID listing(UUID product, UUID retailer, String externalId) {
        return id("INSERT INTO retailer_product (retailer_id, product_id, external_id, url) "
                + "VALUES (?, ?, ?, 'https://example.org/p') RETURNING id", retailer, product, externalId);
    }

    private UUID id(String sql, Object... args) {
        return jdbc.queryForObject(sql, UUID.class, args);
    }
}
