package com.antdevrealm.pricer_backend.api.service;

import com.antdevrealm.pricer_backend.api.dto.NationalTrendDto;
import com.antdevrealm.pricer_backend.api.dto.NationalTrendGroupDto;
import com.antdevrealm.pricer_backend.api.dto.NationalTrendMonthDto;
import com.antdevrealm.pricer_backend.api.dto.NationalTrendSourceDto;
import com.antdevrealm.pricer_backend.catalog.dto.ProductListingDto;
import com.antdevrealm.pricer_backend.catalog.repository.ProductRepository;
import com.antdevrealm.pricer_backend.trend.dto.MonthlyIndexDto;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexSeriesDto;
import com.antdevrealm.pricer_backend.trend.index.PriceIndexStore;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

@Service
public class NationalTrendService {

    /** Five years, and the same month before them. */
    private static final int MAXIMUM_MONTHS = 61;
    /** Statistik Austria publishes one decimal. */
    private static final int PUBLISHED_SCALE = 1;
    private static final NationalTrendSourceDto STATISTIK_AUSTRIA = new NationalTrendSourceDto(
            "Datenquelle: Statistik Austria - data.statistik.gv.at", "https://data.statistik.gv.at", "CC BY 4.0");
    private static final NationalTrendDto NO_TREND =
            new NationalTrendDto(null, null, null, List.of(), STATISTIK_AUSTRIA);

    private final ProductRepository productRepo;
    private final PriceIndexStore priceIndexStore;

    public NationalTrendService(ProductRepository productRepo, PriceIndexStore priceIndexStore) {
        this.productRepo = productRepo;
        this.priceIndexStore = priceIndexStore;
    }

    /** Empty if there is no such product. A product without a trend still gets an answer. */
    public Optional<NationalTrendDto> findBySlug(String slug) {
        List<ProductListingDto> productListingDtos = productRepo.findListings(List.of(slug));
        if (productListingDtos.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(Optional.ofNullable(productListingDtos.getFirst().priceIndexCode())
                .flatMap(priceIndexCode -> priceIndexStore.findSeries(priceIndexCode, MAXIMUM_MONTHS))
                .map(NationalTrendService::toNationalTrendDto)
                .orElse(NO_TREND));
    }

    private static NationalTrendDto toNationalTrendDto(PriceIndexSeriesDto priceIndexSeriesDto) {
        List<MonthlyIndexDto> monthlyIndexDtos = priceIndexSeriesDto.monthlyIndexDtos();
        return new NationalTrendDto(
                new NationalTrendGroupDto(priceIndexSeriesDto.priceIndexGroupDto().code(),
                        priceIndexSeriesDto.priceIndexGroupDto().name()),
                monthlyIndexDtos.getLast().month(),
                percentVsYearAgo(monthlyIndexDtos),
                monthlyIndexDtos.stream()
                        .map(monthlyIndexDto -> new NationalTrendMonthDto(monthlyIndexDto.month(),
                                monthlyIndexDto.indexValue().setScale(PUBLISHED_SCALE, RoundingMode.HALF_UP)))
                        .toList(),
                STATISTIK_AUSTRIA);
    }

    private static BigDecimal percentVsYearAgo(List<MonthlyIndexDto> monthlyIndexDtos) {
        MonthlyIndexDto newestMonthlyIndexDto = monthlyIndexDtos.getLast();
        YearMonth yearAgo = newestMonthlyIndexDto.month().minusYears(1);
        return monthlyIndexDtos.stream()
                .filter(monthlyIndexDto -> monthlyIndexDto.month().equals(yearAgo))
                .map(MonthlyIndexDto::indexValue)
                .findFirst()
                .map(indexYearAgo -> newestMonthlyIndexDto.indexValue().subtract(indexYearAgo).movePointRight(2)
                        .divide(indexYearAgo, PUBLISHED_SCALE, RoundingMode.HALF_UP))
                .orElse(null);
    }
}
