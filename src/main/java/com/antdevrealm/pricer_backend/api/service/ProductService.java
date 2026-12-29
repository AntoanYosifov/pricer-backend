package com.antdevrealm.pricer_backend.api.service;

import com.antdevrealm.pricer_backend.api.dto.BadgeDto;
import com.antdevrealm.pricer_backend.api.dto.DailyPriceDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDetailsDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDto;
import com.antdevrealm.pricer_backend.api.dto.StoreDetailsDto;
import com.antdevrealm.pricer_backend.api.dto.StorePriceDto;
import com.antdevrealm.pricer_backend.badge.BadgeEvaluator;
import com.antdevrealm.pricer_backend.badge.BadgeResult;
import com.antdevrealm.pricer_backend.badge.value.BadgeThresholds;
import com.antdevrealm.pricer_backend.badge.value.PricePoint;
import com.antdevrealm.pricer_backend.catalog.dto.ProductListingDto;
import com.antdevrealm.pricer_backend.catalog.repository.ProductRepository;
import com.antdevrealm.pricer_backend.price.dto.ObservedPriceDto;
import com.antdevrealm.pricer_backend.price.repository.PriceObservationRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class ProductService {

    private static final int MONEY_SCALE = 2;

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

    public List<ProductDto> findAll() {
        Clock requestClock = readClockOnce();
        LocalDate today = LocalDate.now(requestClock);
        Map<UUID, List<ObservedPriceDto>> observedPriceDtosByListing =
                byListing(priceObservationRepo.findAtDefaultOutlets(firstDayOfWindow(today), today));

        return productRepo.findAllListings().stream()
                .collect(Collectors.groupingBy(ProductListingDto::slug, LinkedHashMap::new, Collectors.toList()))
                .values().stream()
                .map(productListingDtos -> toProductDto(productListingDtos, observedPriceDtosByListing, requestClock))
                .toList();
    }

    /** Empty if there is no such product. The history covers the badge's window, so it shows what the badge judged. */
    public Optional<ProductDetailsDto> findBySlug(String slug) {
        List<ProductListingDto> productListingDtos = productRepo.findListingsBySlug(slug);
        if (productListingDtos.isEmpty()) {
            return Optional.empty();
        }
        Clock requestClock = readClockOnce();
        LocalDate today = LocalDate.now(requestClock);
        Map<UUID, List<ObservedPriceDto>> observedPriceDtosByListing = byListing(
                priceObservationRepo.findAtDefaultOutletsByProduct(slug, firstDayOfWindow(today), today));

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

    private LocalDate firstDayOfWindow(LocalDate today) {
        return today.minusDays(badgeThresholds.windowDays() - 1L);
    }

    private static Map<UUID, List<ObservedPriceDto>> byListing(List<ObservedPriceDto> observedPriceDtos) {
        return observedPriceDtos.stream().collect(Collectors.groupingBy(ObservedPriceDto::retailerProductId));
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
        LocalDate observedOn = null;
        if (!newestFirstObservedPriceDtos.isEmpty()) {
            ObservedPriceDto newestObservedPriceDto = newestFirstObservedPriceDtos.getFirst();
            price = newestObservedPriceDto.price();
            observedOn = newestObservedPriceDto.observedOn();
        }
        return new StorePriceDto(productListingDto.retailerCode(), productListingDto.retailerName(),
                productListingDto.url(), price, observedOn, toBadgeDto(newestFirstObservedPriceDtos, requestClock));
    }

    private StoreDetailsDto toStoreDetailsDto(ProductListingDto productListingDto,
                                              List<ObservedPriceDto> newestFirstObservedPriceDtos, Clock requestClock) {
        StorePriceDto storePriceDto = toStorePriceDto(productListingDto, newestFirstObservedPriceDtos, requestClock);
        List<DailyPriceDto> oldestFirstDailyPriceDtos = newestFirstObservedPriceDtos.reversed().stream()
                .map(observedPriceDto -> new DailyPriceDto(observedPriceDto.observedOn(), observedPriceDto.price(),
                        observedPriceDto.onPromotion()))
                .toList();
        return new StoreDetailsDto(storePriceDto.retailerCode(), storePriceDto.retailerName(), storePriceDto.url(),
                storePriceDto.price(), storePriceDto.observedOn(), storePriceDto.badge(), oldestFirstDailyPriceDtos);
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
