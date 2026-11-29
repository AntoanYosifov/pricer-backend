package com.antdevrealm.pricer_backend.catalog;

import com.antdevrealm.pricer_backend.EntityMappingAssertions;
import com.antdevrealm.pricer_backend.TestcontainersConfiguration;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import org.hibernate.Hibernate;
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
class OutletEntityTest {

    @Autowired
    EntityManager em;

    private final RetailerEntity spar = new RetailerEntity("spar", "SPAR", "https://www.spar.at");

    @Test
    void constructorRejectsNullRequiredFields() {
        assertThatNullPointerException().isThrownBy(() -> new OutletEntity(null, "8999", "National", true)).withMessage("retailer");
        assertThatNullPointerException().isThrownBy(() -> new OutletEntity(spar, null, "National", true)).withMessage("externalCode");
        assertThatNullPointerException().isThrownBy(() -> new OutletEntity(spar, "8999", null, true)).withMessage("name");
    }

    @Test
    void setNameRejectsNull() {
        OutletEntity national = new OutletEntity(spar, "8999", "National", true);

        assertThatNullPointerException().isThrownBy(() -> national.setName(null)).withMessage("name");
    }

    @Test
    void mappingFollowsIssueCriteria() throws Exception {
        EntityMappingAssertions.assertUuidGeneratedId(OutletEntity.class);
        EntityMappingAssertions.assertNoCollectionFields(OutletEntity.class);
        EntityMappingAssertions.assertEqualsAndHashCodeInherited(OutletEntity.class);
        EntityMappingAssertions.assertAllManyToOneAreLazy(OutletEntity.class);
        EntityMappingAssertions.assertNoPrimitiveFieldsExcept(OutletEntity.class, "isDefault");
    }

    @Test
    void persistedOutletRoundTripsDefaultFlagAndAudit() {
        em.persist(spar);
        OutletEntity national = new OutletEntity(spar, "8999", "National", true);
        OutletEntity local = new OutletEntity(spar, "1234", "Local", false);
        em.persist(national);
        em.persist(local);
        em.flush();
        em.clear();

        OutletEntity loadedNational = em.find(OutletEntity.class, national.getId());
        OutletEntity loadedLocal = em.find(OutletEntity.class, local.getId());

        assertThat(loadedNational.isDefault()).isTrue();
        assertThat(loadedLocal.isDefault()).isFalse();
        assertThat(loadedNational.getExternalCode()).isEqualTo("8999");
        assertThat(loadedNational.getCreatedAt()).isCloseTo(Instant.now(), within(5, ChronoUnit.MINUTES));
    }

    @Test
    void retailerAssociationIsLazy() {
        em.persist(spar);
        OutletEntity national = new OutletEntity(spar, "8999", "National", true);
        em.persist(national);
        em.flush();
        em.clear();

        OutletEntity loaded = em.find(OutletEntity.class, national.getId());

        assertThat(Hibernate.isInitialized(loaded.getRetailer())).isFalse();
        assertThat(loaded.getRetailer().getCode()).isEqualTo("spar");
    }

    @Test
    void persistRejectsSecondDefaultOutletForSameRetailer() {
        em.persist(spar);
        em.persist(new OutletEntity(spar, "8999", "National", true));
        em.persist(new OutletEntity(spar, "1234", "Local", true));

        assertThatThrownBy(em::flush).isInstanceOf(PersistenceException.class);
    }

    @Test
    void persistAllowsOneDefaultPerRetailerAcrossRetailers() {
        RetailerEntity billa = new RetailerEntity("billa", "BILLA", "https://www.billa.at");
        em.persist(spar);
        em.persist(billa);
        em.persist(new OutletEntity(spar, "8999", "National", true));
        em.persist(new OutletEntity(billa, "online", "Online", true));

        em.flush();
    }

    @Test
    void persistAllowsManyNonDefaultOutletsForOneRetailer() {
        em.persist(spar);
        em.persist(new OutletEntity(spar, "8999", "National", true));
        em.persist(new OutletEntity(spar, "1", "A", false));
        em.persist(new OutletEntity(spar, "2", "B", false));
        em.persist(new OutletEntity(spar, "3", "C", false));

        em.flush();
    }

    @Test
    void persistRejectsDuplicateExternalCodeWithinRetailer() {
        em.persist(spar);
        em.persist(new OutletEntity(spar, "8999", "National", true));
        em.persist(new OutletEntity(spar, "8999", "Again", false));

        assertThatThrownBy(em::flush).isInstanceOf(PersistenceException.class);
    }

    @Test
    void persistAllowsSameExternalCodeForDifferentRetailers() {
        RetailerEntity billa = new RetailerEntity("billa", "BILLA", "https://www.billa.at");
        em.persist(spar);
        em.persist(billa);
        em.persist(new OutletEntity(spar, "8999", "National", true));
        em.persist(new OutletEntity(billa, "8999", "Other chain, same code", true));

        em.flush();
    }

    @Test
    void persistRejectsOutletOfUnpersistedRetailer() {
        // spar is transient: the FK target does not exist and nothing cascades
        OutletEntity orphan = new OutletEntity(spar, "8999", "National", true);

        assertThatThrownBy(() -> {
            em.persist(orphan);
            em.flush();
        }).isInstanceOf(RuntimeException.class);
    }

    @Test
    void renamedOutletIsWrittenOnFlush() {
        em.persist(spar);
        OutletEntity national = new OutletEntity(spar, "8999", "National", true);
        em.persist(national);
        em.flush();

        national.setName("Bundesweit");
        em.flush();
        em.clear();

        assertThat(em.find(OutletEntity.class, national.getId()).getName()).isEqualTo("Bundesweit");
    }
}
