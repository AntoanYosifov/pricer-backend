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
class RetailerEntityTest {

    @Autowired
    EntityManager em;

    @Test
    void constructorRejectsNullRequiredFields() {
        assertThatNullPointerException().isThrownBy(() -> new RetailerEntity(null, "SPAR", "https://www.spar.at")).withMessage("code");
        assertThatNullPointerException().isThrownBy(() -> new RetailerEntity("spar", null, "https://www.spar.at")).withMessage("name");
        assertThatNullPointerException().isThrownBy(() -> new RetailerEntity("spar", "SPAR", null)).withMessage("websiteUrl");
    }

    @Test
    void settersRejectNull() {
        RetailerEntity spar = new RetailerEntity("spar", "SPAR", "https://www.spar.at");

        assertThatNullPointerException().isThrownBy(() -> spar.setName(null)).withMessage("name");
        assertThatNullPointerException().isThrownBy(() -> spar.setWebsiteUrl(null)).withMessage("websiteUrl");
    }

    @Test
    void mappingFollowsIssueCriteria() throws Exception {
        EntityMappingAssertions.assertUuidGeneratedId(RetailerEntity.class);
        EntityMappingAssertions.assertNoCollectionFields(RetailerEntity.class);
        EntityMappingAssertions.assertEqualsAndHashCodeInherited(RetailerEntity.class);
        EntityMappingAssertions.assertNoPrimitiveFieldsExcept(RetailerEntity.class);
    }

    @Test
    void persistAssignsIdBeforeAnySql() {
        RetailerEntity spar = new RetailerEntity("spar", "SPAR", "https://www.spar.at");

        em.persist(spar);

        assertThat(spar.getId()).isNotNull();
    }

    @Test
    void createdAtIsPopulatedByDatabaseDefaultAfterReload() {
        RetailerEntity spar = new RetailerEntity("spar", "SPAR", "https://www.spar.at");
        em.persist(spar);
        em.flush();
        em.clear();

        RetailerEntity loaded = em.find(RetailerEntity.class, spar.getId());

        assertThat(loaded.getCreatedAt()).isCloseTo(Instant.now(), within(5, ChronoUnit.MINUTES));
    }

    @Test
    void createdAtIsPresentOnTheInstanceRightAfterFlush() {
        RetailerEntity spar = new RetailerEntity("spar", "SPAR", "https://www.spar.at");
        em.persist(spar);
        em.flush();

        assertThat(spar.getCreatedAt()).isNotNull();
    }

    @Test
    void persistRejectsDuplicateCode() {
        em.persist(new RetailerEntity("spar", "SPAR", "https://www.spar.at"));
        em.persist(new RetailerEntity("spar", "SPAR 2", "https://www.spar.at/2"));

        assertThatThrownBy(em::flush).isInstanceOf(PersistenceException.class);
    }

    @Test
    void codeIsCaseSensitiveSoSparAndSparUpperCoexist() {
        em.persist(new RetailerEntity("spar", "SPAR", "https://www.spar.at"));
        em.persist(new RetailerEntity("SPAR", "SPAR", "https://www.spar.at"));

        em.flush();
    }

    @Test
    void mutatedNameAndWebsiteUrlAreWrittenOnFlush() {
        RetailerEntity spar = new RetailerEntity("spar", "SPAR", "https://www.spar.at");
        em.persist(spar);
        em.flush();

        spar.setName("SPAR Österreich");
        spar.setWebsiteUrl("https://www.spar.at/neu");
        em.flush();
        em.clear();

        RetailerEntity loaded = em.find(RetailerEntity.class, spar.getId());
        assertThat(loaded.getName()).isEqualTo("SPAR Österreich");
        assertThat(loaded.getWebsiteUrl()).isEqualTo("https://www.spar.at/neu");
        assertThat(loaded.getCode()).isEqualTo("spar");
    }

    @Test
    void deletingRetailerWithOutletIsRejectedBecauseNothingCascades() {
        RetailerEntity spar = new RetailerEntity("spar", "SPAR", "https://www.spar.at");
        em.persist(spar);
        em.persist(new OutletEntity(spar, "8999", "National", true));
        em.flush();

        assertThatThrownBy(() -> em.createNativeQuery("delete from retailer where id = :id")
                .setParameter("id", spar.getId()).executeUpdate()).isInstanceOf(PersistenceException.class);
    }
}
