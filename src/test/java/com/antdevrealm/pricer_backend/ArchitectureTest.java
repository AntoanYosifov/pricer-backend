package com.antdevrealm.pricer_backend;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.base.HasDescription;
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
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.BaseStream;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.codeUnits;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noCodeUnits;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArchitectureTest {

    private static final String ROOT = "com.antdevrealm.pricer_backend";
    private static final String CATALOG = ROOT + ".catalog..";
    private static final String PRICE = ROOT + ".price..";
    private static final String INGESTION = ROOT + ".ingestion..";
    private static final String BADGE = ROOT + ".badge..";
    private static final String TREND = ROOT + ".trend..";
    private static final String API = ROOT + ".api..";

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
    void badgeIsPlainJava() {
        classes().that().resideInAPackage(BADGE)
                .should().onlyDependOnClassesThat().resideInAnyPackage(BADGE, "java..")
                .because("the badge is a pure function, so every rule can be tested without Spring or a database. "
                        + "Fix: let the caller load the data and pass it in as PricePoints")
                .check(PRODUCTION_CODE);
    }

    @Test
    void factsAreStoredWithoutTheBadge() {
        noClasses().that().resideInAnyPackage(CATALOG, PRICE, INGESTION)
                .should().dependOnClassesThat().resideInAPackage(BADGE)
                .because("we store facts and compute judgments, so a wrong rule can be fixed for the whole history. "
                        + "Fix: call the badge where the answer is shown")
                .check(PRODUCTION_CODE);
    }

    @Test
    void theNationalTrendStaysApartFromOurPrices() {
        noClasses().that().resideInAPackage(TREND)
                .should().dependOnClassesThat().resideInAnyPackage(PRICE, INGESTION, BADGE)
                .because("the trend is an official index for a whole food group, not a price of ours. "
                        + "Fix: combine the two in the api")
                .check(PRODUCTION_CODE);
        noClasses().that().resideInAnyPackage(CATALOG, PRICE, INGESTION, BADGE)
                .should().dependOnClassesThat().resideInAPackage(TREND)
                .because("the daily prices and the badge must work without the trend. Fix: combine them in the api")
                .check(PRODUCTION_CODE);
    }

    @Test
    void nothingDependsOnTheApi() {
        noClasses().that().resideOutsideOfPackage(API)
                .should().dependOnClassesThat().resideInAPackage(API)
                .because("the api is the outermost layer: it combines the capabilities for one answer. Fix: move the "
                        + "shared code down into the capability that owns it")
                .check(PRODUCTION_CODE);
    }

    @Test
    void controllersReturnDtos() {
        methods().that().areDeclaredInClassesThat().areMetaAnnotatedWith(Controller.class).and().areNotPrivate()
                .should(satisfy("return only our DTOs, or nothing", method -> {
                    Set<JavaClass> returnedTypes = method.getReturnType().getAllInvolvedRawTypes();
                    boolean returnsNothing = returnedTypes.stream()
                            .anyMatch(type -> type.isEquivalentTo(void.class) || type.isEquivalentTo(Void.class));
                    List<JavaClass> ourTypes = returnedTypes.stream()
                            .filter(type -> type.getPackageName().startsWith(ROOT)).toList();
                    return ourTypes.stream().allMatch(type -> type.getPackageName().endsWith(".dto"))
                            && (returnsNothing || !ourTypes.isEmpty());
                }))
                .because("an entity in an answer publishes our tables and can load more rows while it is written. "
                        + "Fix: return a ...Dto and name it in the return type, not Object or <?>")
                .check(PRODUCTION_CODE);
        noClasses().that().resideInAPackage("..dto..")
                .should().dependOnClassesThat().areAnnotatedWith(Entity.class)
                .because("a DTO that holds an entity publishes it all the same. Fix: copy the values it needs")
                .check(PRODUCTION_CODE);
    }

    @Test
    void controllersReturnNoBareLists() {
        methods().that().areDeclaredInClassesThat().areMetaAnnotatedWith(Controller.class).and().areNotPrivate()
                .should(satisfy("not return a list", method -> method.getReturnType().getAllInvolvedRawTypes().stream()
                        .noneMatch(type -> type.isArray() || type.isAssignableTo(Iterable.class)
                                || type.isAssignableTo(Map.class) || type.isAssignableTo(BaseStream.class))))
                .because("a bare list has no place for a page or a total, so it ends up returning every row. "
                        + "Fix: return a ...PageDto and read one page, as ProductController.findPage does")
                .check(PRODUCTION_CODE);
    }

    @Test
    void priceRepositoriesOnlyRead() {
        String reason = "price history can't be collected again, and only the upsert in ingestion writes it. "
                + "Fix: extend the plain Repository and add a query method";
        noClasses().that().resideInAPackage(PRICE)
                .should().beAssignableTo(CrudRepository.class)
                .because(reason).check(PRODUCTION_CODE);
        noMethods().that().areDeclaredInClassesThat().resideInAPackage(ROOT + ".price.repository..")
                .should().haveNameMatching("(save|delete|remove).*").orShould().beAnnotatedWith(Modifying.class)
                .because(reason).check(PRODUCTION_CODE);
    }

    @Test
    void sourceAdaptersDoNotTouchTheDatabase() {
        noClasses().that().resideInAnyPackage(ROOT + ".ingestion.spar..", ROOT + ".trend.statistikaustria..")
                .should().dependOnClassesThat(resideInAnyPackage(
                        "jakarta.persistence..", "org.hibernate..", "org.springframework.data..",
                        "org.springframework.jdbc..")
                        .or(assignableTo(Repository.class))
                        .or(annotatedWith(org.springframework.stereotype.Repository.class)))
                .because("a source adapter only fetches and parses. Fix: return a record and let the "
                        + "capability's service load and store")
                .check(PRODUCTION_CODE);
    }

    @Test
    void ingestionServicesOpenTheirTransactionsThemselves() {
        // Spring honours both annotations, also when a custom annotation carries them.
        for (Class<? extends Annotation> transactional
                : List.of(Transactional.class, jakarta.transaction.Transactional.class)) {
            noCodeUnits().that().areDeclaredInClassesThat().resideInAPackage(ROOT + ".ingestion.service..")
                    .should().beMetaAnnotatedWith(transactional)
                    .because("a transaction around the paced fetches would hold a database connection for the whole "
                            + "run. Fix: use a TransactionTemplate around the database step only")
                    .check(PRODUCTION_CODE);
            noClasses().that().resideInAPackage(ROOT + ".ingestion.service..")
                    .should().beMetaAnnotatedWith(transactional)
                    .because("on a class it covers every method, the paced fetches included. "
                            + "Fix: use a TransactionTemplate around the database step only")
                    .check(PRODUCTION_CODE);
        }
    }

    @Test
    void servicesSayTheirRole() {
        classes().that().areAnnotatedWith(Service.class)
                .should().resideInAPackage("..service..").andShould().haveSimpleNameEndingWith("Service")
                .because("@Service marks orchestration. Fix: name it ...Service in its capability's service package, "
                        + "or use @Component if it is an adapter, a parser or a client")
                .check(PRODUCTION_CODE);
    }

    @Test
    void entitiesSayTheirRole() {
        classes().that().areAnnotatedWith(Entity.class)
                .should().resideInAPackage("..entity..").andShould().haveSimpleNameEndingWith("Entity")
                .because("a reader must see that a class is a database table. Fix: name it ...Entity in its "
                        + "capability's entity package")
                .check(PRODUCTION_CODE);
    }

    @Test
    void repositoriesSayTheirRole() {
        classes().that().areAssignableTo(Repository.class)
                .should().resideInAPackage("..repository..").andShould().haveSimpleNameEndingWith("Repository")
                .because("a reader must see that a type reads the database. Fix: name it ...Repository in its "
                        + "capability's repository package")
                .check(PRODUCTION_CODE);
    }

    @Test
    void enumsSayTheirRole() {
        classes().that().areTopLevelClasses().and().areEnums()
                .should().resideInAPackage("..enums..").andShould().haveNameMatching(".*(Status|Kind|Type)")
                .because("a reader must see that a type is a fixed list of values. Fix: name it ...Status, ...Kind or "
                        + "...Type in its capability's enums package")
                .check(PRODUCTION_CODE);
    }

    @Test
    void sharedRecordsSayTheirRole() {
        classes().that().areTopLevelClasses().and().areRecords().and().arePublic()
                .should(satisfy("say their role", record -> {
                    String name = record.getSimpleName();
                    boolean isDto = name.endsWith("Dto");
                    boolean inDtoPackage = record.getPackageName().endsWith(".dto");
                    if (isDto || inDtoPackage) {
                        return isDto && inDtoPackage;
                    }
                    return name.endsWith("Properties") && record.isAnnotatedWith(ConfigurationProperties.class)
                            || name.endsWith("Response") || name.endsWith("Result")
                            || record.getPackageName().endsWith(".value");
                }))
                .because("a reader must know what a record is without opening it. Fix: ...Dto in a dto package if it "
                        + "only carries data, ...Response for an answer from an outside API, ...Result for the outcome "
                        + "of our own work, ...Properties for settings, or a value package if it has rules of its own")
                .check(PRODUCTION_CODE);
    }

    @Test
    void packagesAreNamedAfterARole() {
        noClasses().should().resideInAnyPackage("..model..", "..record..", "..records..", "..util..", "..utils..",
                        "..common..", "..helper..", "..helpers..")
                .because("these names say nothing about what is inside. Fix: use the role package (entity, enums, dto, "
                        + "value, service, repository) or the feature the class belongs to")
                .check(PRODUCTION_CODE);
    }

    @Test
    void variablesNameWhatTheyHold() throws IOException {
        List<String> violations = VariableNameRule.violationsIn(Path.of("src/main/java"));
        assertTrue(violations.isEmpty(), () -> "a variable used further down must say what it holds, e.g. an entity "
                + "that reaches the database or a DTO. Fix, per line:\n" + String.join("\n", violations));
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
        return satisfy("not take or return double or float", codeUnit ->
                !isFloatingPoint(codeUnit.getRawReturnType())
                && codeUnit.getRawParameterTypes().stream().noneMatch(ArchitectureTest::isFloatingPoint));
    }

    private static boolean isFloatingPoint(JavaClass type) {
        return List.of(double.class, float.class, Double.class, Float.class).stream().anyMatch(type::isEquivalentTo);
    }

    private static <T extends HasDescription> ArchCondition<T> satisfy(String description, Predicate<T> predicate) {
        return new ArchCondition<>(description) {
            @Override
            public void check(T item, ConditionEvents events) {
                events.add(new SimpleConditionEvent(item, predicate.test(item), item.getDescription()));
            }
        };
    }
}
