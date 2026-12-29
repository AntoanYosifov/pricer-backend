package com.antdevrealm.pricer_backend.catalog.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "retailer_product")
public class RetailerProductEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "retailer_id", nullable = false, updatable = false)
    private RetailerEntity retailer;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false)
    private ProductEntity product;

    @Column(name = "external_id", nullable = false, updatable = false)
    private String externalId;

    @Column(nullable = false)
    private String url;

    @Column
    private String name;

    @Column
    private String brand;

    @Column(name = "pack_size", precision = 10, scale = 3)
    private BigDecimal packSize;

    @Column(name = "pack_unit")
    private String packUnit;

    @Column(name = "base_factor", precision = 10, scale = 4)
    private BigDecimal baseFactor;

    @Column(name = "catalog_refreshed_at")
    private Instant catalogRefreshedAt;

    @Column(name = "removed_from_seed_at")
    private Instant removedFromSeedAt;

    @Generated
    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    protected RetailerProductEntity() {
    }

    public RetailerProductEntity(RetailerEntity retailerEntity, ProductEntity productEntity, String externalId,
                                 String url) {
        this.retailer = Objects.requireNonNull(retailerEntity, "retailer");
        this.product = Objects.requireNonNull(productEntity, "product");
        this.externalId = Objects.requireNonNull(externalId, "externalId");
        this.url = Objects.requireNonNull(url, "url");
    }

    public void applyCatalog(String name, String brand, BigDecimal packSize, String packUnit,
                             BigDecimal baseFactor, Instant refreshedAt) {
        requirePositiveOrNull(packSize, "packSize");
        requirePositiveOrNull(baseFactor, "baseFactor");
        Objects.requireNonNull(refreshedAt, "refreshedAt");

        this.name = name;
        this.brand = brand;
        this.packSize = packSize;
        this.packUnit = packUnit;
        this.baseFactor = baseFactor;
        this.catalogRefreshedAt = refreshedAt;
    }

    public UUID getId() {
        return id;
    }

    public RetailerEntity getRetailer() {
        return retailer;
    }

    public ProductEntity getProduct() {
        return product;
    }

    public void setProduct(ProductEntity productEntity) {
        this.product = Objects.requireNonNull(productEntity, "product");
    }

    public String getExternalId() {
        return externalId;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = Objects.requireNonNull(url, "url");
    }

    public String getName() {
        return name;
    }

    public String getBrand() {
        return brand;
    }

    public BigDecimal getPackSize() {
        return packSize;
    }

    public String getPackUnit() {
        return packUnit;
    }

    public BigDecimal getBaseFactor() {
        return baseFactor;
    }

    public Instant getCatalogRefreshedAt() {
        return catalogRefreshedAt;
    }

    public Instant getRemovedFromSeedAt() {
        return removedFromSeedAt;
    }

    /** Hides it from the API. A second call keeps the first time. */
    public void markRemovedFromSeed(Instant removedAt) {
        if (removedFromSeedAt == null) {
            removedFromSeedAt = Objects.requireNonNull(removedAt, "removedAt");
        }
    }

    public void markInSeed() {
        removedFromSeedAt = null;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    private static BigDecimal requirePositiveOrNull(BigDecimal value, String field) {
        if (value != null && value.signum() <= 0) {
            throw new IllegalArgumentException(field + " must be > 0, was " + value);
        }
        return value;
    }
}
