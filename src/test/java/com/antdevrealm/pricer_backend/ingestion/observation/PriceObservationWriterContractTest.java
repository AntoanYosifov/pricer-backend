package com.antdevrealm.pricer_backend.ingestion.observation;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Adversarial contract tests, independent of PriceObservationWriterTest.
// Truncate isolation: the writer commits on its own (see docs/testing.md).
@IntegrationTest
class PriceObservationWriterContractTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 13);
    private static final Instant FETCHED = Instant.parse("2026-12-13T05:00:00Z");

    @Autowired
    PriceObservationWriter writer;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate transactions;

    UUID retailerProduct;
    UUID outlet;
    UUID otherOutlet;
    UUID run;
    UUID laterRun;

    @BeforeEach
    void seedParents() {
        truncate();
        UUID retailer = id("INSERT INTO retailer (code, name, website_url) VALUES ('spar', 'SPAR', 'https://example.org') RETURNING id");
        UUID category = id("INSERT INTO category (slug) VALUES ('butter') RETURNING id");
        UUID product = id("INSERT INTO product (slug, name, category_id, unit_type) VALUES ('butter', 'Butter', ?, 'WEIGHT') RETURNING id", category);
        retailerProduct = id("INSERT INTO retailer_product (retailer_id, product_id, external_id, url) VALUES (?, ?, '2020004166917', 'https://example.org/p') RETURNING id", retailer, product);
        outlet = id("INSERT INTO outlet (retailer_id, external_code, name) VALUES (?, '6402', 'One') RETURNING id", retailer);
        otherOutlet = id("INSERT INTO outlet (retailer_id, external_code, name) VALUES (?, '6403', 'Two') RETURNING id", retailer);
        run = id("INSERT INTO ingestion_run (retailer_id, kind, status, started_at) VALUES (?, 'PRICE', 'RUNNING', now()) RETURNING id", retailer);
        laterRun = id("INSERT INTO ingestion_run (retailer_id, kind, status, started_at) VALUES (?, 'PRICE', 'RUNNING', now()) RETURNING id", retailer);
    }

    @AfterEach
    void truncate() {
        jdbc.execute("TRUNCATE retailer, outlet, category, product, retailer_product, ingestion_run, price_observation");
    }

    @Test
    void aBatchOfThreeHundredDistinctDaysReturnsThreeHundredOnInsertAndOnUpdate() {
        List<PriceObservationDto> batch = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            batch.add(price(outlet, DAY.plusDays(i), new BigDecimal("1.99")));
        }

        assertThat(writer.write(batch)).isEqualTo(300);
        assertThat(rowCount()).isEqualTo(300);
        assertThat(writer.write(batch)).isEqualTo(300);
        assertThat(rowCount()).isEqualTo(300);
    }

    @Test
    void aBatchOfThreeHundredFailingOnItsLastRowLeavesNothing() {
        List<PriceObservationDto> batch = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            batch.add(price(outlet, DAY.plusDays(i), new BigDecimal("1.99")));
        }
        batch.add(new PriceObservationDto(UUID.randomUUID(), outlet, DAY, FETCHED, run, null,
                new BigDecimal("1.99"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null));

        assertThatThrownBy(() -> writer.write(batch)).isInstanceOf(DataAccessException.class);

        assertThat(rowCount()).isZero();
    }

    @Test
    void aFailingFirstRowAlsoLeavesTheValidRowsAfterItUnwritten() {
        PriceObservationDto unknown = new PriceObservationDto(UUID.randomUUID(), outlet, DAY, FETCHED, run, null,
                new BigDecimal("1.99"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> writer.write(List.of(unknown, price(outlet, DAY, new BigDecimal("1.99")))))
                .isInstanceOf(DataAccessException.class)
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23503"));

        assertThat(rowCount()).isZero();
    }

    @Test
    void aFailingBatchLeavesAnExistingRowWithItsOldValues() {
        writer.write(List.of(price(outlet, DAY, new BigDecimal("1.99"))));
        PriceObservationDto unknown = new PriceObservationDto(UUID.randomUUID(), outlet, DAY, FETCHED, run, null,
                new BigDecimal("9.99"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> writer.write(List.of(
                new PriceObservationDto(retailerProduct, outlet, DAY, FETCHED.plusSeconds(60), laterRun, null,
                        new BigDecimal("5.55"), null, null, null, null, null,
                        null, null, null, null, null, null, null, null, null),
                unknown)))
                .isInstanceOf(DataAccessException.class);

        assertThat(rowCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT price FROM price_observation", BigDecimal.class))
                .isEqualByComparingTo("1.99");
        assertThat(jdbc.queryForObject("SELECT ingestion_run_id FROM price_observation", UUID.class)).isEqualTo(run);
    }

    @Test
    void anUnknownOutletIsAForeignKeyViolationOnOutletId() {
        PriceObservationDto unknown = new PriceObservationDto(retailerProduct, UUID.randomUUID(), DAY, FETCHED, run, null,
                new BigDecimal("1.99"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> writer.write(List.of(unknown)))
                .isInstanceOf(DataAccessException.class)
                .satisfies(e -> {
                    assertThat(sqlState(e)).isEqualTo("23503");
                    assertThat(messages(e)).contains("outlet_id");
                });
        assertThat(rowCount()).isZero();
    }

    @Test
    void anUnknownIngestionRunIsAForeignKeyViolationOnIngestionRunId() {
        PriceObservationDto unknown = new PriceObservationDto(retailerProduct, outlet, DAY, FETCHED, UUID.randomUUID(), null,
                new BigDecimal("1.99"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> writer.write(List.of(unknown)))
                .isInstanceOf(DataAccessException.class)
                .satisfies(e -> {
                    assertThat(sqlState(e)).isEqualTo("23503");
                    assertThat(messages(e)).contains("ingestion_run_id");
                });
        assertThat(rowCount()).isZero();
    }

    @Test
    void aFailureInsideTheCallersTransactionStillSurfacesAsDataAccessException() {
        PriceObservationDto unknown = new PriceObservationDto(UUID.randomUUID(), outlet, DAY, FETCHED, run, null,
                new BigDecimal("1.99"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> transactions.executeWithoutResult(s -> writer.write(List.of(unknown))))
                .isInstanceOf(DataAccessException.class)
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23503"));
        assertThat(rowCount()).isZero();
    }

    @Test
    void aCommittedCallerTransactionKeepsTheRowsAndAnInsideReadSeesThem() {
        long[] seenInside = new long[1];
        transactions.executeWithoutResult(status -> {
            writer.write(List.of(price(outlet, DAY, new BigDecimal("1.99"))));
            seenInside[0] = rowCount();
        });

        assertThat(seenInside[0]).isEqualTo(1);
        assertThat(rowCount()).isEqualTo(1);
    }

    @Test
    void anEmptyListInsideATransactionReturnsZeroAndDoesNotBreakIt() {
        Integer written = transactions.execute(status -> writer.write(List.of()));

        assertThat(written).isZero();
        assertThat(rowCount()).isZero();
    }

    @Test
    void upsertingOneKeyLeavesTheOtherRowsUntouched() {
        writer.write(List.of(price(outlet, DAY, new BigDecimal("1.99")), price(otherOutlet, DAY, new BigDecimal("3.33"))));
        UUID otherId = jdbc.queryForObject("SELECT id FROM price_observation WHERE outlet_id = ?", UUID.class, otherOutlet);

        writer.write(List.of(new PriceObservationDto(retailerProduct, outlet, DAY, FETCHED.plusSeconds(60), laterRun, null,
                new BigDecimal("2.22"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null)));

        assertThat(rowCount()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT price FROM price_observation WHERE outlet_id = ?", BigDecimal.class, otherOutlet))
                .isEqualByComparingTo("3.33");
        assertThat(jdbc.queryForObject("SELECT id FROM price_observation WHERE outlet_id = ?", UUID.class, otherOutlet))
                .isEqualTo(otherId);
        assertThat(jdbc.queryForObject("SELECT ingestion_run_id FROM price_observation WHERE outlet_id = ?", UUID.class, otherOutlet))
                .isEqualTo(run);
    }

    @Test
    void reUpsertingTheIdenticalBatchChangesNothing() {
        List<PriceObservationDto> batch = List.of(price(outlet, DAY, new BigDecimal("1.99")), price(otherOutlet, DAY, new BigDecimal("3.33")));
        writer.write(batch);
        List<UUID> idsBefore = jdbc.queryForList("SELECT id FROM price_observation ORDER BY price", UUID.class);

        writer.write(batch);

        assertThat(jdbc.queryForList("SELECT id FROM price_observation ORDER BY price", UUID.class)).isEqualTo(idsBefore);
        assertThat(rowCount()).isEqualTo(2);
    }

    @Test
    void twoInsertedRowsGetDifferentDatabaseGeneratedIds() {
        writer.write(List.of(price(outlet, DAY, new BigDecimal("1.99")), price(otherOutlet, DAY, new BigDecimal("1.99"))));

        assertThat(jdbc.queryForObject("SELECT count(DISTINCT id) FROM price_observation", Long.class)).isEqualTo(2);
    }

    @Test
    void aZeroPriceIsStoredAsOkWithPriceZero() {
        writer.write(List.of(price(outlet, DAY, new BigDecimal("0.00"))));

        assertThat(jdbc.queryForObject("SELECT status FROM price_observation", String.class)).isEqualTo("OK");
        assertThat(jdbc.queryForObject("SELECT price FROM price_observation", BigDecimal.class)).isEqualByComparingTo("0.00");
    }

    @Test
    void anUnavailableRowKeepsItsRegularAndOmnibusPrices() {
        writer.write(List.of(new PriceObservationDto(retailerProduct, outlet, DAY, FETCHED, run, null,
                null, new BigDecimal("2.49"), new BigDecimal("1.89"), null, null, null,
                null, null, null, null, null, null, null, null, null)));

        assertThat(jdbc.queryForObject("SELECT status FROM price_observation", String.class)).isEqualTo("UNAVAILABLE");
        assertThat(jdbc.queryForObject("SELECT regular_price FROM price_observation", BigDecimal.class)).isEqualByComparingTo("2.49");
        assertThat(jdbc.queryForObject("SELECT omnibus_price FROM price_observation", BigDecimal.class)).isEqualByComparingTo("1.89");
    }

    @Test
    void anUnavailableNeverReplacesTheSameDaysOkRow() {
        writer.write(List.of(price(outlet, DAY, new BigDecimal("1.99"))));

        int written = writer.write(List.of(price(outlet, DAY, null)));

        assertThat(written).isZero();
        assertThat(rowCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM price_observation", String.class)).isEqualTo("OK");
        assertThat(jdbc.queryForObject("SELECT price FROM price_observation", BigDecimal.class)).isEqualByComparingTo("1.99");
    }

    @Test
    void eachObservationTheOkRowKeepsOutIsLoggedWithItsIdentity() {
        writer.write(List.of(price(outlet, DAY, new BigDecimal("1.99"))));
        Logger logger = (Logger) LoggerFactory.getLogger(PriceObservationWriter.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            writer.write(List.of(price(outlet, DAY, null), price(outlet, DAY.plusDays(1), null)));
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list).singleElement().satisfies(event -> assertThat(event.getFormattedMessage())
                .contains(retailerProduct.toString(), outlet.toString(), DAY.toString()));
    }

    @Test
    void anUnavailableOnAnotherDayIsStillWritten() {
        writer.write(List.of(price(outlet, DAY, new BigDecimal("1.99"))));

        int written = writer.write(List.of(price(outlet, DAY.plusDays(1), null)));

        assertThat(written).isEqualTo(1);
        assertThat(rowCount()).isEqualTo(2);
    }

    @Test
    void moneyAtTheColumnLimitsAndOddScalesRoundTripExactly() {
        writer.write(List.of(new PriceObservationDto(retailerProduct, outlet, DAY, FETCHED, run, null,
                new BigDecimal("99999999.99"), new BigDecimal("1E+2"), new BigDecimal("1.500"),
                new BigDecimal("99999999.9999"), new BigDecimal("9999999.999"), "KG",
                null, null, null, null, null, null, null, null, null)));

        assertThat(jdbc.queryForObject("SELECT price FROM price_observation", BigDecimal.class)).isEqualByComparingTo("99999999.99");
        assertThat(jdbc.queryForObject("SELECT regular_price FROM price_observation", BigDecimal.class)).isEqualByComparingTo("100.00");
        assertThat(jdbc.queryForObject("SELECT omnibus_price FROM price_observation", BigDecimal.class)).isEqualByComparingTo("1.50");
        assertThat(jdbc.queryForObject("SELECT source_unit_price FROM price_observation", BigDecimal.class)).isEqualByComparingTo("99999999.9999");
        assertThat(jdbc.queryForObject("SELECT source_unit_quantity FROM price_observation", BigDecimal.class)).isEqualByComparingTo("9999999.999");
    }

    @Test
    void textFieldsAreStoredVerbatimIncludingUmlautsWhitespaceAndEmptyString() {
        writer.write(List.of(new PriceObservationDto(retailerProduct, outlet, DAY, FETCHED, run, null,
                new BigDecimal("1.99"), null, null, null, null, " Stück ",
                null, null, null, null, null, "", null, null, null)));

        assertThat(jdbc.queryForObject("SELECT source_unit FROM price_observation", String.class)).isEqualTo(" Stück ");
        assertThat(jdbc.queryForObject("SELECT price_reduction_reason FROM price_observation", String.class)).isEqualTo("");
    }

    @Test
    void fetchedAtKeepsMicrosecondPrecisionAcrossTheViennaMidnight() {
        Instant lateUtc = Instant.parse("2026-12-12T23:30:00.123456Z");

        writer.write(List.of(new PriceObservationDto(retailerProduct, outlet, DAY, lateUtc, run, null,
                new BigDecimal("1.99"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null)));

        OffsetDateTime stored = jdbc.queryForObject("SELECT fetched_at FROM price_observation", OffsetDateTime.class);
        assertThat(stored.toInstant()).isEqualTo(lateUtc);
        assertThat(jdbc.queryForObject("SELECT observed_on FROM price_observation", LocalDate.class)).isEqualTo(DAY);
    }

    @Test
    void aReUpsertDoesNotWipeAUnitPriceComputedLater() {
        writer.write(List.of(price(outlet, DAY, new BigDecimal("1.99"))));
        jdbc.update("UPDATE price_observation SET unit_price = 7.9600");

        writer.write(List.of(price(outlet, DAY, new BigDecimal("1.99"))));

        assertThat(jdbc.queryForObject("SELECT unit_price FROM price_observation", BigDecimal.class))
                .isEqualByComparingTo("7.9600");
    }

    @Test
    void concurrentWritersOfTheSameKeyEndWithOneRowAndNoError() throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                BigDecimal p = new BigDecimal("1." + (10 + i));
                results.add(pool.submit(() -> {
                    start.await();
                    return writer.write(List.of(price(outlet, DAY, p)));
                }));
            }
            start.countDown();
            for (Future<Integer> f : results) {
                assertThat(f.get()).isEqualTo(1);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(rowCount()).isEqualTo(1);
    }

    private PriceObservationDto price(UUID outletId, LocalDate day, BigDecimal price) {
        return new PriceObservationDto(retailerProduct, outletId, day, FETCHED, run, null,
                price, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);
    }

    private UUID id(String sql, Object... args) {
        return jdbc.queryForObject(sql, UUID.class, args);
    }

    private long rowCount() {
        return jdbc.queryForObject("SELECT count(*) FROM price_observation", Long.class);
    }

    private static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    private static String messages(Throwable e) {
        StringBuilder all = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            all.append(t.getMessage()).append('\n');
        }
        return all.toString();
    }
}
