package com.antdevrealm.pricer_backend.catalog;

import com.antdevrealm.pricer_backend.EntityMappingAssertions;
import com.antdevrealm.pricer_backend.TestcontainersConfiguration;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class ProductEntityTest {

    @Autowired
    EntityManager em;

    private CategoryEntity category() {
        CategoryEntity c = new CategoryEntity("butter");
        em.persist(c);
        return c;
    }

    @Test
    void constructorRejectsNullRequiredFields() {
        CategoryEntity c = new CategoryEntity("butter");

        assertThatNullPointerException().isThrownBy(() -> new ProductEntity(null, "Butter", c, UnitType.WEIGHT)).withMessage("slug");
        assertThatNullPointerException().isThrownBy(() -> new ProductEntity("butter", null, c, UnitType.WEIGHT)).withMessage("name");
        assertThatNullPointerException().isThrownBy(() -> new ProductEntity("butter", "Butter", null, UnitType.WEIGHT)).withMessage("category");
        assertThatNullPointerException().isThrownBy(() -> new ProductEntity("butter", "Butter", c, null)).withMessage("unitType");
    }

    @Test
    void requiredSettersRejectNull() {
        ProductEntity p = new ProductEntity("butter", "Butter", new CategoryEntity("butter"), UnitType.WEIGHT);

        assertThatNullPointerException().isThrownBy(() -> p.setName(null));
        assertThatNullPointerException().isThrownBy(() -> p.setCategory(null));
    }

    @Test
    void eanIsNullableOnTheInstance() {
        ProductEntity p = new ProductEntity("butter", "Butter", new CategoryEntity("butter"), UnitType.WEIGHT);
        p.setEan("9001234567890");
        p.setEan(null);

        assertThat(p.getEan()).isNull();
    }

    @Test
    void mappingFollowsIssueCriteria() throws Exception {
        EntityMappingAssertions.assertUuidGeneratedId(ProductEntity.class);
        EntityMappingAssertions.assertNoCollectionFields(ProductEntity.class);
        EntityMappingAssertions.assertEqualsAndHashCodeInherited(ProductEntity.class);
        EntityMappingAssertions.assertAllManyToOneAreLazy(ProductEntity.class);
        EntityMappingAssertions.assertEnumFieldsAreStrings(ProductEntity.class);
        EntityMappingAssertions.assertNoPrimitiveFieldsExcept(ProductEntity.class);
    }

    @ParameterizedTest
    @EnumSource(UnitType.class)
    void unitTypeIsStoredAsEnumNameText(UnitType type) {
        ProductEntity p = new ProductEntity("p-" + type, "P", category(), type);
        em.persist(p);
        em.flush();

        Object stored = em.createNativeQuery("select unit_type from product where id = :id")
                .setParameter("id", p.getId()).getSingleResult();

        assertThat(stored).isEqualTo(type.name());
    }

    @Test
    void unitTypeEnumSetMatchesDatabaseCheckConstraint() {
        assertThat(UnitType.values()).extracting(Enum::name).containsExactlyInAnyOrder("WEIGHT", "VOLUME", "PIECE");
    }

    @Test
    void persistedProductRoundTripsEveryColumn() {
        CategoryEntity c = category();
        ProductEntity p = new ProductEntity("vollmilch", "Vollmilch 3,5%", c, UnitType.VOLUME);
        p.setEan("9001234567890");
        em.persist(p);
        em.flush();
        em.clear();

        ProductEntity loaded = em.find(ProductEntity.class, p.getId());

        assertThat(loaded.getSlug()).isEqualTo("vollmilch");
        assertThat(loaded.getName()).isEqualTo("Vollmilch 3,5%");
        assertThat(loaded.getUnitType()).isEqualTo(UnitType.VOLUME);
        assertThat(loaded.getEan()).isEqualTo("9001234567890");
        assertThat(loaded.getCreatedAt()).isCloseTo(Instant.now(), within(5, ChronoUnit.MINUTES));
    }

    @Test
    void eanWithLeadingZerosSurvivesAsText() {
        ProductEntity p = new ProductEntity("p", "P", category(), UnitType.PIECE);
        p.setEan("0012345678905");
        em.persist(p);
        em.flush();
        em.clear();

        assertThat(em.find(ProductEntity.class, p.getId()).getEan()).isEqualTo("0012345678905");
    }

    @Test
    void categoryAssociationIsLazy() {
        ProductEntity p = new ProductEntity("p", "P", category(), UnitType.PIECE);
        em.persist(p);
        em.flush();
        em.clear();

        ProductEntity loaded = em.find(ProductEntity.class, p.getId());

        assertThat(Hibernate.isInitialized(loaded.getCategory())).isFalse();
        assertThat(loaded.getCategory().getSlug()).isEqualTo("butter");
    }

    @Test
    void persistRejectsDuplicateSlug() {
        CategoryEntity c = category();
        em.persist(new ProductEntity("butter", "Butter A", c, UnitType.WEIGHT));
        em.persist(new ProductEntity("butter", "Butter B", c, UnitType.WEIGHT));

        assertThatThrownBy(em::flush).isInstanceOf(PersistenceException.class);
    }

    @Test
    void persistRejectsDuplicateEanWhenPresent() {
        CategoryEntity c = category();
        ProductEntity a = new ProductEntity("a", "A", c, UnitType.WEIGHT);
        ProductEntity b = new ProductEntity("b", "B", c, UnitType.WEIGHT);
        a.setEan("9001234567890");
        b.setEan("9001234567890");
        em.persist(a);
        em.persist(b);

        assertThatThrownBy(em::flush).isInstanceOf(PersistenceException.class);
    }

    @Test
    void persistAllowsManyProductsWithNullEan() {
        CategoryEntity c = category();
        em.persist(new ProductEntity("a", "A", c, UnitType.WEIGHT));
        em.persist(new ProductEntity("b", "B", c, UnitType.WEIGHT));
        em.persist(new ProductEntity("c", "C", c, UnitType.WEIGHT));

        em.flush();
    }

    @Test
    void persistRejectsProductWithUnpersistedCategory() {
        ProductEntity p = new ProductEntity("p", "P", new CategoryEntity("ghost"), UnitType.PIECE);

        assertThatThrownBy(() -> {
            em.persist(p);
            em.flush();
        }).isInstanceOf(RuntimeException.class);
    }

    @Test
    void databaseRejectsUnknownUnitTypeText() {
        ProductEntity p = new ProductEntity("p", "P", category(), UnitType.PIECE);
        em.persist(p);
        em.flush();

        assertThatThrownBy(() -> em.createNativeQuery("update product set unit_type = 'LITER' where id = :id")
                .setParameter("id", p.getId()).executeUpdate()).isInstanceOf(PersistenceException.class);
    }

    @Test
    void changedEanAndCategoryAreWrittenOnFlush() {
        CategoryEntity butter = category();
        CategoryEntity milch = new CategoryEntity("milch");
        em.persist(milch);
        ProductEntity p = new ProductEntity("p", "P", butter, UnitType.PIECE);
        em.persist(p);
        em.flush();

        p.setCategory(milch);
        p.setEan("9001234567890");
        p.setName("P neu");
        em.flush();
        em.clear();

        ProductEntity loaded = em.find(ProductEntity.class, p.getId());
        assertThat(loaded.getCategory().getId()).isEqualTo(milch.getId());
        assertThat(loaded.getEan()).isEqualTo("9001234567890");
        assertThat(loaded.getName()).isEqualTo("P neu");
    }
}
