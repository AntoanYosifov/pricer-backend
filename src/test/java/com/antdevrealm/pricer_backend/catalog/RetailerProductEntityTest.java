package com.antdevrealm.pricer_backend.catalog;

import com.antdevrealm.pricer_backend.EntityMappingAssertions;
import com.antdevrealm.pricer_backend.TestcontainersConfiguration;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class RetailerProductEntityTest {

    private static final Instant REFRESHED = Instant.parse("2026-11-29T10:15:30.123456Z");

    @Autowired
    EntityManager em;

    RetailerEntity spar;
    ProductEntity butter;

    @BeforeEach
    void persistParents() {
        spar = new RetailerEntity("spar", "SPAR", "https://www.spar.at");
        em.persist(spar);
        CategoryEntity cat = new CategoryEntity("butter");
        em.persist(cat);
        butter = new ProductEntity("butter", "Butter", cat, UnitType.WEIGHT);
        em.persist(butter);
    }

    private RetailerProductEntity sku(String externalId) {
        return new RetailerProductEntity(spar, butter, externalId, "https://www.interspar.at/p/" + externalId);
    }

    @Test
    void constructorRejectsNullRequiredFields() {
        assertThatNullPointerException().isThrownBy(() -> new RetailerProductEntity(null, butter, "1", "u")).withMessage("retailer");
        assertThatNullPointerException().isThrownBy(() -> new RetailerProductEntity(spar, null, "1", "u")).withMessage("product");
        assertThatNullPointerException().isThrownBy(() -> new RetailerProductEntity(spar, butter, null, "u")).withMessage("externalId");
        assertThatNullPointerException().isThrownBy(() -> new RetailerProductEntity(spar, butter, "1", null)).withMessage("url");
    }

    @Test
    void requiredSettersRejectNull() {
        RetailerProductEntity rp = sku("1234567");

        assertThatNullPointerException().isThrownBy(() -> rp.setUrl(null));
        assertThatNullPointerException().isThrownBy(() -> rp.setProduct(null));
    }

    @Test
    void mappingFollowsIssueCriteria() throws Exception {
        EntityMappingAssertions.assertUuidGeneratedId(RetailerProductEntity.class);
        EntityMappingAssertions.assertNoCollectionFields(RetailerProductEntity.class);
        EntityMappingAssertions.assertEqualsAndHashCodeInherited(RetailerProductEntity.class);
        EntityMappingAssertions.assertAllManyToOneAreLazy(RetailerProductEntity.class);
        EntityMappingAssertions.assertNoPrimitiveFieldsExcept(RetailerProductEntity.class);
    }

    @Test
    void newSkuHasNoCatalogDataAndNullRefreshTimestamp() {
        RetailerProductEntity rp = sku("1234567");
        em.persist(rp);
        em.flush();
        em.clear();

        RetailerProductEntity loaded = em.find(RetailerProductEntity.class, rp.getId());

        assertThat(loaded.getName()).isNull();
        assertThat(loaded.getBrand()).isNull();
        assertThat(loaded.getPackSize()).isNull();
        assertThat(loaded.getPackUnit()).isNull();
        assertThat(loaded.getBaseFactor()).isNull();
        assertThat(loaded.getCatalogRefreshedAt()).isNull();
        assertThat(loaded.getCreatedAt()).isCloseTo(Instant.now(), within(5, ChronoUnit.MINUTES));
    }

    @Test
    void applyCatalogRoundTripsAllCatalogColumnsWithoutLosingScale() {
        RetailerProductEntity rp = sku("1234567");
        rp.applyCatalog("Österreichische Teebutter", "S-BUDGET", new BigDecimal("0.250"), "KG", new BigDecimal("0.2500"), REFRESHED);
        em.persist(rp);
        em.flush();
        em.clear();

        RetailerProductEntity loaded = em.find(RetailerProductEntity.class, rp.getId());

        assertThat(loaded.getName()).isEqualTo("Österreichische Teebutter");
        assertThat(loaded.getBrand()).isEqualTo("S-BUDGET");
        assertThat(loaded.getPackSize()).isEqualByComparingTo("0.250");
        assertThat(loaded.getPackSize().scale()).isEqualTo(3);
        assertThat(loaded.getPackUnit()).isEqualTo("KG");
        assertThat(loaded.getBaseFactor()).isEqualByComparingTo("0.2500");
        assertThat(loaded.getBaseFactor().scale()).isEqualTo(4);
        assertThat(loaded.getCatalogRefreshedAt()).isEqualTo(REFRESHED);
    }

    @Test
    void applyCatalogIsRepeatableAndTheLastRefreshWins() {
        RetailerProductEntity rp = sku("1234567");
        em.persist(rp);
        rp.applyCatalog("Alt", "A", new BigDecimal("0.500"), "KG", new BigDecimal("0.5000"), REFRESHED);
        em.flush();

        Instant later = REFRESHED.plus(7, ChronoUnit.DAYS);
        rp.applyCatalog("Neu", "B", new BigDecimal("0.250"), "KG", new BigDecimal("0.2500"), later);
        em.flush();
        em.clear();

        RetailerProductEntity loaded = em.find(RetailerProductEntity.class, rp.getId());
        assertThat(loaded.getName()).isEqualTo("Neu");
        assertThat(loaded.getBrand()).isEqualTo("B");
        assertThat(loaded.getPackSize()).isEqualByComparingTo("0.250");
        assertThat(loaded.getCatalogRefreshedAt()).isEqualTo(later);
    }

    @Test
    void applyCatalogAcceptsAbsentOptionalCatalogFields() {
        RetailerProductEntity rp = sku("1234567");

        rp.applyCatalog(null, null, null, null, null, REFRESHED);
        em.persist(rp);
        em.flush();
        em.clear();

        RetailerProductEntity loaded = em.find(RetailerProductEntity.class, rp.getId());
        assertThat(loaded.getPackSize()).isNull();
        assertThat(loaded.getBaseFactor()).isNull();
        assertThat(loaded.getCatalogRefreshedAt()).isEqualTo(REFRESHED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.000", "-0.250", "-1"})
    void applyCatalogRejectsNonPositivePackSize(String packSize) {
        RetailerProductEntity rp = sku("1234567");

        assertThatThrownBy(() -> rp.applyCatalog("n", "b", new BigDecimal(packSize), "KG", new BigDecimal("0.2500"), REFRESHED))
                .isInstanceOf(RuntimeException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.0000", "-0.2500", "-1"})
    void applyCatalogRejectsNonPositiveBaseFactor(String baseFactor) {
        RetailerProductEntity rp = sku("1234567");

        assertThatThrownBy(() -> rp.applyCatalog("n", "b", new BigDecimal("0.250"), "KG", new BigDecimal(baseFactor), REFRESHED))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void applyCatalogRejectedForBadInputLeavesEntityUntouched() {
        RetailerProductEntity rp = sku("1234567");

        assertThatThrownBy(() -> rp.applyCatalog("Name", "Brand", BigDecimal.ZERO, "KG", new BigDecimal("0.2500"), REFRESHED))
                .isInstanceOf(RuntimeException.class);

        assertThat(rp.getName()).as("name must not be half-applied").isNull();
        assertThat(rp.getBrand()).as("brand must not be half-applied").isNull();
        assertThat(rp.getCatalogRefreshedAt()).as("refresh stamp must not claim success").isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1234567", "1234567890123", "0001234", "AB-12 xyz", "0"})
    void externalIdIsAnOpaqueStringAndNeverReformatted(String externalId) {
        RetailerProductEntity rp = sku(externalId);
        em.persist(rp);
        em.flush();
        em.clear();

        assertThat(em.find(RetailerProductEntity.class, rp.getId()).getExternalId()).isEqualTo(externalId);
    }

    @Test
    void retailerAndProductAssociationsAreLazy() {
        RetailerProductEntity rp = sku("1234567");
        em.persist(rp);
        em.flush();
        em.clear();

        RetailerProductEntity loaded = em.find(RetailerProductEntity.class, rp.getId());

        assertThat(Hibernate.isInitialized(loaded.getRetailer())).isFalse();
        assertThat(Hibernate.isInitialized(loaded.getProduct())).isFalse();
    }

    @Test
    void persistRejectsDuplicateExternalIdWithinRetailer() {
        em.persist(sku("1234567"));
        em.persist(sku("1234567"));

        assertThatThrownBy(em::flush).isInstanceOf(PersistenceException.class);
    }

    @Test
    void persistAllowsSameExternalIdForDifferentRetailers() {
        RetailerEntity billa = new RetailerEntity("billa", "BILLA", "https://www.billa.at");
        em.persist(billa);
        em.persist(sku("1234567"));
        em.persist(new RetailerProductEntity(billa, butter, "1234567", "https://www.billa.at/p/1"));

        em.flush();
    }

    @Test
    void persistAllowsManySkusForTheSameCanonicalProduct() {
        em.persist(sku("1111111"));
        em.persist(sku("2222222"));

        em.flush();
    }

    @Test
    void databaseRejectsZeroPackSizeAndBaseFactorWrittenOutsideTheEntity() {
        RetailerProductEntity rp = sku("1234567");
        em.persist(rp);
        em.flush();

        assertThatThrownBy(() -> em.createNativeQuery("update retailer_product set pack_size = 0 where id = :id")
                .setParameter("id", rp.getId()).executeUpdate()).isInstanceOf(PersistenceException.class);
    }

    @Test
    void deletingProductReferencedBySkuIsRejected() {
        em.persist(sku("1234567"));
        em.flush();

        assertThatThrownBy(() -> em.createNativeQuery("delete from product where id = :id")
                .setParameter("id", butter.getId()).executeUpdate()).isInstanceOf(PersistenceException.class);
    }

    @Test
    void reassignedProductAndUrlAreWrittenOnFlush() {
        RetailerProductEntity rp = sku("1234567");
        em.persist(rp);
        em.flush();
        ProductEntity other = new ProductEntity("margarine", "Margarine", butter.getCategory(), UnitType.WEIGHT);
        em.persist(other);

        rp.setProduct(other);
        rp.setUrl("https://www.interspar.at/neu");
        em.flush();
        em.clear();

        RetailerProductEntity loaded = em.find(RetailerProductEntity.class, rp.getId());
        assertThat(loaded.getProduct().getId()).isEqualTo(other.getId());
        assertThat(loaded.getUrl()).isEqualTo("https://www.interspar.at/neu");
    }
}
