package com.antdevrealm.pricer_backend.catalog;

import com.antdevrealm.pricer_backend.EntityMappingAssertions;
import com.antdevrealm.pricer_backend.TestcontainersConfiguration;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import org.junit.jupiter.api.Test;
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
class CategoryEntityTest {

    @Autowired
    EntityManager em;

    @Test
    void constructorRejectsNullSlug() {
        assertThatNullPointerException().isThrownBy(() -> new CategoryEntity(null)).withMessage("slug");
    }

    @Test
    void nameIsNullable() {
        CategoryEntity butter = new CategoryEntity("butter");
        butter.setName(null);

        assertThat(butter.getName()).isNull();
    }

    @Test
    void mappingFollowsIssueCriteria() throws Exception {
        EntityMappingAssertions.assertUuidGeneratedId(CategoryEntity.class);
        EntityMappingAssertions.assertNoCollectionFields(CategoryEntity.class);
        EntityMappingAssertions.assertEqualsAndHashCodeInherited(CategoryEntity.class);
        EntityMappingAssertions.assertNoPrimitiveFieldsExcept(CategoryEntity.class);
    }

    @Test
    void nullNameIsStoredAsSqlNullNotEmptyString() {
        CategoryEntity butter = new CategoryEntity("butter");
        em.persist(butter);
        em.flush();

        Object stored = em.createNativeQuery("select name from category where id = :id")
                .setParameter("id", butter.getId()).getSingleResult();

        assertThat(stored).isNull();
    }

    @Test
    void persistedCategoryRoundTripsSlugNameAndCreatedAt() {
        CategoryEntity milch = new CategoryEntity("milch");
        milch.setName("Milch");
        em.persist(milch);
        em.flush();
        em.clear();

        CategoryEntity loaded = em.find(CategoryEntity.class, milch.getId());

        assertThat(loaded.getSlug()).isEqualTo("milch");
        assertThat(loaded.getName()).isEqualTo("Milch");
        assertThat(loaded.getCreatedAt()).isCloseTo(Instant.now(), within(5, ChronoUnit.MINUTES));
    }

    @Test
    void persistRejectsDuplicateSlug() {
        em.persist(new CategoryEntity("butter"));
        em.persist(new CategoryEntity("butter"));

        assertThatThrownBy(em::flush).isInstanceOf(PersistenceException.class);
    }

    @Test
    void settingNameBackToNullIsWrittenOnFlush() {
        CategoryEntity butter = new CategoryEntity("butter");
        butter.setName("Butter");
        em.persist(butter);
        em.flush();

        butter.setName(null);
        em.flush();
        em.clear();

        assertThat(em.find(CategoryEntity.class, butter.getId()).getName()).isNull();
    }

    @Test
    void deletingCategoryReferencedByProductIsRejected() {
        CategoryEntity butter = new CategoryEntity("butter");
        em.persist(butter);
        em.persist(new ProductEntity("butter-250", "Butter", butter, UnitType.WEIGHT));
        em.flush();

        assertThatThrownBy(() -> em.createNativeQuery("delete from category where id = :id")
                .setParameter("id", butter.getId()).executeUpdate()).isInstanceOf(PersistenceException.class);
    }
}
