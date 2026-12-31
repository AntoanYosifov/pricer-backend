package com.antdevrealm.pricer_backend.catalog.entity;

import com.antdevrealm.pricer_backend.catalog.enums.UnitType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "product")
public class ProductEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, updatable = false)
    private String slug;

    @Column(nullable = false)
    private String name;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "category_id", nullable = false)
    private CategoryEntity category;

    @Enumerated(EnumType.STRING)
    @Column(name = "unit_type", nullable = false, updatable = false)
    private UnitType unitType;

    @Column
    private String ean;

    /** The official food group whose national price index fits this product. Null: none does. */
    @Column(name = "price_index_code")
    private String priceIndexCode;

    @Column(name = "removed_from_seed_at")
    private Instant removedFromSeedAt;

    @Generated
    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    protected ProductEntity() {
    }

    public ProductEntity(String slug, String name, CategoryEntity categoryEntity, UnitType unitType) {
        this.slug = Objects.requireNonNull(slug, "slug");
        this.name = Objects.requireNonNull(name, "name");
        this.category = Objects.requireNonNull(categoryEntity, "category");
        this.unitType = Objects.requireNonNull(unitType, "unitType");
    }

    public UUID getId() {
        return id;
    }

    public String getSlug() {
        return slug;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = Objects.requireNonNull(name, "name");
    }

    public CategoryEntity getCategory() {
        return category;
    }

    public void setCategory(CategoryEntity categoryEntity) {
        this.category = Objects.requireNonNull(categoryEntity, "category");
    }

    public UnitType getUnitType() {
        return unitType;
    }

    public String getEan() {
        return ean;
    }

    public void setEan(String ean) {
        this.ean = ean;
    }

    public String getPriceIndexCode() {
        return priceIndexCode;
    }

    public void setPriceIndexCode(String priceIndexCode) {
        this.priceIndexCode = priceIndexCode;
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
}
