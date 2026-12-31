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
    private static final int MONTHS = 61;
    /** Of the imported file. Its average is 100. */
    private static final int BASE_YEAR = 2020;
    private static final int PERCENT_SCALE = 1;
    private static final NationalTrendSourceDto STATISTIK_AUSTRIA = new NationalTrendSourceDto(
            "Datenquelle: Statistik Austria - data.statistik.gv.at",
            "https://data.statistik.gv.at/web/meta.jsp?dataset=OGD_vpi20c18_VPI_2020COICOP18_1", "CC BY 4.0",
            "https://creativecommons.org/licenses/by/4.0/", "The change against a year ago is our own calculation.");
    private static final NationalTrendDto NO_TREND =
            new NationalTrendDto(null, null, null, BASE_YEAR, List.of(), STATISTIK_AUSTRIA);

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
                .flatMap(priceIndexCode -> priceIndexStore.findSeries(priceIndexCode, MONTHS))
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
                BASE_YEAR,
                monthlyIndexDtos.stream()
                        .map(monthlyIndexDto -> new NationalTrendMonthDto(monthlyIndexDto.month(),
                                withoutPaddedZeros(monthlyIndexDto.indexValue())))
                        .toList(),
                STATISTIK_AUSTRIA);
    }

    /** 103.40000 becomes 103.4. Not rounded, so that the yearly change can be checked against the months. */
    private static BigDecimal withoutPaddedZeros(BigDecimal indexValue) {
        BigDecimal shortest = indexValue.stripTrailingZeros();
        return shortest.setScale(Math.max(shortest.scale(), 0));
    }

    private static BigDecimal percentVsYearAgo(List<MonthlyIndexDto> monthlyIndexDtos) {
        MonthlyIndexDto newestMonthlyIndexDto = monthlyIndexDtos.getLast();
        YearMonth yearAgo = newestMonthlyIndexDto.month().minusYears(1);
        return monthlyIndexDtos.stream()
                .filter(monthlyIndexDto -> monthlyIndexDto.month().equals(yearAgo))
                .map(MonthlyIndexDto::indexValue)
                .findFirst()
                .map(indexYearAgo -> newestMonthlyIndexDto.indexValue().subtract(indexYearAgo).movePointRight(2)
                        .divide(indexYearAgo, PERCENT_SCALE, RoundingMode.HALF_UP))
                .orElse(null);
    }
}
