package com.antdevrealm.pricer_backend;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import org.hibernate.annotations.Immutable;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reflection checks for the acceptance criteria of issue #12 that hold for every entity.
 * Shared so each entity's test pins the same contract without copy-paste drift.
 */
public final class EntityMappingAssertions {

    private EntityMappingAssertions() {
    }

    private static Field[] instanceFields(Class<?> type) {
        return Arrays.stream(type.getDeclaredFields())
                .filter(f -> !Modifier.isStatic(f.getModifiers()) && !f.isSynthetic())
                .toArray(Field[]::new);
    }

    /** "no collection mappings" - associations live on the child side only. */
    public static void assertNoCollectionFields(Class<?> type) {
        for (Field f : instanceFields(type)) {
            assertThat(Collection.class.isAssignableFrom(f.getType()) || Map.class.isAssignableFrom(f.getType()))
                    .as("%s.%s must not be a collection mapping", type.getSimpleName(), f.getName())
                    .isFalse();
        }
    }

    /** "equals/hashCode stay inherited". */
    public static void assertEqualsAndHashCodeInherited(Class<?> type) throws NoSuchMethodException {
        assertThat(type.getMethod("equals", Object.class).getDeclaringClass())
                .as("%s must not override equals", type.getSimpleName()).isEqualTo(Object.class);
        assertThat(type.getMethod("hashCode").getDeclaringClass())
                .as("%s must not override hashCode", type.getSimpleName()).isEqualTo(Object.class);
    }

    /** "@ManyToOne(fetch = LAZY)" on every association. */
    public static void assertAllManyToOneAreLazy(Class<?> type) {
        for (Field f : instanceFields(type)) {
            ManyToOne m = f.getAnnotation(ManyToOne.class);
            if (m != null) {
                assertThat(m.fetch()).as("%s.%s fetch", type.getSimpleName(), f.getName())
                        .isEqualTo(jakarta.persistence.FetchType.LAZY);
            }
        }
    }

    /** "Enum columns map with @Enumerated(EnumType.STRING)" - ORDINAL would silently corrupt on reorder. */
    public static void assertEnumFieldsAreStrings(Class<?> type) {
        for (Field f : instanceFields(type)) {
            if (f.getType().isEnum()) {
                Enumerated e = f.getAnnotation(Enumerated.class);
                assertThat(e).as("%s.%s needs @Enumerated", type.getSimpleName(), f.getName()).isNotNull();
                assertThat(e.value()).as("%s.%s enum type", type.getSimpleName(), f.getName())
                        .isEqualTo(EnumType.STRING);
            }
        }
    }

    /** No primitive (non-nullable) fields except the named ones; no float/double anywhere (money rule). */
    public static void assertNoPrimitiveFieldsExcept(Class<?> type, String... allowed) {
        Set<String> ok = Set.of(allowed);
        for (Field f : instanceFields(type)) {
            assertThat(f.getType()).as("%s.%s must never be float/double", type.getSimpleName(), f.getName())
                    .isNotIn(double.class, float.class, Double.class, Float.class);
            if (f.getType().isPrimitive() && !ok.contains(f.getName())) {
                throw new AssertionError(type.getSimpleName() + "." + f.getName()
                        + " is primitive; nullable columns need the wrapper type");
            }
        }
    }

    /** "@GeneratedValue(strategy = GenerationType.UUID)" on a UUID @Id. */
    public static void assertUuidGeneratedId(Class<?> type) {
        Field id = Arrays.stream(instanceFields(type)).filter(f -> f.isAnnotationPresent(Id.class))
                .findFirst().orElseThrow(() -> new AssertionError(type.getSimpleName() + " has no @Id field"));
        assertThat(id.getType()).isEqualTo(UUID.class);
        GeneratedValue g = id.getAnnotation(GeneratedValue.class);
        assertThat(g).as("%s.id needs @GeneratedValue", type.getSimpleName()).isNotNull();
        assertThat(g.strategy()).isEqualTo(GenerationType.UUID);
    }

    /** PriceObservation: plain @Id UUID, no generator, class is @Immutable. */
    public static void assertPlainIdAndImmutable(Class<?> type) {
        Field id = Arrays.stream(instanceFields(type)).filter(f -> f.isAnnotationPresent(Id.class))
                .findFirst().orElseThrow(() -> new AssertionError(type.getSimpleName() + " has no @Id field"));
        assertThat(id.getType()).isEqualTo(UUID.class);
        assertThat(id.isAnnotationPresent(GeneratedValue.class))
                .as("%s.id must have no generator", type.getSimpleName()).isFalse();
        assertThat(type.isAnnotationPresent(Immutable.class))
                .as("%s must be @Immutable", type.getSimpleName()).isTrue();
    }

    /**
     * created_at is a DB default (now()), and Postgres now() is the transaction start time, so inside the
     * test's transaction it must equal now() exactly. Comparing to the JVM clock would only prove "roughly now".
     */
    public static void assertStampedWithTransactionNow(EntityManager em, Instant createdAt) {
        Instant txStart = (Instant) em.createNativeQuery("select now()", Instant.class).getSingleResult();
        assertThat(createdAt).isEqualTo(txStart);
    }
}
