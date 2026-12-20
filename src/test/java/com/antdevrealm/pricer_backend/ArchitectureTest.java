package com.antdevrealm.pricer_backend;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.springframework.data.repository.Repository;
import org.springframework.stereotype.Service;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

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
                .should().dependOnClassesThat().resideInAnyPackage(
                        "jakarta.persistence..", "org.hibernate..", "org.springframework.data..",
                        "org.springframework.jdbc..")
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
}
