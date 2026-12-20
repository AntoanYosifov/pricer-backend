package com.antdevrealm.pricer_backend;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.function.Predicate;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.codeUnits;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

class ArchitectureTest {

    private static final String ROOT = "com.antdevrealm.pricer_backend";
    private static final String CATALOG = ROOT + ".catalog..";
    private static final String PRICE = ROOT + ".price..";
    private static final String INGESTION = ROOT + ".ingestion..";

    private static final JavaClasses PRODUCTION_CODE = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages(ROOT);

    @Test
    void catalogDependsOnNoOtherCapability() {
        noClasses().that().resideInAPackage(CATALOG)
                .should().dependOnClassesThat().resideInAnyPackage(PRICE, INGESTION)
                .because("dependencies flow ingestion -> price -> catalog. Fix: move the code that needs both sides "
                        + "up into price or ingestion")
                .check(PRODUCTION_CODE);
    }

    @Test
    void priceDoesNotDependOnIngestion() {
        noClasses().that().resideInAPackage(PRICE)
                .should().dependOnClassesThat().resideInAPackage(INGESTION)
                .because("dependencies flow ingestion -> price -> catalog. Fix: hold a plain value instead, "
                        + "as PriceObservationEntity does with the run's UUID")
                .check(PRODUCTION_CODE);
    }

    @Test
    void sparAdapterDoesNotTouchTheDatabase() {
        noClasses().that().resideInAPackage(ROOT + ".ingestion.spar..")
                .should().dependOnClassesThat(resideInAnyPackage(
                        "jakarta.persistence..", "org.hibernate..", "org.springframework.data..",
                        "org.springframework.jdbc..")
                        .or(assignableTo(Repository.class))
                        .or(annotatedWith(org.springframework.stereotype.Repository.class)))
                .because("a source adapter only fetches and parses. Fix: return a record and let the service "
                        + "in ingestion/service load and store")
                .check(PRODUCTION_CODE);
    }

    @Test
    void servicesLiveInAServicePackage() {
        classes().that().areAnnotatedWith(Service.class)
                .should().resideInAPackage("..service..")
                .because("@Service marks orchestration. Fix: move the class to its capability's service package, "
                        + "or use @Component if it is an adapter, a parser or a client")
                .check(PRODUCTION_CODE);
    }

    @Test
    void repositoryFieldsEndInRepo() {
        fields().that().haveRawType(assignableTo(Repository.class))
                .should().haveNameEndingWith("Repo")
                .because("a reader must see that a call goes to the database. Fix: rename it, e.g. retailerRepo")
                .check(PRODUCTION_CODE);
    }

    @Test
    void timeComesFromTheInjectedClock() {
        noClasses().should().accessTargetWhere(readsTheSystemTime())
                .because("a test must be able to set the time. Fix: inject Clock and call clock.instant() "
                        + "or LocalDate.now(clock)")
                .check(PRODUCTION_CODE);
    }

    @Test
    void onlyConfigCreatesAClock() {
        noClasses().that().resideOutsideOfPackage(ROOT + ".config..")
                .should().accessTargetWhere(createsASystemClock())
                .because("ClockConfig owns the business time zone. Fix: inject the Clock bean")
                .check(PRODUCTION_CODE);
    }

    @Test
    void noFloatingPointNumbers() {
        String reason = "double and float can't hold 0.10 exactly, and this app stores money. Fix: use BigDecimal, "
                + "built from a String";
        fields().should(notBeFloatingPoint()).because(reason).check(PRODUCTION_CODE);
        codeUnits().should(notTakeOrReturnFloatingPoint()).because(reason).check(PRODUCTION_CODE);
        noClasses().should().accessTargetWhere(buildsABigDecimalFromFloatingPoint()).because(reason).check(PRODUCTION_CODE);
    }

