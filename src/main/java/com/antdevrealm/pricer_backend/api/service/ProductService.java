package com.antdevrealm.pricer_backend.api.service;

import com.antdevrealm.pricer_backend.api.dto.BadgeDto;
import com.antdevrealm.pricer_backend.api.dto.DailyPriceDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDetailsDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDto;
import com.antdevrealm.pricer_backend.api.dto.ProductPageDto;
import com.antdevrealm.pricer_backend.api.dto.StoreDetailsDto;
import com.antdevrealm.pricer_backend.api.dto.StorePriceDto;
import com.antdevrealm.pricer_backend.badge.BadgeEvaluator;
import com.antdevrealm.pricer_backend.badge.BadgeResult;
import com.antdevrealm.pricer_backend.badge.value.BadgeThresholds;
import com.antdevrealm.pricer_backend.badge.value.PricePoint;
import com.antdevrealm.pricer_backend.catalog.dto.ProductListingDto;
import com.antdevrealm.pricer_backend.catalog.enums.UnitType;
import com.antdevrealm.pricer_backend.catalog.repository.ProductRepository;
import com.antdevrealm.pricer_backend.price.dto.ObservedPriceDto;
import com.antdevrealm.pricer_backend.price.repository.PriceObservationRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class ProductService {

    private static final int MONEY_SCALE = 2;
    /** How the stores write the unit we compare in. A price for any other unit is left out instead of guessed. */
    private static final Map<UnitType, String> SOURCE_UNITS =
            Map.of(UnitType.WEIGHT, "kg", UnitType.VOLUME, "l", UnitType.PIECE, "Stk.");

    private final ProductRepository productRepo;
    private final PriceObservationRepository priceObservationRepo;
    private final BadgeThresholds badgeThresholds;
    private final Clock clock;

    public ProductService(ProductRepository productRepo, PriceObservationRepository priceObservationRepo,
                          BadgeProperties badgeProperties, Clock clock) {
        this.productRepo = productRepo;
        this.priceObservationRepo = priceObservationRepo;
        this.badgeThresholds = badgeProperties.toBadgeThresholds();
        this.clock = clock;
    }

    /** A blank search or category means no filter. A page past the end is empty, with the right totals. */
    public ProductPageDto findPage(String search, String category, int page, int size) {
        // JPA counts the skipped products in an int. This cap is still far past the last page.
        Pageable pageable = PageRequest.of(Math.min(page, Integer.MAX_VALUE / size), size);
        Page<String> slugs = productRepo.findSlugs(toPatterns(search), category.strip(), pageable);
        return new ProductPageDto(findProducts(slugs.getContent()), page, size, slugs.getTotalElements(),
                slugs.getTotalPages());
    }

    private List<ProductDto> findProducts(List<String> slugs) {
        if (slugs.isEmpty()) {
            return List.of();
        }
        Clock requestClock = readClockOnce();
        Map<UUID, List<ObservedPriceDto>> observedPriceDtosByListing = findObservedPrices(slugs, requestClock);

        return productRepo.findListings(slugs).stream()
                .collect(Collectors.groupingBy(ProductListingDto::slug, LinkedHashMap::new, Collectors.toList()))
                .values().stream()
                .map(productListingDtos -> toProductDto(productListingDtos, observedPriceDtosByListing, requestClock))
                .toList();
    }

    /** Empty if there is no such product. The history covers the badge's window, so it shows what the badge judged. */
    public Optional<ProductDetailsDto> findBySlug(String slug) {
        List<ProductListingDto> productListingDtos = productRepo.findListings(List.of(slug));
        if (productListingDtos.isEmpty()) {
            return Optional.empty();
        }
        Clock requestClock = readClockOnce();
        Map<UUID, List<ObservedPriceDto>> observedPriceDtosByListing = findObservedPrices(List.of(slug), requestClock);

        ProductListingDto firstProductListingDto = productListingDtos.getFirst();
        List<StoreDetailsDto> storeDetailsDtos = productListingDtos.stream()
                .filter(productListingDto -> productListingDto.retailerProductId() != null)
                .map(productListingDto -> toStoreDetailsDto(productListingDto, observedPriceDtosByListing
                        .getOrDefault(productListingDto.retailerProductId(), List.of()), requestClock))
                .toList();
        return Optional.of(new ProductDetailsDto(firstProductListingDto.slug(), firstProductListingDto.name(),
                firstProductListingDto.category(), firstProductListingDto.unitType(), storeDetailsDtos));
    }

    /** One reading for the query and the badge, so both mean the same day. */
    private Clock readClockOnce() {
        return Clock.fixed(clock.instant(), clock.getZone());
    }

    private Map<UUID, List<ObservedPriceDto>> findObservedPrices(List<String> slugs, Clock requestClock) {
        LocalDate today = LocalDate.now(requestClock);
        LocalDate firstDay = today.minusDays(badgeThresholds.windowDays() - 1L);
        return priceObservationRepo.findAtDefaultOutlets(slugs, firstDay, today).stream()
                .collect(Collectors.groupingBy(ObservedPriceDto::retailerProductId));
    }

    /** One per word, each matching any part of a text. The characters that LIKE treats as wildcards become ordinary ones. */
    private static String[] toPatterns(String search) {
        String plainSearch = search.toLowerCase(Locale.ROOT)
                .replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss")
                .replaceAll("[\\\\%_]", "\\\\$0");
        return Arrays.stream(plainSearch.split("(?U)\\s+"))
                .filter(word -> !word.isEmpty())
                .map(word -> "%" + word + "%")
                .toArray(String[]::new);
    }

    private ProductDto toProductDto(List<ProductListingDto> productListingDtos,
                                    Map<UUID, List<ObservedPriceDto>> observedPriceDtosByListing, Clock requestClock) {
        ProductListingDto firstProductListingDto = productListingDtos.getFirst();
        List<StorePriceDto> storePriceDtos = productListingDtos.stream()
                .filter(productListingDto -> productListingDto.retailerProductId() != null)
                .map(productListingDto -> toStorePriceDto(productListingDto, observedPriceDtosByListing
                        .getOrDefault(productListingDto.retailerProductId(), List.of()), requestClock))
                .toList();
        return new ProductDto(firstProductListingDto.slug(), firstProductListingDto.name(),
                firstProductListingDto.category(), firstProductListingDto.unitType(), storePriceDtos);
    }

    private StorePriceDto toStorePriceDto(ProductListingDto productListingDto,
                                          List<ObservedPriceDto> newestFirstObservedPriceDtos, Clock requestClock) {
        BigDecimal price = null;
        BigDecimal unitPrice = null;
        LocalDate observedOn = null;
        if (!newestFirstObservedPriceDtos.isEmpty()) {
            ObservedPriceDto newestObservedPriceDto = newestFirstObservedPriceDtos.getFirst();
            price = newestObservedPriceDto.price();
            unitPrice = toUnitPrice(newestObservedPriceDto, productListingDto.unitType());
            observedOn = newestObservedPriceDto.observedOn();
        }
        return new StorePriceDto(productListingDto.retailerCode(), productListingDto.retailerName(),
                productListingDto.url(), price, unitPrice, observedOn, toBadgeDto(newestFirstObservedPriceDtos, requestClock));
    }

    private StoreDetailsDto toStoreDetailsDto(ProductListingDto productListingDto,
                                              List<ObservedPriceDto> newestFirstObservedPriceDtos, Clock requestClock) {
        StorePriceDto storePriceDto = toStorePriceDto(productListingDto, newestFirstObservedPriceDtos, requestClock);
        List<DailyPriceDto> oldestFirstDailyPriceDtos = newestFirstObservedPriceDtos.reversed().stream()
                .map(observedPriceDto -> new DailyPriceDto(observedPriceDto.observedOn(), observedPriceDto.price(),
                        observedPriceDto.onPromotion()))
                .toList();
        return new StoreDetailsDto(storePriceDto.retailerCode(), storePriceDto.retailerName(), storePriceDto.url(),
                storePriceDto.price(), storePriceDto.unitPrice(), storePriceDto.observedOn(), storePriceDto.badge(), oldestFirstDailyPriceDtos);
    }

    private static BigDecimal toUnitPrice(ObservedPriceDto observedPriceDto, UnitType unitType) {
        BigDecimal sourceUnitPrice = observedPriceDto.sourceUnitPrice();
        BigDecimal quantity = observedPriceDto.sourceUnitQuantity();
        if (observedPriceDto.price() == null || !isPositive(sourceUnitPrice) || !isPositive(quantity)
                || !SOURCE_UNITS.get(unitType).equals(observedPriceDto.sourceUnit())) {
            return null;
        }
        return sourceUnitPrice.divide(quantity, MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private static boolean isPositive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    /** The regular price and the reduction date stay null: they never change the badge, and this answer doesn't show them. */
    private BadgeDto toBadgeDto(List<ObservedPriceDto> observedPriceDtos, Clock requestClock) {
        List<PricePoint> pricePoints = observedPriceDtos.stream()
                .map(observedPriceDto -> new PricePoint(observedPriceDto.observedOn(),
                        zeroToNull(observedPriceDto.price()), null, observedPriceDto.onPromotion(), null))
                .toList();
        BadgeResult badgeResult = BadgeEvaluator.evaluate(pricePoints, badgeThresholds, requestClock);
        return new BadgeDto(badgeResult.badgeType(), toMoney(badgeResult.usualPrice()), badgeResult.percentBelowUsual());
    }

    /** The database allows a price of 0, but the badge can't judge one: a single such row must not break the whole list. */
    private static BigDecimal zeroToNull(BigDecimal price) {
        return price == null || price.signum() == 0 ? null : price;
    }

    /** With an even number of days, the usual price can fall halfway between two cents. */
    private static BigDecimal toMoney(BigDecimal amount) {
        return amount == null ? null : amount.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }
}
