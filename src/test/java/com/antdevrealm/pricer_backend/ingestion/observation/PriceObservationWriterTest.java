package com.antdevrealm.pricer_backend.ingestion.observation;

import com.antdevrealm.pricer_backend.IntegrationTest;
import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Truncate, not rollback: the failure tests need to see what a failed batch left behind, and a
// Postgres transaction that saw an error refuses every later query until it rolls back.
@IntegrationTest
class PriceObservationWriterTest {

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
    void insertsANewRowWithEveryColumnAndADatabaseGeneratedId() {
        int written = writer.write(List.of(full(outlet, DAY)));

        assertThat(written).isEqualTo(1);
        StoredRow row = onlyRow();
        assertThat(row.id()).isNotNull();
        assertThat(row.retailerProductId()).isEqualTo(retailerProduct);
        assertThat(row.outletId()).isEqualTo(outlet);
        assertThat(row.observedOn()).isEqualTo(DAY);
        assertThat(row.fetchedAt().toInstant()).isEqualTo(FETCHED);
        assertThat(row.ingestionRunId()).isEqualTo(run);
        assertThat(row.sourcePriceDate()).isEqualTo(DAY.minusDays(1));
        assertThat(row.status()).isEqualTo("OK");
        assertThat(row.price()).isEqualByComparingTo("1.99");
        assertThat(row.regularPrice()).isEqualByComparingTo("2.49");
        assertThat(row.omnibusPrice()).isEqualByComparingTo("1.89");
        assertThat(row.unitPrice()).isNull();
        assertThat(row.sourceUnitPrice()).isEqualByComparingTo("7.96");
        assertThat(row.sourceUnitQuantity()).isEqualByComparingTo("1.000");
        assertThat(row.sourceUnit()).isEqualTo("KG");
        assertThat(row.onPromotion()).isTrue();
        assertThat(row.hasPromotionPrice()).isTrue();
        assertThat(row.everydayLowPrice()).isFalse();
        assertThat(row.priceReduced()).isTrue();
        assertThat(row.priceReducedSince()).isEqualTo(DAY.minusDays(10));
        assertThat(row.priceReductionReason()).isEqualTo("DAUERHAFT");
        assertThat(row.multibuyDiscount()).isFalse();
        assertThat(row.percentageDiscount()).isFalse();
        assertThat(row.appVoucher()).isFalse();
    }

    @Test
    void theSameKeyAgainUpdatesTheRowInPlaceAndNullOverwritesAValue() {
        writer.write(List.of(full(outlet, DAY)));
        UUID firstId = onlyRow().id();
        Instant laterFetch = FETCHED.plusSeconds(3600);

        int written = writer.write(List.of(sparse(outlet, DAY, laterFetch, laterRun, new BigDecimal("2.09"))));

        assertThat(written).isEqualTo(1);
        StoredRow row = onlyRow();
        assertThat(row.id()).isEqualTo(firstId);
        assertThat(row.fetchedAt().toInstant()).isEqualTo(laterFetch);
        assertThat(row.ingestionRunId()).isEqualTo(laterRun);
        assertThat(row.price()).isEqualByComparingTo("2.09");
        assertThat(row.sourcePriceDate()).isNull();
        assertThat(row.regularPrice()).isNull();
        assertThat(row.omnibusPrice()).isNull();
        assertThat(row.sourceUnitPrice()).isNull();
        assertThat(row.sourceUnitQuantity()).isNull();
        assertThat(row.sourceUnit()).isNull();
        assertThat(row.onPromotion()).isNull();
        assertThat(row.hasPromotionPrice()).isNull();
        assertThat(row.everydayLowPrice()).isNull();
        assertThat(row.priceReduced()).isNull();
        assertThat(row.priceReducedSince()).isNull();
        assertThat(row.priceReductionReason()).isNull();
        assertThat(row.multibuyDiscount()).isNull();
        assertThat(row.percentageDiscount()).isNull();
        assertThat(row.appVoucher()).isNull();
    }

    @Test
    void aNullSourceFieldIsStoredAsNullNeverFalseOrZero() {
        writer.write(List.of(sparse(outlet, DAY, FETCHED, run, new BigDecimal("1.99"))));

        Long nonNulls = jdbc.queryForObject("""
                SELECT count(*) FROM price_observation WHERE source_price_date IS NOT NULL
                   OR regular_price IS NOT NULL OR omnibus_price IS NOT NULL OR source_unit_price IS NOT NULL
                   OR source_unit_quantity IS NOT NULL OR source_unit IS NOT NULL OR on_promotion IS NOT NULL
                   OR has_promotion_price IS NOT NULL OR everyday_low_price IS NOT NULL OR price_reduced IS NOT NULL
                   OR price_reduced_since IS NOT NULL OR price_reduction_reason IS NOT NULL
                   OR multibuy_discount IS NOT NULL OR percentage_discount IS NOT NULL OR app_voucher IS NOT NULL
                """, Long.class);
        assertThat(nonNulls).isZero();
    }

