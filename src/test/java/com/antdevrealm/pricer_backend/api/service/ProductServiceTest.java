package com.antdevrealm.pricer_backend.api.service;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.api.dto.BadgeDto;
import com.antdevrealm.pricer_backend.api.dto.DailyPriceDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDetailsDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDto;
import com.antdevrealm.pricer_backend.api.dto.ProductPageDto;
import com.antdevrealm.pricer_backend.api.dto.StoreDetailsDto;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
@Transactional
class ProductServiceTest {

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

    ProductService productService;
    UUID category;
    UUID spar;
    UUID sparDefaultOutlet;

    @BeforeEach
    void setUp() {
        productService = new ProductService(productRepo, priceObservationRepo, badgeProperties, CLOCK);
        category = id("INSERT INTO category (slug) VALUES ('milch') RETURNING id");
        spar = retailer("spar", "SPAR");
        sparDefaultOutlet = outlet(spar, "8999", true);
    }

    @Test
    void withoutProductsTheListIsEmpty() {
        assertThat(allProducts()).isEmpty();
    }

    @Test
    void aProductCarriesItsOwnFieldsAndItsStorePrice() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observe(butter, sparDefaultOutlet, 0, "1.70");

        assertThat(allProducts()).containsExactly(new ProductDto("butter", "Butter", "milch",
                UnitType.WEIGHT, List.of(new StorePriceDto("spar", "SPAR", "https://example.org/butter",
                new BigDecimal("1.70"), null, TODAY, new BadgeDto(BadgeType.STILL_LEARNING, null, null)))));
    }

    @Test
    void theUnitPriceIsTheNewestOneTheStoreGave() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observeWithUnitPrice(butter, 1, "1.70", "6.8000", "1.000", "kg");
        observeWithUnitPrice(butter, 0, "1.39", "5.5550", "1.000", "kg");

        assertThat(onlyStore().unitPrice()).isEqualTo(new BigDecimal("5.56"));
        assertThat(productService.findBySlug("butter").orElseThrow().stores().getFirst().unitPrice())
                .isEqualTo(new BigDecimal("5.56"));
    }

    @Test
    void aUnitPriceForAnotherQuantityIsConvertedToOne() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observeWithUnitPrice(butter, 0, "1.39", "2.7800", "0.500", "kg");

        assertThat(onlyStore().unitPrice()).isEqualTo(new BigDecimal("5.56"));
    }

    @ParameterizedTest
    @CsvSource({"1.39, 0.5600, 1.000, l", "1.39, 0.5600, 1.000, ", "1.39, 0.5600, , kg", "1.39, , 1.000, kg",
            "1.39, 0.5600, 0.000, kg", ", 5.5600, 1.000, kg", "1.39, -5.5600, 1.000, kg", "1.39, 0.0000, 1.000, kg"})
    void aUnitPriceWeCannotCompareIsLeftOut(String price, String unitPrice, String quantity, String unit) {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observeWithUnitPrice(butter, 0, price, unitPrice, quantity, unit);

        assertThat(onlyStore().unitPrice()).isNull();
    }

    @ParameterizedTest
    @CsvSource({"WEIGHT, kg", "VOLUME, l", "PIECE, Stk."})
    void everyUnitTypeKnowsItsUnit(String unitType, String unit) {
        UUID product = product("product", "Product");
        jdbc.update("UPDATE product SET unit_type = ? WHERE id = ?", unitType, product);
        observeWithUnitPrice(listing(product, spar, "https://example.org/product"), 0, "1.39", "0.3300", "1.000", unit);

        assertThat(onlyStore().unitPrice()).isEqualTo(new BigDecimal("0.33"));
    }

    @Test
    void productsAreOrderedBySlugAndEachAppearsOnceWithAllItsStores() {
        UUID billa = retailer("billa", "BILLA");
        UUID billaOutlet = outlet(billa, "online", true);
        UUID milk = product("vollmilch", "Vollmilch");
        observe(listing(milk, spar, "https://example.org/s"), sparDefaultOutlet, 0, "1.19");
        observe(listing(milk, billa, "https://example.org/b"), billaOutlet, 0, "1.29");
        listing(product("butter", "Butter"), spar, "https://example.org/butter");

        List<ProductDto> productDtos = allProducts();

        assertThat(productDtos).extracting(ProductDto::slug).containsExactly("butter", "vollmilch");
        assertThat(productDtos.getLast().stores()).extracting(StorePriceDto::retailerCode).containsExactly("billa", "spar");
        assertThat(productDtos.getLast().stores()).extracting(StorePriceDto::price)
                .containsExactly(new BigDecimal("1.29"), new BigDecimal("1.19"));
    }

    @Test
    void aProductNoRetailerSellsHasNoStores() {
        product("butter", "Butter");

        assertThat(allProducts()).singleElement()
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
    void yesterdaysPromotionIsShownWithoutAJudgment() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observeDays(butter, 1, 20, "1.70");
        jdbc.update("UPDATE price_observation SET price = 1.00, on_promotion = true WHERE observed_on = ?",
                TODAY.minusDays(1));

        assertThat(onlyStore()).extracting(StorePriceDto::price, StorePriceDto::observedOn, StorePriceDto::badge)
                .containsExactly(new BigDecimal("1.00"), TODAY.minusDays(1),
                        new BadgeDto(BadgeType.NO_CURRENT_PRICE, null, null));
    }

    @Test
    void aMultibuyDayShowsThePriceOfASingleItem() {
        UUID milka = listing(product("milka", "Milka"), spar, "https://example.org/milka");
        observeDays(milka, 0, 20, "4.99");
        offerMultibuy(0, "2.49", "4.99");

        assertThat(onlyStore()).extracting(StorePriceDto::price, StorePriceDto::badge)
                .containsExactly(new BigDecimal("4.99"),
                        new BadgeDto(BadgeType.NORMAL, new BigDecimal("4.99"), new BigDecimal("0.0")));
        assertThat(historyOf("milka").getLast())
                .isEqualTo(new DailyPriceDto(TODAY, new BigDecimal("4.99"), true));
    }

    @Test
    void aMultibuyDayHidesTheUnitPriceOfTheOffer() {
        UUID milka = listing(product("milka", "Milka"), spar, "https://example.org/milka");
        observeWithUnitPrice(milka, 0, "4.99", "19.96", "1", "kg");
        assertThat(onlyStore().unitPrice()).isEqualTo(new BigDecimal("19.96"));

        jdbc.update("UPDATE price_observation SET source_unit_price = 9.96 WHERE observed_on = ?", TODAY);
        offerMultibuy(0, "2.49", "4.99");

        assertThat(onlyStore()).extracting(StorePriceDto::price, StorePriceDto::unitPrice)
                .containsExactly(new BigDecimal("4.99"), null);
    }

    @Test
    void pastMultibuyDaysDoNotLowerTheUsualPrice() {
        UUID milka = listing(product("milka", "Milka"), spar, "https://example.org/milka");
        observeDays(milka, 0, 36, "4.99");
        for (int daysAgo = 1; daysAgo <= 20; daysAgo++) {
            offerMultibuy(daysAgo, "2.49", "4.99");
        }

        assertThat(onlyStore().badge().type()).isEqualTo(BadgeType.NORMAL);
        assertThat(onlyStore().badge().usualPrice()).isEqualByComparingTo("4.99");
    }

    @Test
    void aMultibuyDayWithoutASinglePriceShowsNoPrice() {
        UUID milka = listing(product("milka", "Milka"), spar, "https://example.org/milka");
        observeDays(milka, 0, 20, "4.99");
        offerMultibuy(0, "2.49", null);

        assertThat(onlyStore().price()).isNull();
        assertThat(onlyStore().badge().type()).isEqualTo(BadgeType.NO_CURRENT_PRICE);
    }

    @Test
    void aPromotionForASingleItemKeepsItsPrice() {
        UUID nutella = listing(product("nutella", "Nutella"), spar, "https://example.org/nutella");
        observeDays(nutella, 0, 20, "6.59");
        jdbc.update("UPDATE price_observation SET price = 5.59, regular_price = 6.59, on_promotion = true, "
                + "multibuy_discount = false WHERE observed_on = ?", TODAY);

        assertThat(onlyStore().price()).isEqualByComparingTo("5.59");
        assertThat(historyOf("nutella").getLast().onPromotion()).isTrue();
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

        assertThat(allProducts()).extracting(productDto -> productDto.stores().getFirst().badge())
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
    void fiftyProductsTakeTheSameThreeStatementsAsOne() {
        observe(listing(product("p-0", "P"), spar, "https://example.org/0"), sparDefaultOutlet, 0, "1.00");
        assertThat(statementsOf(this::allProducts)).isEqualTo(3);

        for (int number = 1; number < 50; number++) {
            observe(listing(product("p-" + number, "P"), spar, "https://example.org/" + number), sparDefaultOutlet, 0,
                    "1.00");
        }
        assertThat(statementsOf(this::allProducts)).isEqualTo(3);
    }

    @Test
    void anUnknownSlugHasNoDetails() {
        product("butter", "Butter");

        assertThat(productService.findBySlug("butte")).isEmpty();
        assertThat(productService.findBySlug("BUTTER")).isEmpty();
    }

    @Test
    void theDetailsAreTheListEntryPlusTheHistory() {
        UUID billa = retailer("billa", "BILLA");
        UUID billaOutlet = outlet(billa, "online", true);
        UUID butter = product("butter", "Butter");
        UUID sparButter = listing(butter, spar, "https://example.org/s");
        observeDays(sparButter, 1, 15, "2.00");
        observe(sparButter, sparDefaultOutlet, 0, "1.50");
        observe(listing(butter, billa, "https://example.org/b"), billaOutlet, 0, "1.79");
        observe(listing(product("vollmilch", "Vollmilch"), spar, "https://example.org/m"), sparDefaultOutlet, 0, "1.19");

        ProductDetailsDto productDetailsDto = productService.findBySlug("butter").orElseThrow();

        assertThat(withoutHistory(productDetailsDto)).isEqualTo(allProducts().getFirst());
        assertThat(productDetailsDto.stores()).extracting(storeDetailsDto -> storeDetailsDto.history().size())
                .containsExactly(1, 16);
        assertThat(productDetailsDto.stores().getFirst().history())
                .containsExactly(new DailyPriceDto(TODAY, new BigDecimal("1.79"), null));
    }

    @Test
    void theHistoryIsOldestFirstAndKeepsItsGaps() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observe(butter, sparDefaultOutlet, 0, "1.60");
        observe(butter, sparDefaultOutlet, 1, null);
        observe(butter, sparDefaultOutlet, 4, "2.00");

        assertThat(historyOf("butter")).containsExactly(
                new DailyPriceDto(TODAY.minusDays(4), new BigDecimal("2.00"), null),
                new DailyPriceDto(TODAY.minusDays(1), null, null),
                new DailyPriceDto(TODAY, new BigDecimal("1.60"), null));
    }

    @Test
    void theHistoryTellsAPromotionFromNoPromotionAndFromUnknown() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observe(butter, sparDefaultOutlet, 0, "1.60");
        observe(butter, sparDefaultOutlet, 1, "1.60");
        observe(butter, sparDefaultOutlet, 2, "1.60");
        jdbc.update("UPDATE price_observation SET on_promotion = true WHERE observed_on = ?", TODAY.minusDays(2));
        jdbc.update("UPDATE price_observation SET on_promotion = false WHERE observed_on = ?", TODAY.minusDays(1));

        assertThat(historyOf("butter")).extracting(DailyPriceDto::onPromotion).containsExactly(true, false, null);
    }

    @Test
    void theHistoryHoldsTheBadgesNinetyDaysOfTheDefaultOutlet() {
        UUID butter = listing(product("butter", "Butter"), spar, "https://example.org/butter");
        observe(butter, sparDefaultOutlet, -1, "9.99");
        observe(butter, sparDefaultOutlet, 0, "1.60");
        observe(butter, sparDefaultOutlet, 89, "1.70");
        observe(butter, sparDefaultOutlet, 90, "8.88");
        observe(butter, outlet(spar, "6402", false), 5, "0.99");

        assertThat(historyOf("butter")).extracting(DailyPriceDto::observedOn)
                .containsExactly(TODAY.minusDays(89), TODAY);
    }

    @Test
    void aStoreWithoutObservationsHasAnEmptyHistory() {
        listing(product("butter", "Butter"), spar, "https://example.org/butter");

        assertThat(historyOf("butter")).isEmpty();
    }

    @Test
    void theDetailsOfAProductNoRetailerSellsHaveNoStores() {
        product("butter", "Butter");

        assertThat(productService.findBySlug("butter").orElseThrow().stores()).isEmpty();
    }

    @Test
    void theDetailsTakeTwoStatementsForAnyNumberOfStoresAndDays() {
        UUID butter = product("butter", "Butter");
        observe(listing(butter, spar, "https://example.org/0"), sparDefaultOutlet, 0, "1.00");
        assertThat(statementsOf(() -> productService.findBySlug("butter"))).isEqualTo(2);

        observeDays(listing(butter, spar, "https://example.org/1"), 0, 90, "1.00");
        observeDays(listing(butter, spar, "https://example.org/2"), 0, 90, "1.00");
        assertThat(statementsOf(() -> productService.findBySlug("butter"))).isEqualTo(2);
        assertThat(productService.findBySlug("butter").orElseThrow().stores())
                .extracting(storeDetailsDto -> storeDetailsDto.history().size()).containsExactly(1, 90, 90);
    }

    @Test
    void thePagesHoldEveryProductOnceWithTheTotals() {
        for (String slug : List.of("e", "c", "a", "d", "b")) {
            product(slug, "P");
        }

        assertThat(slugsOf(productService.findPage("", "", 0, 2))).containsExactly("a", "b");
        assertThat(slugsOf(productService.findPage("", "", 1, 2))).containsExactly("c", "d");
        assertThat(productService.findPage("", "", 2, 2)).satisfies(productPageDto -> {
            assertThat(slugsOf(productPageDto)).containsExactly("e");
            assertThat(productPageDto).extracting(ProductPageDto::page, ProductPageDto::size,
                    ProductPageDto::totalProducts, ProductPageDto::totalPages).containsExactly(2, 2, 5L, 3);
        });
    }

    @Test
    void aPagePastTheEndIsEmptyAndKeepsTheTotals() {
        product("butter", "Butter");

        assertThat(productService.findPage("", "", 1, 20))
                .isEqualTo(new ProductPageDto(List.of(), 1, 20, 1, 1));
        assertThat(productService.findPage("", "", Integer.MAX_VALUE, 100))
                .isEqualTo(new ProductPageDto(List.of(), Integer.MAX_VALUE, 100, 1, 1));
    }

    @Test
    void aProductWithSeveralStoresCountsOnceAndKeepsThemAll() {
        UUID billa = retailer("billa", "BILLA");
        UUID butter = product("butter", "Butter");
        listing(butter, spar, "https://example.org/s");
        listing(butter, billa, "https://example.org/b");
        product("milch", "Milch");

        ProductPageDto productPageDto = productService.findPage("", "", 0, 1);

        assertThat(productPageDto.products()).singleElement()
                .satisfies(productDto -> assertThat(productDto.stores()).hasSize(2));
        assertThat(productPageDto.totalProducts()).isEqualTo(2);
    }

    @Test
    void theSearchMatchesPartOfTheNameOrTheSlugInAnyCase() {
        product("olivenoel", "Olivenöl");
        product("oel-dose", "Fisch");
        product("butter", "Butter");

        assertThat(search("ÖL")).containsExactly("oel-dose", "olivenoel");
        assertThat(search("OEL")).containsExactly("oel-dose", "olivenoel");
        assertThat(search("  utt ")).containsExactly("butter");
        assertThat(search("   ")).hasSize(3);
        assertThat(search("kaviar")).isEmpty();
    }

    @Test
    void theSearchFindsASlugWithUpperCaseLetters() {
        product("BIO-EIER", "Zehnerpackung");

        assertThat(search("bio-ei")).containsExactly("BIO-EIER");
    }

    @Test
    void theSearchFindsTheProductsOfACategory() {
        UUID kaese = id("INSERT INTO category (slug) VALUES ('kaese') RETURNING id");
        id("INSERT INTO product (slug, name, category_id, unit_type) VALUES ('gouda', 'Gouda in Scheiben', ?, 'WEIGHT') "
                + "RETURNING id", kaese);
        product("butter", "Butter");

        for (String search : List.of("Käse", "KÄSE", "kaese", "käs")) {
            assertThat(search(search)).as(search).containsExactly("gouda");
        }
    }

    @Test
    void everyWordOfTheSearchMustMatchInAnyOrder() {
        product("vollmilch-haltbar", "Haltbare Vollmilch 3,5%");
        product("vollmilch", "Vollmilch");
        product("gouda-geschnitten", "Gouda in Scheiben");

        assertThat(search("vollmilch haltbar")).containsExactly("vollmilch-haltbar");
        assertThat(search("gouda  \t geschnitten")).containsExactly("gouda-geschnitten");
        assertThat(search("gouda\u00a0geschnitten")).as("no-break space").containsExactly("gouda-geschnitten");
        assertThat(search("\u2003")).as("only an em space").hasSameSizeAs(search(""));
        assertThat(search("gouda haltbar")).isEmpty();
    }

    @Test
    void wildcardsInTheSearchAreOrdinaryCharacters() {
        product("vollmilch", "Vollmilch 3,5% Fett");
        product("butter", "Butter");
        product("odd", "a_b\\c");

        assertThat(search("%")).containsExactly("vollmilch");
        assertThat(search("5% f")).containsExactly("vollmilch");
        assertThat(search("_")).containsExactly("odd");
        assertThat(search("\\")).containsExactly("odd");
    }

    @Test
    void theCategoryIsExactAndCombinesWithTheSearchBeforeThePageIsPicked() {
        product("a-milch", "Frische Milch");
        product("b-milch", "Frische Milch");
        product("c-saft", "Saft");
        category = id("INSERT INTO category (slug) VALUES ('milch-vegan') RETURNING id");
        product("a-hafermilch", "Frische Hafermilch");

        assertThat(slugsOf(productService.findPage("", "milch", 0, 20))).containsExactly("a-milch", "b-milch", "c-saft");
        assertThat(slugsOf(productService.findPage("", "mil", 0, 20))).isEmpty();
        assertThat(slugsOf(productService.findPage("", " ", 0, 20))).hasSize(4);
        ProductPageDto secondProductPageDto = productService.findPage("frisch", "milch", 1, 1);
        assertThat(slugsOf(secondProductPageDto)).containsExactly("b-milch");
        assertThat(secondProductPageDto.totalProducts()).isEqualTo(2);
    }

    @Test
    void onlyThePricesOfThePageAreRead() {
        observeDays(listing(product("a", "A"), spar, "https://example.org/a"), 0, 5, "1.00");
        observeDays(listing(product("b", "B"), spar, "https://example.org/b"), 0, 90, "1.00");

        assertThat(priceRowsReadBy(() -> productService.findPage("", "", 0, 1))).isEqualTo(5);
    }

    private List<ProductDto> allProducts() {
        return productService.findPage("", "", 0, 100).products();
    }

    @Test
    void aProductRemovedFromTheSeedIsNowhere() {
        listing(product("butter", "Butter"), spar, "butter");
        UUID gone = product("teebutter", "Teebutter");
        UUID goneListing = listing(gone, spar, "teebutter");
        observe(goneListing, sparDefaultOutlet, 0, "1.79");
        removeFromSeed("product", gone);
        removeFromSeed("retailer_product", goneListing);

        // A full page, because only then is the total counted by the database.
        ProductPageDto fullPage = productService.findPage("", "", 0, 1);
        assertThat(slugsOf(fullPage)).containsExactly("butter");
        assertThat(fullPage.totalProducts()).isEqualTo(1);
        assertThat(search("butter")).containsExactly("butter");
        assertThat(slugsOf(productService.findPage("", "milch", 0, 20))).containsExactly("butter");
        assertThat(productService.findBySlug("teebutter")).isEmpty();
    }

    @Test
    void aListingRemovedFromTheSeedHidesOnlyThatStore() {
        UUID butter = product("butter", "Butter");
        UUID sparListing = listing(butter, spar, "spar-butter");
        UUID billaListing = listing(butter, retailer("billa", "BILLA"), "billa-butter");

        removeFromSeed("retailer_product", billaListing);
        assertThat(allProducts()).singleElement().satisfies(product ->
                assertThat(product.stores()).extracting(StorePriceDto::retailerCode).containsExactly("spar"));
        assertThat(productService.findBySlug("butter").orElseThrow().stores())
                .extracting(StoreDetailsDto::retailerCode).containsExactly("spar");

        removeFromSeed("retailer_product", sparListing);
        assertThat(allProducts()).singleElement().satisfies(product -> assertThat(product.stores()).isEmpty());
        assertThat(productService.findBySlug("butter").orElseThrow().stores()).isEmpty();
    }

    private void removeFromSeed(String table, UUID id) {
        jdbc.update("UPDATE " + table + " SET removed_from_seed_at = now() WHERE id = ?", id);
    }

    private List<String> search(String search) {
        return slugsOf(productService.findPage(search, "", 0, 20));
    }

    private static List<String> slugsOf(ProductPageDto productPageDto) {
        return productPageDto.products().stream().map(ProductDto::slug).toList();
    }

    private long priceRowsReadBy(Runnable call) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            call.run();
            return Arrays.stream(statistics.getQueries())
                    .filter(query -> query.contains("PriceObservationEntity"))
                    .mapToLong(query -> statistics.getQueryStatistics(query).getExecutionRowCount()).sum();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    private List<DailyPriceDto> historyOf(String slug) {
        return productService.findBySlug(slug).orElseThrow().stores().getFirst().history();
    }

    private static ProductDto withoutHistory(ProductDetailsDto productDetailsDto) {
        return new ProductDto(productDetailsDto.slug(), productDetailsDto.name(), productDetailsDto.category(),
                productDetailsDto.unitType(), productDetailsDto.stores().stream()
                        .map(ProductServiceTest::withoutHistory).toList());
    }

    private static StorePriceDto withoutHistory(StoreDetailsDto storeDetailsDto) {
        return new StorePriceDto(storeDetailsDto.retailerCode(), storeDetailsDto.retailerName(), storeDetailsDto.url(),
                storeDetailsDto.price(), storeDetailsDto.unitPrice(), storeDetailsDto.observedOn(), storeDetailsDto.badge());
    }

    private long statementsOf(Supplier<?> call) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            call.get();
            assertThat(statistics.getEntityLoadCount()).isZero();
            return statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    private StorePriceDto onlyStore() {
        return allProducts().getFirst().stores().getFirst();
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

    private void observeWithUnitPrice(UUID listing, int daysAgo, String price, String unitPrice, String quantity,
                                      String unit) {
        observe(listing, sparDefaultOutlet, daysAgo, price);
        jdbc.update("UPDATE price_observation SET source_unit_price = ?, source_unit_quantity = ?, source_unit = ? "
                        + "WHERE retailer_product_id = ? AND observed_on = ?", decimal(unitPrice), decimal(quantity), unit,
                listing, TODAY.minusDays(daysAgo));
    }

    private static BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    /** As Spar sends "2 + 2 free": the price is what one item costs if the customer buys four. */
    private void offerMultibuy(int daysAgo, String priceEach, String singlePrice) {
        jdbc.update("UPDATE price_observation SET price = ?, regular_price = ?, on_promotion = true, "
                        + "multibuy_discount = true WHERE observed_on = ?", decimal(priceEach),
                decimal(singlePrice), TODAY.minusDays(daysAgo));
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
