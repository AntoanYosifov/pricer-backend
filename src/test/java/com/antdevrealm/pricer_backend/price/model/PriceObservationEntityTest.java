package com.antdevrealm.pricer_backend.price.model;

import com.antdevrealm.pricer_backend.EntityMappingAssertions;
import com.antdevrealm.pricer_backend.TestcontainersConfiguration;
import com.antdevrealm.pricer_backend.catalog.model.CategoryEntity;
import com.antdevrealm.pricer_backend.catalog.model.OutletEntity;
import com.antdevrealm.pricer_backend.catalog.model.ProductEntity;
import com.antdevrealm.pricer_backend.catalog.model.RetailerEntity;
import com.antdevrealm.pricer_backend.catalog.model.RetailerProductEntity;
import com.antdevrealm.pricer_backend.catalog.model.UnitType;
import com.antdevrealm.pricer_backend.ingestion.model.IngestionRunEntity;
import com.antdevrealm.pricer_backend.ingestion.model.IngestionRunKind;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import org.hibernate.Hibernate;
import org.hibernate.HibernateException;
import org.hibernate.query.sqm.InterpretationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * price_observation is written ONLY by native SQL (the M2 upsert), so every row here is inserted with
 * plain JDBC on the test's own transaction, and the entity is exercised purely as a read model.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class PriceObservationEntityTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 29);
    private static final Instant FETCHED = Instant.parse("2026-11-29T05:01:02.345678Z");

    @Autowired
    EntityManager em;

    @Autowired
    JdbcTemplate jdbc;

    RetailerEntity spar;
    OutletEntity outlet;
    RetailerProductEntity sku;

    @BeforeEach
    void persistParents() {
        spar = new RetailerEntity("spar", "SPAR", "https://www.spar.at");
        em.persist(spar);
        outlet = new OutletEntity(spar, "8999", "National", true);
        em.persist(outlet);
        CategoryEntity cat = new CategoryEntity("butter");
        em.persist(cat);
        ProductEntity butter = new ProductEntity("butter", "Butter", cat, UnitType.WEIGHT);
        em.persist(butter);
        sku = new RetailerProductEntity(spar, butter, "1234567", "https://www.interspar.at/p/1");
        em.persist(sku);
        em.flush();
    }

    /** Minimal valid OK row; callers override or add columns. A null value omits the column (DB default / NULL). */
    private Map<String, Object> okRow() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("retailer_product_id", sku.getId());
        m.put("outlet_id", outlet.getId());
        m.put("observed_on", DAY);
        m.put("fetched_at", FETCHED);
        m.put("status", "OK");
        m.put("price", new BigDecimal("1.70"));
        return m;
    }

    private UUID insert(Map<String, Object> row) {
        List<String> cols = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getValue() == null) {
                continue;
            }
            cols.add(e.getKey());
            Object v = e.getValue();
            if (v instanceof Instant i) {
                v = OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
            }
            args.add(v);
        }
        String sql = "insert into price_observation (" + String.join(", ", cols) + ") values ("
                + String.join(", ", cols.stream().map(c -> "?").toList()) + ") returning id";
        return jdbc.queryForObject(sql, UUID.class, args.toArray());
    }

    private PriceObservationEntity load(UUID id) {
        em.flush();
        em.clear();
        return em.find(PriceObservationEntity.class, id);
    }

    private PriceObservationEntity newInstanceViaReflection() throws Exception {
        Constructor<PriceObservationEntity> c = PriceObservationEntity.class.getDeclaredConstructor();
        c.setAccessible(true);
        return c.newInstance();
    }

    // ---- mapping contract (issue #12 acceptance criteria) --------------------------------------

    @Test
    void mappingFollowsIssueCriteria() throws Exception {
        EntityMappingAssertions.assertPlainIdAndImmutable(PriceObservationEntity.class);
        EntityMappingAssertions.assertNoCollectionFields(PriceObservationEntity.class);
        EntityMappingAssertions.assertEqualsAndHashCodeInherited(PriceObservationEntity.class);
        EntityMappingAssertions.assertAllManyToOneAreLazy(PriceObservationEntity.class);
        EntityMappingAssertions.assertEnumFieldsAreStrings(PriceObservationEntity.class);
        EntityMappingAssertions.assertNoPrimitiveFieldsExcept(PriceObservationEntity.class);
    }

    @Test
    void ingestionRunIsAPlainUuidNotAnAssociationBecauseDependenciesFlowOneWay() throws Exception {
        Field f = PriceObservationEntity.class.getDeclaredField("ingestionRunId");

        assertThat(f.getType()).isEqualTo(UUID.class);
        assertThat(f.isAnnotationPresent(jakarta.persistence.ManyToOne.class)).isFalse();
    }

    @Test
    void entityExposesNoSettersSoNothingCanMutateARowInMemory() {
        List<String> setters = Arrays.stream(PriceObservationEntity.class.getMethods())
                .filter(m -> m.getName().startsWith("set") && !Modifier.isStatic(m.getModifiers()))
                .map(Method::getName).toList();

        assertThat(setters).isEmpty();
    }

    @Test
    void statusEnumSetMatchesDatabaseCheckConstraint() {
        assertThat(PriceObservationStatus.values()).extracting(Enum::name).containsExactlyInAnyOrder("OK", "UNAVAILABLE");
    }

    // ---- write side must fail, not insert -------------------------------------------------------

    @Test
    void persistingANewEntityFailsLoudlyAndInsertsNothing() throws Exception {
        PriceObservationEntity accidental = newInstanceViaReflection();

        assertThatThrownBy(() -> {
            em.persist(accidental);
            em.flush();
        }).isInstanceOf(RuntimeException.class);

        Number rows = jdbc.queryForObject("select count(*) from price_observation", Number.class);
        assertThat(rows.intValue()).isZero();
    }

    @Test
    void mergingANewEntityFailsLoudlyAndInsertsNothing() throws Exception {
        PriceObservationEntity accidental = newInstanceViaReflection();

        assertThatThrownBy(() -> {
            em.merge(accidental);
            em.flush();
        }).isInstanceOf(RuntimeException.class);

        Number rows = jdbc.queryForObject("select count(*) from price_observation", Number.class);
        assertThat(rows.intValue()).isZero();
    }

    @Test
    void inMemoryMutationOfALoadedRowIsNeverWrittenBack() throws Exception {
        UUID id = insert(okRow());
        PriceObservationEntity loaded = load(id);

        Field price = PriceObservationEntity.class.getDeclaredField("price");
        price.setAccessible(true);
        price.set(loaded, new BigDecimal("99.99"));
        Field status = PriceObservationEntity.class.getDeclaredField("status");
        status.setAccessible(true);
        status.set(loaded, PriceObservationStatus.UNAVAILABLE);
        em.flush();

        BigDecimal stored = jdbc.queryForObject("select price from price_observation where id = ?", BigDecimal.class, id);
        String storedStatus = jdbc.queryForObject("select status from price_observation where id = ?", String.class, id);
        assertThat(stored).isEqualByComparingTo("1.70");
        assertThat(storedStatus).isEqualTo("OK");
    }

    @Test
    void bulkJpqlUpdateOfTheImmutableEntityIsRejected() {
        insert(okRow());

        assertThatThrownBy(() -> em.createQuery(
                "update PriceObservationEntity p set p.price = 0").executeUpdate())
                .isExactlyInstanceOf(InterpretationException.class)
                .cause()
                .isExactlyInstanceOf(HibernateException.class)
                .hasMessageContaining("attempts to update an immutable entity");

        BigDecimal stored = jdbc.queryForObject("select price from price_observation", BigDecimal.class);
        assertThat(stored).isEqualByComparingTo("1.70");
    }

    // ---- read side -----------------------------------------------------------------------------

    @Test
    void fullyPopulatedRowMapsEveryColumn() {
        UUID runId = jdbc.queryForObject(
                "insert into ingestion_run (retailer_id, kind, status, started_at) values (?, 'PRICE', 'RUNNING', now()) returning id",
                UUID.class, spar.getId());
        Map<String, Object> row = okRow();
        row.put("ingestion_run_id", runId);
        row.put("source_price_date", LocalDate.of(2026, 11, 28));
        row.put("regular_price", new BigDecimal("2.10"));
        row.put("omnibus_price", new BigDecimal("1.99"));
        row.put("unit_price", new BigDecimal("6.8000"));
        row.put("source_unit_price", new BigDecimal("6.8000"));
        row.put("source_unit_quantity", new BigDecimal("1.000"));
        row.put("source_unit", "KG");
        row.put("on_promotion", true);
        row.put("has_promotion_price", true);
        row.put("everyday_low_price", false);
        row.put("price_reduced", true);
        row.put("price_reduced_since", LocalDate.of(2026, 11, 20));
        row.put("price_reduction_reason", "AKTION");
        row.put("multibuy_discount", false);
        row.put("percentage_discount", true);
        row.put("app_voucher", false);
        UUID id = insert(row);

        PriceObservationEntity e = load(id);

        assertThat(e.getId()).isEqualTo(id);
        assertThat(e.getObservedOn()).isEqualTo(DAY);
        assertThat(e.getFetchedAt()).isEqualTo(FETCHED);
        assertThat(e.getIngestionRunId()).isEqualTo(runId);
        assertThat(e.getSourcePriceDate()).isEqualTo(LocalDate.of(2026, 11, 28));
        assertThat(e.getStatus()).isEqualTo(PriceObservationStatus.OK);
        assertThat(e.getPrice()).isEqualByComparingTo("1.70");
        assertThat(e.getRegularPrice()).isEqualByComparingTo("2.10");
        assertThat(e.getOmnibusPrice()).isEqualByComparingTo("1.99");
        assertThat(e.getUnitPrice()).isEqualByComparingTo("6.8");
        assertThat(e.getSourceUnitPrice()).isEqualByComparingTo("6.8");
        assertThat(e.getSourceUnitQuantity()).isEqualByComparingTo("1");
        assertThat(e.getSourceUnit()).isEqualTo("KG");
        assertThat(e.getOnPromotion()).isTrue();
        assertThat(e.getHasPromotionPrice()).isTrue();
        assertThat(e.getEverydayLowPrice()).isFalse();
        assertThat(e.getPriceReduced()).isTrue();
        assertThat(e.getPriceReducedSince()).isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(e.getPriceReductionReason()).isEqualTo("AKTION");
        assertThat(e.getMultibuyDiscount()).isFalse();
        assertThat(e.getPercentageDiscount()).isTrue();
        assertThat(e.getAppVoucher()).isFalse();
    }

    @Test
    void moneyAndUnitPriceKeepTheDatabaseScale() {
        Map<String, Object> row = okRow();
        row.put("price", new BigDecimal("1.7"));
        row.put("regular_price", new BigDecimal("2"));
        row.put("omnibus_price", new BigDecimal("1.5"));
        row.put("unit_price", new BigDecimal("6.8"));
        row.put("source_unit_price", new BigDecimal("6.8"));
        row.put("source_unit_quantity", new BigDecimal("0.25"));

        PriceObservationEntity e = load(insert(row));

        assertThat(e.getPrice().scale()).isEqualTo(2);
        assertThat(e.getRegularPrice().scale()).isEqualTo(2);
        assertThat(e.getOmnibusPrice().scale()).isEqualTo(2);
        assertThat(e.getUnitPrice().scale()).isEqualTo(4);
        assertThat(e.getSourceUnitPrice().scale()).isEqualTo(4);
        assertThat(e.getSourceUnitQuantity().scale()).isEqualTo(3);
        assertThat(e.getPrice()).isEqualTo(new BigDecimal("1.70"));
    }

    @Test
    void promoFlagsTheRetailerDoesNotExposeStayNullAndNeverBecomeFalse() {
        PriceObservationEntity e = load(insert(okRow()));

        assertThat(e.getOnPromotion()).isNull();
        assertThat(e.getHasPromotionPrice()).isNull();
        assertThat(e.getEverydayLowPrice()).isNull();
        assertThat(e.getPriceReduced()).isNull();
        assertThat(e.getMultibuyDiscount()).isNull();
        assertThat(e.getPercentageDiscount()).isNull();
        assertThat(e.getAppVoucher()).isNull();
    }

    @Test
    void absentComparisonPriceAndOptionalColumnsStayNullNotZero() {
        PriceObservationEntity e = load(insert(okRow()));

        assertThat(e.getRegularPrice()).isNull();
        assertThat(e.getOmnibusPrice()).isNull();
        assertThat(e.getUnitPrice()).isNull();
        assertThat(e.getSourceUnitPrice()).isNull();
        assertThat(e.getSourceUnitQuantity()).isNull();
        assertThat(e.getSourceUnit()).isNull();
        assertThat(e.getSourcePriceDate()).isNull();
        assertThat(e.getPriceReducedSince()).isNull();
        assertThat(e.getPriceReductionReason()).isNull();
        assertThat(e.getIngestionRunId()).isNull();
    }

    @Test
    void unavailableRowLoadsWithNullPriceNotZero() {
        Map<String, Object> row = okRow();
        row.put("status", "UNAVAILABLE");
        row.put("price", null);

        PriceObservationEntity e = load(insert(row));

        assertThat(e.getStatus()).isEqualTo(PriceObservationStatus.UNAVAILABLE);
        assertThat(e.getPrice()).isNull();
    }

    @Test
    void zeroPriceIsAValidOkPriceAndDistinctFromAGap() {
        Map<String, Object> row = okRow();
        row.put("price", new BigDecimal("0.00"));

        PriceObservationEntity e = load(insert(row));

        assertThat(e.getStatus()).isEqualTo(PriceObservationStatus.OK);
        assertThat(e.getPrice()).isNotNull().isEqualByComparingTo("0");
    }

    @ParameterizedTest
    @EnumSource(PriceObservationStatus.class)
    void statusIsReadFromEnumNameText(PriceObservationStatus status) {
        Map<String, Object> row = okRow();
        row.put("status", status.name());
        row.put("price", status == PriceObservationStatus.OK ? new BigDecimal("1.00") : null);

        assertThat(load(insert(row)).getStatus()).isEqualTo(status);
    }

    @Test
    void rowInsertedWithoutIdGetsADatabaseGeneratedUuidTheEntityCanLoad() {
        UUID id = insert(okRow());

        assertThat(id).isNotNull();
        assertThat(load(id).getId()).isEqualTo(id);
    }

    @Test
    void fetchedAtKeepsMicrosecondPrecisionAndNoTimezoneShift() {
        PriceObservationEntity e = load(insert(okRow()));

        assertThat(e.getFetchedAt()).isEqualTo(FETCHED);
    }

    @Test
    void observedOnIsADateAndSurvivesTheEuropeanDstChangeDay() {
        Map<String, Object> row = okRow();
        row.put("observed_on", LocalDate.of(2026, 3, 29));

        assertThat(load(insert(row)).getObservedOn()).isEqualTo(LocalDate.of(2026, 3, 29));
    }

    @Test
    void retailerProductAndOutletAssociationsAreLazy() {
        PriceObservationEntity e = load(insert(okRow()));

        assertThat(Hibernate.isInitialized(e.getRetailerProduct())).isFalse();
        assertThat(Hibernate.isInitialized(e.getOutlet())).isFalse();
        assertThat(e.getRetailerProduct().getExternalId()).isEqualTo("1234567");
        assertThat(e.getOutlet().getExternalCode()).isEqualTo("8999");
    }

    @Test
    void loadedAssociationsPointAtTheRightParents() {
        PriceObservationEntity e = load(insert(okRow()));

        assertThat(e.getRetailerProduct().getId()).isEqualTo(sku.getId());
        assertThat(e.getOutlet().getId()).isEqualTo(outlet.getId());
    }

    // ---- the database as the authority (constraints written by the native upsert) ---------------

    @Test
    void duplicateProductOutletDayIsRejected() {
        insert(okRow());

        assertThatThrownBy(() -> insert(okRow())).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void sameProductAndOutletOnAnotherDayIsAllowed() {
        insert(okRow());
        Map<String, Object> next = okRow();
        next.put("observed_on", DAY.plusDays(1));

        insert(next);
    }

    @Test
    void sameProductAndDayAtAnotherOutletIsAllowed() {
        insert(okRow());
        OutletEntity local = new OutletEntity(spar, "1234", "Local", false);
        em.persist(local);
        em.flush();
        Map<String, Object> other = okRow();
        other.put("outlet_id", local.getId());

        insert(other);
    }

    @Test
    void okStatusWithoutPriceIsRejected() {
        Map<String, Object> row = okRow();
        row.put("price", null);

        assertThatThrownBy(() -> insert(row)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void unavailableStatusWithAPriceIsRejected() {
        Map<String, Object> row = okRow();
        row.put("status", "UNAVAILABLE");

        assertThatThrownBy(() -> insert(row)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void unknownStatusTextIsRejected() {
        Map<String, Object> row = okRow();
        row.put("status", "ok");

        assertThatThrownBy(() -> insert(row)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void negativePriceIsRejected() {
        Map<String, Object> row = okRow();
        row.put("price", new BigDecimal("-0.01"));

        assertThatThrownBy(() -> insert(row)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void negativeRegularPriceIsRejected() {
        Map<String, Object> row = okRow();
        row.put("regular_price", new BigDecimal("-1.00"));

        assertThatThrownBy(() -> insert(row)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void negativeOmnibusPriceIsRejected() {
        Map<String, Object> row = okRow();
        row.put("omnibus_price", new BigDecimal("-1.00"));

        assertThatThrownBy(() -> insert(row)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void missingObservedOnIsRejected() {
        Map<String, Object> row = okRow();
        row.put("observed_on", null);

        assertThatThrownBy(() -> insert(row)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void missingFetchedAtIsRejected() {
        Map<String, Object> row = okRow();
        row.put("fetched_at", null);

        assertThatThrownBy(() -> insert(row)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void unknownRetailerProductReferenceIsRejected() {
        Map<String, Object> badSku = okRow();
        badSku.put("retailer_product_id", UUID.randomUUID());
        assertThatThrownBy(() -> insert(badSku)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void unknownOutletReferenceIsRejected() {
        Map<String, Object> badOutlet = okRow();
        badOutlet.put("outlet_id", UUID.randomUUID());

        assertThatThrownBy(() -> insert(badOutlet)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void unknownIngestionRunReferenceIsRejected() {
        Map<String, Object> badRun = okRow();
        badRun.put("ingestion_run_id", UUID.randomUUID());

        assertThatThrownBy(() -> insert(badRun)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingRetailerProductWithHistoryIsRejectedBecauseNothingCascades() {
        insert(okRow());

        assertThatThrownBy(() -> em.createNativeQuery("delete from retailer_product where id = :id")
                .setParameter("id", sku.getId()).executeUpdate()).isInstanceOf(PersistenceException.class);
    }

    @Test
    void deletingIngestionRunReferencedByAnObservationIsRejected() {
        IngestionRunEntity run = new IngestionRunEntity(spar, IngestionRunKind.PRICE, FETCHED);
        em.persist(run);
        em.flush();
        Map<String, Object> row = okRow();
        row.put("ingestion_run_id", run.getId());
        insert(row);

        assertThatThrownBy(() -> jdbc.update("delete from ingestion_run where id = ?", run.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
