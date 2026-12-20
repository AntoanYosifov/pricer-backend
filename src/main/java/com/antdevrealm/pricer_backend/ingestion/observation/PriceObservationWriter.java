package com.antdevrealm.pricer_backend.ingestion.observation;

import com.antdevrealm.pricer_backend.ingestion.dto.PriceObservationDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Types;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

@Repository
public class PriceObservationWriter {

    private static final Logger log = LoggerFactory.getLogger(PriceObservationWriter.class);

    private static final String UPSERT = """
            INSERT INTO price_observation (
                retailer_product_id, outlet_id, observed_on, fetched_at, ingestion_run_id, source_price_date,
                status, price, regular_price, omnibus_price,
                source_unit_price, source_unit_quantity, source_unit,
                on_promotion, has_promotion_price, everyday_low_price,
                price_reduced, price_reduced_since, price_reduction_reason,
                multibuy_discount, percentage_discount, app_voucher)
            VALUES (
                :retailerProductId, :outletId, :observedOn, :fetchedAt, :ingestionRunId, :sourcePriceDate,
                :status, :price, :regularPrice, :omnibusPrice,
                :sourceUnitPrice, :sourceUnitQuantity, :sourceUnit,
                :onPromotion, :hasPromotionPrice, :everydayLowPrice,
                :priceReduced, :priceReducedSince, :priceReductionReason,
                :multibuyDiscount, :percentageDiscount, :appVoucher)
            ON CONFLICT (retailer_product_id, outlet_id, observed_on) DO UPDATE SET
                unit_price             = CASE WHEN price_observation.price IS DISTINCT FROM EXCLUDED.price
                                              THEN NULL ELSE price_observation.unit_price END,
                fetched_at             = EXCLUDED.fetched_at,
                ingestion_run_id       = EXCLUDED.ingestion_run_id,
                source_price_date      = EXCLUDED.source_price_date,
                status                 = EXCLUDED.status,
                price                  = EXCLUDED.price,
                regular_price          = EXCLUDED.regular_price,
                omnibus_price          = EXCLUDED.omnibus_price,
                source_unit_price      = EXCLUDED.source_unit_price,
                source_unit_quantity   = EXCLUDED.source_unit_quantity,
                source_unit            = EXCLUDED.source_unit,
                on_promotion           = EXCLUDED.on_promotion,
                has_promotion_price    = EXCLUDED.has_promotion_price,
                everyday_low_price     = EXCLUDED.everyday_low_price,
                price_reduced          = EXCLUDED.price_reduced,
                price_reduced_since    = EXCLUDED.price_reduced_since,
                price_reduction_reason = EXCLUDED.price_reduction_reason,
                multibuy_discount      = EXCLUDED.multibuy_discount,
                percentage_discount    = EXCLUDED.percentage_discount,
                app_voucher            = EXCLUDED.app_voucher
            WHERE NOT (price_observation.status = 'OK' AND EXCLUDED.status = 'UNAVAILABLE')
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public PriceObservationWriter(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public int write(List<PriceObservationDto> observations) {
        Objects.requireNonNull(observations, "observations");
        if (observations.isEmpty()) {
            return 0;
        }
        SqlParameterSource[] batch = observations.stream()
                .map(PriceObservationWriter::parameters)
                .toArray(SqlParameterSource[]::new);
        int[] counts = jdbc.batchUpdate(UPSERT, batch);
        int written = 0;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] == 0) {
                PriceObservationDto kept = observations.get(i);
                log.info("UNAVAILABLE for retailer product {} at outlet {} on {} not written: the day already has an OK row",
                        kept.retailerProductId(), kept.outletId(), kept.observedOn());
            }
            written += counts[i];
        }
        return written;
    }

    private static SqlParameterSource parameters(PriceObservationDto o) {
        return new MapSqlParameterSource()
                .addValue("retailerProductId", o.retailerProductId(), Types.OTHER)
                .addValue("outletId", o.outletId(), Types.OTHER)
                .addValue("observedOn", o.observedOn(), Types.DATE)
                .addValue("fetchedAt", o.fetchedAt().atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
                .addValue("ingestionRunId", o.ingestionRunId(), Types.OTHER)
                .addValue("sourcePriceDate", o.sourcePriceDate(), Types.DATE)
                .addValue("status", o.status().name(), Types.VARCHAR)
                .addValue("price", o.price(), Types.NUMERIC)
                .addValue("regularPrice", o.regularPrice(), Types.NUMERIC)
                .addValue("omnibusPrice", o.omnibusPrice(), Types.NUMERIC)
                .addValue("sourceUnitPrice", o.sourceUnitPrice(), Types.NUMERIC)
                .addValue("sourceUnitQuantity", o.sourceUnitQuantity(), Types.NUMERIC)
                .addValue("sourceUnit", o.sourceUnit(), Types.VARCHAR)
                .addValue("onPromotion", o.onPromotion(), Types.BOOLEAN)
                .addValue("hasPromotionPrice", o.hasPromotionPrice(), Types.BOOLEAN)
                .addValue("everydayLowPrice", o.everydayLowPrice(), Types.BOOLEAN)
                .addValue("priceReduced", o.priceReduced(), Types.BOOLEAN)
                .addValue("priceReducedSince", o.priceReducedSince(), Types.DATE)
                .addValue("priceReductionReason", o.priceReductionReason(), Types.VARCHAR)
                .addValue("multibuyDiscount", o.multibuyDiscount(), Types.BOOLEAN)
                .addValue("percentageDiscount", o.percentageDiscount(), Types.BOOLEAN)
                .addValue("appVoucher", o.appVoucher(), Types.BOOLEAN);
    }
}
