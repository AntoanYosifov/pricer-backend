package com.antdevrealm.pricer_backend.api.service;

import com.antdevrealm.pricer_backend.api.dto.BadgeDto;
import com.antdevrealm.pricer_backend.api.dto.ProductDto;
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
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class ProductListService {

    private static final int MONEY_SCALE = 2;

    private final ProductRepository productRepo;
    private final PriceObservationRepository priceObservationRepo;
    private final BadgeThresholds badgeThresholds;
    private final Clock clock;

    public ProductListService(ProductRepository productRepo, PriceObservationRepository priceObservationRepo,
                              BadgeProperties badgeProperties, Clock clock) {
        this.productRepo = productRepo;
        this.priceObservationRepo = priceObservationRepo;
        this.badgeThresholds = badgeProperties.toBadgeThresholds();
        this.clock = clock;
    }

    public List<ProductDto> findAll() {
        // One reading for the query and the badge, so both mean the same day.
        Clock requestClock = Clock.fixed(clock.instant(), clock.getZone());
        Map<UUID, List<ObservedPriceDto>> observedPriceDtosByListing = findObservedPrices(LocalDate.now(requestClock));

        return productRepo.findAllListings().stream()
                .collect(Collectors.groupingBy(ProductListingDto::slug, LinkedHashMap::new, Collectors.toList()))
                .values().stream()
                .map(productListingDtos -> toProductDto(productListingDtos, observedPriceDtosByListing, requestClock))
                .toList();
    }

    private Map<UUID, List<ObservedPriceDto>> findObservedPrices(LocalDate today) {
        LocalDate firstDay = today.minusDays(badgeThresholds.windowDays() - 1L);
        return priceObservationRepo.findAtDefaultOutlets(firstDay, today).stream()
                .collect(Collectors.groupingBy(ObservedPriceDto::retailerProductId));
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