    @Test
    void anUnavailableObservationRoundTripsWithoutAPrice() {
        writer.write(List.of(sparse(outlet, DAY, FETCHED, run, null)));

        StoredRow row = onlyRow();
        assertThat(row.status()).isEqualTo("UNAVAILABLE");
        assertThat(row.price()).isNull();
    }

    @Test
    void aPriceAfterAnUnavailableDayTurnsTheRowOk() {
        writer.write(List.of(sparse(outlet, DAY, FETCHED, run, null)));

        writer.write(List.of(sparse(outlet, DAY, FETCHED, laterRun, new BigDecimal("1.99"))));

        StoredRow row = onlyRow();
        assertThat(row.status()).isEqualTo("OK");
        assertThat(row.price()).isEqualByComparingTo("1.99");
    }

    @Test
    void anotherOutletOrAnotherDayIsAnotherRow() {
        int written = writer.write(List.of(
                full(outlet, DAY), full(otherOutlet, DAY), full(outlet, DAY.plusDays(1))));

        assertThat(written).isEqualTo(3);
        assertThat(rowCount()).isEqualTo(3);
    }

    @Test
    void theCountIncludesUpdates() {
        writer.write(List.of(full(outlet, DAY), full(otherOutlet, DAY)));

        int written = writer.write(List.of(full(outlet, DAY), full(otherOutlet, DAY), full(outlet, DAY.plusDays(1))));

        assertThat(written).isEqualTo(3);
        assertThat(rowCount()).isEqualTo(3);
    }

    @Test
    void theSameKeyTwiceInOneBatchLeavesOneRowWithTheLastValues() {
        int written = writer.write(List.of(
                sparse(outlet, DAY, FETCHED, run, new BigDecimal("1.99")),
                sparse(outlet, DAY, FETCHED, run, new BigDecimal("2.19"))));

        assertThat(written).isEqualTo(2);
        assertThat(onlyRow().price()).isEqualByComparingTo("2.19");
    }

    @Test
    void anEmptyListWritesNothingAndReturnsZero() {
        assertThat(writer.write(List.of())).isZero();
        assertThat(rowCount()).isZero();
    }

    @Test
    void anUnknownRetailerProductFailsTheWholeBatchWithAForeignKeyViolation() {
        PriceObservationDto unknown = new PriceObservationDto(UUID.randomUUID(), outlet, DAY, FETCHED, run, null,
                new BigDecimal("1.99"), null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> writer.write(List.of(full(outlet, DAY), unknown)))
                .isInstanceOf(DataAccessException.class)
                .satisfies(e -> assertThat(sqlState(e)).isEqualTo("23503"));
        assertThat(rowCount()).isZero();
    }

    @Test
    void itJoinsTheCallersTransaction() {
        transactions.executeWithoutResult(status -> {
            writer.write(List.of(full(outlet, DAY)));
            status.setRollbackOnly();
        });

        assertThat(rowCount()).isZero();
    }

    @Test
    void aChangedPriceClearsAUnitPriceComputedFromTheOldOne() {
        writer.write(List.of(sparse(outlet, DAY, FETCHED, run, new BigDecimal("1.99"))));
        jdbc.update("UPDATE price_observation SET unit_price = 7.9600");

        writer.write(List.of(sparse(outlet, DAY, FETCHED, laterRun, new BigDecimal("2.49"))));

        assertThat(onlyRow().unitPrice()).isNull();
    }

    @Test
    void aLaterUnavailableTheSameDayKeepsTheOkRowWhole() {
        writer.write(List.of(sparse(outlet, DAY, FETCHED, run, new BigDecimal("1.99"))));
        jdbc.update("UPDATE price_observation SET unit_price = 7.9600");

        writer.write(List.of(sparse(outlet, DAY, FETCHED.plusSeconds(3600), laterRun, null)));

        StoredRow row = onlyRow();
        assertThat(row.status()).isEqualTo("OK");
        assertThat(row.price()).isEqualByComparingTo("1.99");
        assertThat(row.unitPrice()).isEqualByComparingTo("7.9600");
        assertThat(row.ingestionRunId()).isEqualTo(run);
        assertThat(row.fetchedAt().toInstant()).isEqualTo(FETCHED);
    }

