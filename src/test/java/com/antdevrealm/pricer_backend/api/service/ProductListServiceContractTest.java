package com.antdevrealm.pricer_backend.api.service;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.api.dto.BadgeDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDto;
import com.antdevrealm.pricer_backend.api.dto.StorePriceDto;
import com.antdevrealm.pricer_backend.badge.enums.BadgeType;
import com.antdevrealm.pricer_backend.catalog.repository.ProductRepository;
import com.antdevrealm.pricer_backend.price.repository.PriceObservationRepository;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Written from issue #53's acceptance criteria. Extends ProductListServiceTest, does not repeat it. */
@IntegrationTest
@Transactional
class ProductListServiceContractTest {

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
    void aPriceOfZeroIsAPriceNotAGap() {
        butterListing();
        observe(butter, sparOutlet, 0, "0.00");

        assertThat(onlyStore(AGREED).price()).isEqualTo(new BigDecimal("0.00"));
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

    private List<Map<String, Object>> badgeColumns() {
        return jdbc.queryForList("SELECT table_name, column_name FROM information_schema.columns "
                + "WHERE table_schema = 'public' AND (column_name LIKE '%badge%' OR table_name LIKE '%badge%')");
    }

    private void butterListing() {
        butter = listing(product("butter", "Butter"), spar, "butter");
    }

    private List<ProductDto> findAll(BadgeProperties badgeProperties) {
        return new ProductListService(productRepo, priceObservationRepo, badgeProperties, CLOCK).findAll();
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
