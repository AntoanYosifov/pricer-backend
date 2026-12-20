package com.antdevrealm.pricer_backend.price.entity;

import com.antdevrealm.pricer_backend.catalog.entity.OutletEntity;
import com.antdevrealm.pricer_backend.catalog.entity.RetailerProductEntity;
import com.antdevrealm.pricer_backend.price.enums.PriceObservationStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

// Read-only. Rows are written by the native upsert; no generator, so a save() fails loudly.
@Entity
@Immutable
@Table(name = "price_observation")
public class PriceObservationEntity {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "retailer_product_id", nullable = false)
    private RetailerProductEntity retailerProduct;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "outlet_id", nullable = false)
    private OutletEntity outlet;

    @Column(name = "observed_on", nullable = false)
    private LocalDate observedOn;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    @Column(name = "ingestion_run_id")
    private UUID ingestionRunId;

    @Column(name = "source_price_date")
    private LocalDate sourcePriceDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PriceObservationStatus status;

    @Column(precision = 10, scale = 2)
    private BigDecimal price;

    @Column(name = "regular_price", precision = 10, scale = 2)
    private BigDecimal regularPrice;

    @Column(name = "omnibus_price", precision = 10, scale = 2)
    private BigDecimal omnibusPrice;

    @Column(name = "unit_price", precision = 12, scale = 4)
    private BigDecimal unitPrice;

    @Column(name = "source_unit_price", precision = 12, scale = 4)
    private BigDecimal sourceUnitPrice;

    @Column(name = "source_unit_quantity", precision = 10, scale = 3)
    private BigDecimal sourceUnitQuantity;

    @Column(name = "source_unit")
    private String sourceUnit;

    @Column(name = "on_promotion")
    private Boolean onPromotion;

    @Column(name = "has_promotion_price")
    private Boolean hasPromotionPrice;

    @Column(name = "everyday_low_price")
    private Boolean everydayLowPrice;

    @Column(name = "price_reduced")
    private Boolean priceReduced;

    @Column(name = "price_reduced_since")
    private LocalDate priceReducedSince;

    @Column(name = "price_reduction_reason")
    private String priceReductionReason;

    @Column(name = "multibuy_discount")
    private Boolean multibuyDiscount;

    @Column(name = "percentage_discount")
    private Boolean percentageDiscount;

    @Column(name = "app_voucher")
    private Boolean appVoucher;

    protected PriceObservationEntity() {
    }

    public UUID getId() {
        return id;
    }

    public RetailerProductEntity getRetailerProduct() {
        return retailerProduct;
    }

    public OutletEntity getOutlet() {
        return outlet;
    }

    public LocalDate getObservedOn() {
        return observedOn;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }

    public UUID getIngestionRunId() {
        return ingestionRunId;
    }

    public LocalDate getSourcePriceDate() {
        return sourcePriceDate;
    }

    public PriceObservationStatus getStatus() {
        return status;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public BigDecimal getRegularPrice() {
        return regularPrice;
    }

    public BigDecimal getOmnibusPrice() {
        return omnibusPrice;
    }

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public BigDecimal getSourceUnitPrice() {
        return sourceUnitPrice;
    }

    public BigDecimal getSourceUnitQuantity() {
        return sourceUnitQuantity;
    }

    public String getSourceUnit() {
        return sourceUnit;
    }

    public Boolean getOnPromotion() {
        return onPromotion;
    }

    public Boolean getHasPromotionPrice() {
        return hasPromotionPrice;
    }

    public Boolean getEverydayLowPrice() {
        return everydayLowPrice;
    }

    public Boolean getPriceReduced() {
        return priceReduced;
    }

    public LocalDate getPriceReducedSince() {
        return priceReducedSince;
    }

    public String getPriceReductionReason() {
        return priceReductionReason;
    }

    public Boolean getMultibuyDiscount() {
        return multibuyDiscount;
    }

    public Boolean getPercentageDiscount() {
        return percentageDiscount;
    }

    public Boolean getAppVoucher() {
        return appVoucher;
    }
}