    @Test
    void theSamePriceAtAnotherScaleKeepsTheUnitPrice() {
        writer.write(List.of(sparse(outlet, DAY, FETCHED, run, new BigDecimal("1.99"))));
        jdbc.update("UPDATE price_observation SET unit_price = 7.9600");

        writer.write(List.of(sparse(outlet, DAY, FETCHED, laterRun, new BigDecimal("1.990"))));

        assertThat(onlyRow().unitPrice()).isEqualByComparingTo("7.96");
    }

    // One flag TRUE at a time: two flag columns swapped in the SQL or the bindings would show up
    // here, not in a row where several flags carry the same value.
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6})
    void eachPromoFlagIsStoredInItsOwnColumn(int index) {
        Boolean[] flags = {false, false, false, false, false, false, false};
        flags[index] = true;
        writer.write(List.of(new PriceObservationDto(retailerProduct, outlet, DAY, FETCHED, run, null,
                new BigDecimal("1.99"), null, null, null, null, null,
                flags[0], flags[1], flags[2], flags[3], null, null, flags[4], flags[5], flags[6])));

        StoredRow row = onlyRow();
        assertThat(List.of(row.onPromotion(), row.hasPromotionPrice(), row.everydayLowPrice(), row.priceReduced(),
                row.multibuyDiscount(), row.percentageDiscount(), row.appVoucher()))
                .containsExactly(flags);
    }

    private PriceObservationDto full(UUID outletId, LocalDate day) {
        return new PriceObservationDto(retailerProduct, outletId, day, FETCHED, run, DAY.minusDays(1),
                new BigDecimal("1.99"), new BigDecimal("2.49"), new BigDecimal("1.89"),
                new BigDecimal("7.9600"), new BigDecimal("1.000"), "KG",
                true, true, false, true, DAY.minusDays(10), "DAUERHAFT", false, false, false);
    }

    private PriceObservationDto sparse(UUID outletId, LocalDate day, Instant fetched, UUID runId, BigDecimal price) {
        return new PriceObservationDto(retailerProduct, outletId, day, fetched, runId, null,
                price, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null);
    }

    private UUID id(String sql, Object... args) {
        return jdbc.queryForObject(sql, UUID.class, args);
    }

    private long rowCount() {
        return jdbc.queryForObject("SELECT count(*) FROM price_observation", Long.class);
    }

    private StoredRow onlyRow() {
        List<StoredRow> rows = jdbc.query("SELECT * FROM price_observation", PriceObservationWriterTest::map);
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    private static String sqlState(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
        }
        return null;
    }

    private static StoredRow map(ResultSet rs, int rowNum) throws SQLException {
        return new StoredRow(
                rs.getObject("id", UUID.class),
                rs.getObject("retailer_product_id", UUID.class),
                rs.getObject("outlet_id", UUID.class),
                rs.getObject("observed_on", LocalDate.class),
                rs.getObject("fetched_at", OffsetDateTime.class),
                rs.getObject("ingestion_run_id", UUID.class),
                rs.getObject("source_price_date", LocalDate.class),
                rs.getString("status"),
                rs.getBigDecimal("price"),
                rs.getBigDecimal("regular_price"),
                rs.getBigDecimal("omnibus_price"),
                rs.getBigDecimal("unit_price"),
                rs.getBigDecimal("source_unit_price"),
                rs.getBigDecimal("source_unit_quantity"),
                rs.getString("source_unit"),
                rs.getObject("on_promotion", Boolean.class),
                rs.getObject("has_promotion_price", Boolean.class),
                rs.getObject("everyday_low_price", Boolean.class),
                rs.getObject("price_reduced", Boolean.class),
                rs.getObject("price_reduced_since", LocalDate.class),
                rs.getString("price_reduction_reason"),
                rs.getObject("multibuy_discount", Boolean.class),
                rs.getObject("percentage_discount", Boolean.class),
                rs.getObject("app_voucher", Boolean.class));
    }

    private record StoredRow(
            UUID id, UUID retailerProductId, UUID outletId, LocalDate observedOn, OffsetDateTime fetchedAt,
            UUID ingestionRunId, LocalDate sourcePriceDate, String status,
            BigDecimal price, BigDecimal regularPrice, BigDecimal omnibusPrice, BigDecimal unitPrice,
            BigDecimal sourceUnitPrice, BigDecimal sourceUnitQuantity, String sourceUnit,
            Boolean onPromotion, Boolean hasPromotionPrice, Boolean everydayLowPrice,
            Boolean priceReduced, LocalDate priceReducedSince, String priceReductionReason,
            Boolean multibuyDiscount, Boolean percentageDiscount, Boolean appVoucher) {
    }
}
