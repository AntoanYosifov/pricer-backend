package com.antdevrealm.pricer_backend.ingestion.devhistory;

import com.antdevrealm.pricer_backend.catalog.entity.RetailerEntity;
import com.antdevrealm.pricer_backend.catalog.repository.RetailerRepository;
import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;
import com.antdevrealm.pricer_backend.ingestion.entity.IngestionRunEntity;
import com.antdevrealm.pricer_backend.ingestion.enums.IngestionRunKind;
import com.antdevrealm.pricer_backend.ingestion.observation.PriceObservationWriter;
import com.antdevrealm.pricer_backend.ingestion.repository.IngestionRunRepository;
import com.antdevrealm.pricer_backend.ingestion.value.RunCounts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

/**
 * Replaces every price in the dev database with an invented history that ends today. It deletes first, so it refuses
 * to run in any database that isn't named {@value #DEV_DATABASE}.
 */
@Component
@Profile("dev")
class DevHistorySeeder implements ApplicationRunner {

    static final String DEV_DATABASE = "pricer_dev";

    private static final Logger log = LoggerFactory.getLogger(DevHistorySeeder.class);
    private static final String RETAILER_CODE = "spar";
    private static final LocalTime DAILY_RUN = LocalTime.of(6, 30);

    private final JdbcTemplate jdbc;
    private final RetailerRepository retailerRepo;
    private final IngestionRunRepository ingestionRunRepo;
    private final PriceObservationWriter priceObservationWriter;
    private final Clock clock;

    DevHistorySeeder(JdbcTemplate jdbc, RetailerRepository retailerRepo, IngestionRunRepository ingestionRunRepo,
                     PriceObservationWriter priceObservationWriter, Clock clock) {
        this.jdbc = jdbc;
        this.retailerRepo = retailerRepo;
        this.ingestionRunRepo = ingestionRunRepo;
        this.priceObservationWriter = priceObservationWriter;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        requireDevDatabase();
        jdbc.update("DELETE FROM price_observation");
        jdbc.update("DELETE FROM ingestion_run");

        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, clock.getZone());
        RetailerEntity retailerEntity = retailerRepo.findByCode(RETAILER_CODE)
                .orElseThrow(() -> new IllegalStateException("retailer '" + RETAILER_CODE + "' is not seeded"));
        // Flushed: the prices are written with plain SQL and need the run's row for their foreign key.
        IngestionRunEntity ingestionRunEntity = ingestionRunRepo.saveAndFlush(
                new IngestionRunEntity(retailerEntity, IngestionRunKind.PRICE, now));

        List<PriceObservationDto> priceObservationDtos = findListings(retailerEntity.getId()).stream()
                .flatMap(listing -> DevPriceHistory.of(listing.slug(), today).stream()
                        .map(devPrice -> toPriceObservationDto(listing, devPrice, ingestionRunEntity.getId())))
                .toList();
        int written = priceObservationWriter.write(priceObservationDtos);
        ingestionRunEntity.succeed(now, new RunCounts(priceObservationDtos.size(), written, 0, 0));
        log.info("Dev history: {} invented prices written, up to {}", written, today);
    }

    private void requireDevDatabase() {
        String database = jdbc.queryForObject("SELECT current_database()", String.class);
        if (!DEV_DATABASE.equals(database)) {
            throw new IllegalStateException("the dev history seeder deletes all prices and only runs in '"
                    + DEV_DATABASE + "', but this is '" + database + "'. No price or run was changed.");
        }
    }

    private List<Listing> findListings(UUID retailerId) {
        return jdbc.query("""
                SELECT rp.id AS retailer_product_id, o.id AS outlet_id, p.slug
                FROM retailer_product rp
                JOIN product p ON p.id = rp.product_id
                JOIN outlet o ON o.retailer_id = rp.retailer_id AND o.is_default
                WHERE rp.retailer_id = ?
                ORDER BY p.slug""",
                (row, rowNumber) -> new Listing(row.getObject("retailer_product_id", UUID.class),
                        row.getObject("outlet_id", UUID.class), row.getString("slug")),
                retailerId);
    }

    private PriceObservationDto toPriceObservationDto(Listing listing, DevPrice devPrice, UUID ingestionRunId) {
        Instant fetchedAt = devPrice.date().atTime(DAILY_RUN).atZone(clock.getZone()).toInstant();
        if (devPrice.price() == null) {
            return PriceObservationDto.unavailable(listing.retailerProductId(), listing.outletId(), devPrice.date(),
                    fetchedAt, ingestionRunId);
        }
        boolean priceReduced = devPrice.priceReducedSince() != null;
        return new PriceObservationDto(listing.retailerProductId(), listing.outletId(), devPrice.date(), fetchedAt,
                ingestionRunId, devPrice.date(), devPrice.price(), devPrice.regularPrice(), null, null, null, null,
                devPrice.onPromotion(), devPrice.onPromotion(), false, priceReduced, devPrice.priceReducedSince(),
                priceReduced ? "PREISGESENKT" : null, false, false, false);
    }

    private record Listing(UUID retailerProductId, UUID outletId, String slug) {
    }
}
