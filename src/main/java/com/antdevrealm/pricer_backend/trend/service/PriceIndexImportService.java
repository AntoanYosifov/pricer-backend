package com.antdevrealm.pricer_backend.trend.service;

import com.antdevrealm.pricer_backend.catalog.repository.ProductRepository;
import com.antdevrealm.pricer_backend.trend.dto.PriceIndexGroupDto;
import com.antdevrealm.pricer_backend.trend.index.PriceIndexStore;
import com.antdevrealm.pricer_backend.trend.statistikaustria.StatistikAustriaResponse;
import com.antdevrealm.pricer_backend.trend.statistikaustria.StatistikAustriaSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

@Service
public class PriceIndexImportService {

    private static final Logger log = LoggerFactory.getLogger(PriceIndexImportService.class);

    private final StatistikAustriaSource statistikAustriaSource;
    private final PriceIndexStore priceIndexStore;
    private final ProductRepository productRepo;
    private final Clock clock;

    PriceIndexImportService(StatistikAustriaSource statistikAustriaSource, PriceIndexStore priceIndexStore,
                            ProductRepository productRepo, Clock clock) {
        this.statistikAustriaSource = statistikAustriaSource;
        this.priceIndexStore = priceIndexStore;
        this.productRepo = productRepo;
        this.clock = clock;
    }

    /** Never throws: a failed import keeps the stored values, and the next run tries again. */
    public void run() {
        try {
            importIfDue();
        } catch (RuntimeException e) {
            log.error("Price index import failed, the stored values are kept", e);
        }
    }

    private void importIfDue() {
        // A month is published around the middle of the next one, together with the revised month before it.
        YearMonth previousMonth = YearMonth.now(clock).minusMonths(1);
        Optional<YearMonth> newestMonth = priceIndexStore.findNewestMonth();
        if (newestMonth.isPresent() && !newestMonth.get().isBefore(previousMonth)) {
            log.info("Price index is up to date: {} is stored", newestMonth.get());
            return;
        }

        StatistikAustriaResponse statistikAustriaResponse = statistikAustriaSource.fetch();
        priceIndexStore.replaceAll(statistikAustriaResponse.priceIndexGroupDtos(),
                statistikAustriaResponse.monthlyIndexDtos());
        log.info("Price index imported: {} groups, {} values, newest month {}",
                statistikAustriaResponse.priceIndexGroupDtos().size(), statistikAustriaResponse.monthlyIndexDtos().size(),
                priceIndexStore.findNewestMonth().orElseThrow());
        warnAboutProductsWithoutValues(statistikAustriaResponse.priceIndexGroupDtos());
    }

    private void warnAboutProductsWithoutValues(List<PriceIndexGroupDto> priceIndexGroupDtos) {
        List<String> slugs = productRepo.findSlugsWithOtherPriceIndexCodes(
                priceIndexGroupDtos.stream().map(PriceIndexGroupDto::code).toList());
        if (!slugs.isEmpty()) {
            log.warn("These products have a price_index_code without values, so they show no national trend: {}. "
                    + "Fix: correct the code in the seed file", slugs);
        }
    }
}