    @Test
    void dependenciesArriveThroughTheConstructor() {
        noFields().should().beAnnotatedWith(Autowired.class)
                .because("a field-injected class can't be built in a plain unit test. Fix: make the field final "
                        + "and take it in the constructor")
                .check(PRODUCTION_CODE);
    }

    @Test
    void toOneRelationsAreLazy() {
        fields().should(satisfy("be LAZY if it is a to-one relation", field ->
                        field.tryGetAnnotationOfType(ManyToOne.class)
                                .map(relation -> relation.fetch() == FetchType.LAZY).orElse(true)
                        && field.tryGetAnnotationOfType(OneToOne.class)
                                .map(relation -> relation.fetch() == FetchType.LAZY).orElse(true)))
                .because("JPA loads to-one relations eagerly by default, one extra query per row. "
                        + "Fix: add fetch = FetchType.LAZY")
                .check(PRODUCTION_CODE);
    }

    @Test
    void entityEnumsAreStoredAsText() {
        fields().that().areDeclaredInClassesThat().areAnnotatedWith(Entity.class)
                .should(satisfy("be stored as text if it is an enum", field ->
                        !field.getRawType().isEnum()
                        || field.tryGetAnnotationOfType(Enumerated.class)
                                .map(enumerated -> enumerated.value() == EnumType.STRING).orElse(false)))
                .because("JPA stores an enum's position by default, so reordering constants changes old rows. "
                        + "Fix: add @Enumerated(EnumType.STRING)")
                .check(PRODUCTION_CODE);
    }

    private static DescribedPredicate<JavaAccess<?>> readsTheSystemTime() {
        return DescribedPredicate.describe("reads the system time without a Clock", access ->
                access.getTarget() instanceof CodeUnitAccessTarget target
                && (target.getOwner().getPackageName().equals("java.time")
                        && target.getName().equals("now")
                        && target.getRawParameterTypes().stream().noneMatch(type -> type.isEquivalentTo(Clock.class))
                    || target.getOwner().isEquivalentTo(System.class) && target.getName().equals("currentTimeMillis")));
    }

    private static DescribedPredicate<JavaAccess<?>> createsASystemClock() {
        return DescribedPredicate.describe("creates a system Clock", access ->
                access.getTarget().getOwner().isEquivalentTo(Clock.class)
                && access.getTarget().getName().startsWith("system"));
    }

    private static DescribedPredicate<JavaAccess<?>> buildsABigDecimalFromFloatingPoint() {
        return DescribedPredicate.describe("builds a BigDecimal from double or float", access ->
                access.getTarget() instanceof CodeUnitAccessTarget target
                && target.getOwner().isEquivalentTo(BigDecimal.class)
                && target.getRawParameterTypes().stream().anyMatch(ArchitectureTest::isFloatingPoint));
    }

    private static ArchCondition<JavaField> notBeFloatingPoint() {
        return satisfy("not be double or float", field -> !isFloatingPoint(field.getRawType()));
    }

    private static ArchCondition<JavaCodeUnit> notTakeOrReturnFloatingPoint() {
        return new ArchCondition<>("not take or return double or float") {
            @Override
            public void check(JavaCodeUnit codeUnit, ConditionEvents events) {
                boolean satisfied = !isFloatingPoint(codeUnit.getRawReturnType())
                        && codeUnit.getRawParameterTypes().stream().noneMatch(ArchitectureTest::isFloatingPoint);
                events.add(new SimpleConditionEvent(codeUnit, satisfied, codeUnit.getDescription()));
            }
        };
    }

    private static boolean isFloatingPoint(JavaClass type) {
        return List.of(double.class, float.class, Double.class, Float.class).stream().anyMatch(type::isEquivalentTo);
    }

    private static ArchCondition<JavaField> satisfy(String description, Predicate<JavaField> predicate) {
        return new ArchCondition<>(description) {
            @Override
            public void check(JavaField field, ConditionEvents events) {
                events.add(new SimpleConditionEvent(field, predicate.test(field), field.getDescription()));
            }
        };
    }
}
