package com.antdevrealm.pricer_backend.api.service;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.api.dto.BadgeDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDto;
import com.antdevrealm.pricer_backend.api.dto.StorePriceDto;
import com.antdevrealm.pricer_backend.badge.enums.BadgeType;
import com.antdevrealm.pricer_backend.catalog.enums.UnitType;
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
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
@Transactional
class ProductListServiceTest {

    // 23:30 UTC on the 24th is already the 25th in Vienna.
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-24T23:30:00Z"), ZoneId.of("Europe/Vienna"));
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 25);

    @Autowired
    ProductRepository productRepo;
    @Autowired
    PriceObservationRepository priceObservationRepo;
    @Autowired
    BadgeProperties badgeProperties;
    @Autowired
    EntityManagerFactory entityManagerFactory;
    @Autowired
    JdbcTemplate jdbc;

    ProductListService productListService;
    UUID category;
    UUID spar;
    UUID sparDefaultOutlet;

    @BeforeEach
    void setUp() {
        productListService = new ProductListService(productRepo, priceObservationRepo, badgeProperties, CLOCK);
        category = id("INSERT INTO category (slug) VALUES ('milch') RETURNING id");
        spar = retailer("spar", "SPAR");
        sparDefaultOutlet = outlet(spar, "8999", true);
    }

    @Test
    void withoutProductsTheListIsEmpty() {
        assertThat(productListService.findAll()).isEmpty();
    }

    @Test
    void aProductCarriesItsOwnFieldsAndItsStorePrice() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observe(butter, sparDefaultOutlet, 0, "1.70");

        assertThat(productListService.findAll()).containsExactly(new ProductDto("butter", "Butter", "milch",
                UnitType.WEIGHT, List.of(new StorePriceDto("spar", "SPAR", "https://example.org/butter",
                new BigDecimal("1.70"), TODAY, new BadgeDto(BadgeType.STILL_LEARNING, null, null)))));
    }

    @Test
    void productsAreOrderedBySlugAndEachAppearsOnceWithAllItsStores() {
        UUID billa = retailer("billa", "BILLA");
        UUID billaOutlet = outlet(billa, "online", true);
        UUID milk = product("vollmilch", "Vollmilch");
        observe(listing(milk, spar, "https://example.org/s"), sparDefaultOutlet, 0, "1.19");
        observe(listing(milk, billa, "https://example.org/b"), billaOutlet, 0, "1.29");
        listing(product("butter", "Butter"), spar, "https://example.org/butter");

        List<ProductDto> productDtos = productListService.findAll();

        assertThat(productDtos).extracting(ProductDto::slug).containsExactly("butter", "vollmilch");
        assertThat(productDtos.getLast().stores()).extracting(StorePriceDto::retailerCode).containsExactly("billa", "spar");
        assertThat(productDtos.getLast().stores()).extracting(StorePriceDto::price)
                .containsExactly(new BigDecimal("1.29"), new BigDecimal("1.19"));
    }

    @Test
    void aProductNoRetailerSellsHasNoStores() {
        product("butter", "Butter");

        assertThat(productListService.findAll()).singleElement()
                .satisfies(productDto -> assertThat(productDto.stores()).isEmpty());
    }

    @Test
    void onlyTheDefaultOutletCounts() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observe(butter, sparDefaultOutlet, 1, "1.70");
        observe(butter, outlet(spar, "6402", false), 0, "0.99");

        StorePriceDto storePriceDto = onlyStore();

        assertThat(storePriceDto.price()).isEqualByComparingTo("1.70");
        assertThat(storePriceDto.observedOn()).isEqualTo(TODAY.minusDays(1));
    }

    @Test
    void anUnavailableDayHidesTheEarlierPrice() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observeDays(butter, 1, 20, "1.70");
        observe(butter, sparDefaultOutlet, 0, null);

        assertThat(onlyStore()).extracting(StorePriceDto::price, StorePriceDto::observedOn, StorePriceDto::badge)
                .containsExactly(null, TODAY, new BadgeDto(BadgeType.NO_CURRENT_PRICE, null, null));
    }

    @Test
    void aPriceOlderThanThreeDaysIsShownWithoutAJudgment() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observeDays(butter, 4, 20, "1.70");

        assertThat(onlyStore()).extracting(StorePriceDto::price, StorePriceDto::observedOn, StorePriceDto::badge)
                .containsExactly(new BigDecimal("1.70"), TODAY.minusDays(4),
                        new BadgeDto(BadgeType.NO_CURRENT_PRICE, null, null));
    }

    @Test
    void aPriceThreeDaysOldIsStillJudged() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observeDays(butter, 3, 20, "1.70");

        assertThat(onlyStore().badge().type()).isEqualTo(BadgeType.NORMAL);
    }

    @Test
    void theWindowHoldsNinetyDaysAndNoFutureOnes() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observe(butter, sparDefaultOutlet, -1, "9.99");
        observe(butter, sparDefaultOutlet, 90, "8.88");

        assertThat(onlyStore()).extracting(StorePriceDto::price, StorePriceDto::observedOn).containsExactly(null, null);

        observe(butter, sparDefaultOutlet, 89, "1.70");

        assertThat(onlyStore().observedOn()).isEqualTo(TODAY.minusDays(89));
    }

    @Test
    void theJudgmentComesFromTheListingsOwnHistory() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observeDays(butter, 1, 15, "2.00");
        observe(butter, sparDefaultOutlet, 0, "1.50");
        UUID milk = listing(product("vollmilch", "Vollmilch"), spar, "https://example.org/milk");
        observeDays(milk, 0, 15, "1.19");

        assertThat(productListService.findAll()).extracting(productDto -> productDto.stores().getFirst().badge())
                .containsExactly(new BadgeDto(BadgeType.LOWEST_SEEN, new BigDecimal("2.00"), new BigDecimal("25.0")),
                        new BadgeDto(BadgeType.NORMAL, new BigDecimal("1.19"), new BigDecimal("0.0")));
    }

    @Test
    void promotionsReachTheJudgment() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observeDays(butter, 10, 13, "2.00");
        for (int daysAgo = 0; daysAgo < 10; daysAgo++) {
            jdbc.update("INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, "
                            + "price, regular_price, on_promotion) VALUES (?, ?, ?, now(), 'OK', 1.00, 2.00, true)",
                    butter, sparDefaultOutlet, TODAY.minusDays(daysAgo));
        }


        assertThat(onlyStore().badge().type()).isEqualTo(BadgeType.STILL_LEARNING);
    }

    @Test
    void aUsualPriceBetweenTwoCentsIsRoundedUp() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observeDays(butter, 0, 10, "2.00");
        observeDays(butter, 10, 10, "1.99");

        assertThat(onlyStore().badge().usualPrice()).isEqualTo(new BigDecimal("2.00"));
    }

    @Test
    void fiftyProductsTakeTheSameTwoStatementsAsOne() {
        observe(listing(product("p-0", "P"), spar, "https://example.org/0"), sparDefaultOutlet, 0, "1.00");
        assertThat(statementsOfOneCall()).isEqualTo(2);

        for (int number = 1; number < 50; number++) {
            observe(listing(product("p-" + number, "P"), spar, "https://example.org/" + number), sparDefaultOutlet, 0,
                    "1.00");
        }
        assertThat(statementsOfOneCall()).isEqualTo(2);
    }

    private long statementsOfOneCall() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            productListService.findAll();
            assertThat(statistics.getEntityLoadCount()).isZero();
            return statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    private StorePriceDto onlyStore() {
        return productListService.findAll().getFirst().stores().getFirst();
    }

    private void observeDays(UUID listing, int newestDaysAgo, int days, String price) {
        for (int i = 0; i < days; i++) {
            observe(listing, sparDefaultOutlet, newestDaysAgo + i, price);
        }
    }

    private void observe(UUID listing, UUID outlet, int daysAgo, String price) {
        jdbc.update("INSERT INTO price_observation (retailer_product_id, outlet_id, observed_on, fetched_at, status, price) "
                        + "VALUES (?, ?, ?, now(), ?, ?)", listing, outlet, TODAY.minusDays(daysAgo),
                price == null ? "UNAVAILABLE" : "OK", price == null ? null : new BigDecimal(price));
    }

    private UUID retailer(String code, String name) {
        return id("INSERT INTO retailer (code, name, website_url) VALUES (?, ?, 'https://example.org') RETURNING id",
                code, name);
    }

    private UUID outlet(UUID retailer, String externalCode, boolean isDefault) {
        return id("INSERT INTO outlet (retailer_id, external_code, name, is_default) VALUES (?, ?, 'Outlet', ?) RETURNING id",
                retailer, externalCode, isDefault);
    }

    private UUID product(String slug, String name) {
        return id("INSERT INTO product (slug, name, category_id, unit_type) VALUES (?, ?, ?, 'WEIGHT') RETURNING id",
                slug, name, category);
    }

    private UUID listing(UUID product, UUID retailer, String url) {
        return id("INSERT INTO retailer_product (retailer_id, product_id, external_id, url) VALUES (?, ?, ?, ?) RETURNING id",
                retailer, product, url, url);
    }

    private UUID id(String sql, Object... args) {
        return jdbc.queryForObject(sql, UUID.class, args);
    }
}
