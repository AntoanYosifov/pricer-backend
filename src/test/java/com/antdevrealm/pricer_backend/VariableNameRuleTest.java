package com.antdevrealm.pricer_backend;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VariableNameRuleTest {

    private static final String TYPES = """
            package com.antdevrealm.pricer_backend.sample;

            class FetchProgress {}
            class ProductEntity {}
            class ListingDto {}
            interface IngestionRunRepository {}
            class Category {}
            class Batch {}
            class Session implements AutoCloseable { public void close() {} }
            class SparException extends RuntimeException {}
            class SeedFile { record Product(String slug) {} }
            """;

    private static List<String> violationsIn(String body) {
        return VariableNameRule.violationsIn(TYPES, """
                package com.antdevrealm.pricer_backend.sample;

                import java.math.BigDecimal;
                import java.util.*;
                import java.util.function.*;

                class Sample {
                %s
                }
                """.formatted(body));
    }

    private static void assertPasses(String body) {
        assertThat(violationsIn(body)).isEmpty();
    }

    private static void assertFails(String body, String expectedFragment) {
        assertThat(violationsIn(body)).singleElement().asString().contains(expectedFragment);
    }

    @Test
    void singleValueTakesTheFullTypeName() {
        assertPasses("void m(FetchProgress fetchProgress) {}");
        assertFails("void m(FetchProgress progress) {}", "progress (FetchProgress): name it fetchProgress");
    }

    @Test
    void prefixIsAllowedWhenItEndsWithTheCapitalisedTypeName() {
        assertPasses("void m(FetchProgress previousFetchProgress) {}");
        assertFails("void m(FetchProgress myfetchProgress) {}", "name it fetchProgress");
    }

    @Test
    void entityAndDtoKeepTheirSuffix() {
        assertPasses("void m(ProductEntity productEntity, ListingDto listingDto) {}");
        assertFails("void m(ProductEntity product) {}", "name it productEntity");
        assertFails("void m(ListingDto listing) {}", "name it listingDto");
    }

    @Test
    void repositoryEndsInRepoAfterTheFullName() {
        assertPasses("void m(IngestionRunRepository ingestionRunRepo) {}");
        assertFails("void m(IngestionRunRepository repo) {}", "name it ingestionRunRepo");
        assertFails("void m(IngestionRunRepository ingestionRunRepository) {}", "name it ingestionRunRepo");
    }

    @Test
    void nestedTypeOutsideItsEnclosingTypeCarriesTheEnclosingName() {
        assertPasses("void m(SeedFile.Product seedFileProduct) {}");
        assertFails("void m(SeedFile.Product product) {}", "name it seedFileProduct");
    }

    @Test
    void nestedTypeWrittenWithoutItsEnclosingNameStillCarriesIt() {
        assertFails("void m(Product product) {}", "name it seedFileProduct");
    }

    @Test
    void nestedTypeInsideItsEnclosingTypeTakesItsSimpleName() {
        assertThat(VariableNameRule.violationsIn("""
                class Holder {
                    private record Key(String id) {}
                    void m(Key key) {}
                }
                """)).isEmpty();
    }

    @Test
    void collectionsAndArraysTakeThePlural() {
        assertPasses("void m(List<ProductEntity> productEntities, ProductEntity[] savedProductEntities) {}");
        assertPasses("void m(ProductEntity... productEntities) {}");
        assertFails("void m(List<ProductEntity> products) {}", "name it productEntities");
        assertFails("void m(Set<ProductEntity> productEntity) {}", "name it productEntities");
    }

    @Test
    void pluralFollowsTheEnglishRuleOnTheLastWord() {
        assertPasses("void m(Set<Category> categories, List<Batch> batches, List<FetchProgress> fetchProgresses) {}");
        assertFails("void m(Set<Category> categorys) {}", "name it categories");
    }

    @Test
    void mapNameContainsThePluralOfTheValueType() {
        assertPasses("void m(Map<String, ProductEntity> productEntitiesBySlug) {}");
        assertPasses("void m(Map<String, ProductEntity> existingProductEntitiesBySlug) {}");
        assertFails("void m(Map<String, ProductEntity> bySlug) {}", "must contain productEntities");
    }

    @Test
    void optionalTakesTheSingular() {
        assertPasses("void m(Optional<ProductEntity> productEntity) {}");
        assertFails("void m(Optional<ProductEntity> found) {}", "name it productEntity");
    }

    @Test
    void libraryTypesAreFree() {
        assertPasses("void m(BigDecimal price, String slug, List<String> slugs, Map<String, Integer> counts) {}");
    }

    @Test
    void fieldsLocalsAndEveryKindOfVariableAreChecked() {
        List<String> violations = violationsIn("""
                private final FetchProgress a = null;
                void m(Object o, List<FetchProgress> fetchProgresses) throws Exception {
                    FetchProgress b = null;
                    for (FetchProgress c : fetchProgresses) {}
                    try (Session d = new Session()) {}
                    if (o instanceof FetchProgress e) {}
                    Consumer<FetchProgress> consumer = (FetchProgress f) -> {};
                }
                """);
        assertThat(violations).hasSize(6)
                .anySatisfy(v -> assertThat(v).contains(" a (FetchProgress)"))
                .anySatisfy(v -> assertThat(v).contains(" b (FetchProgress)"))
                .anySatisfy(v -> assertThat(v).contains(" c (FetchProgress)"))
                .anySatisfy(v -> assertThat(v).contains(" d (Session): name it session"))
                .anySatisfy(v -> assertThat(v).contains(" e (FetchProgress)"))
                .anySatisfy(v -> assertThat(v).contains(" f (FetchProgress)"));
    }

    @Test
    void messageNamesTheLine() {
        assertThat(violationsIn("void m(FetchProgress progress) {}")).singleElement().asString()
                .matches(".+\\.java:8 progress \\(FetchProgress\\): .+");
    }

    @Test
    void varFailsBecauseItHidesTheType() {
        assertFails("void m() { var progress = new FetchProgress(); }", "var progress: write the type");
    }

    @Test
    void entityFieldsAreExempt() {
        assertThat(VariableNameRule.violationsIn(TYPES, """
                package com.antdevrealm.pricer_backend.sample;
                @Entity
                class RunEntity {
                    private FetchProgress progress;
                }
                """)).isEmpty();
    }

    @Test
    void recordComponentsAreExempt() {
        assertPasses("record Coverage(FetchProgress progress, List<ProductEntity> products) {}");
    }

    @Test
    void catchParametersAreExempt() {
        assertPasses("void m() { try { } catch (SparException e) { } }");
    }

    @Test
    void staticFinalConstantsAreExempt() {
        assertPasses("static final FetchProgress EMPTY = null;");
    }

    @Test
    void untypedLambdaParametersAndOtherGenericWrappersAreExempt() {
        assertPasses("""
                void m(List<ProductEntity> productEntities, Map.Entry<String, ProductEntity> entry,
                       Function<ProductEntity, String> slugOf) {
                    productEntities.forEach(p -> {});
                }
                """);
    }

    @Test
    void foreignTypeWithTheSameSimpleNameIsNotOurs() {
        assertThat(VariableNameRule.violationsIn(TYPES, """
                package com.antdevrealm.pricer_backend.sample;
                import org.example.Product;
                class Shop {
                    void m(Product product) {}
                }
                """)).isEmpty();
    }

    @Test
    void ambiguousSimpleNameFailsLoudly() {
        assertThatThrownBy(() -> VariableNameRule.violationsIn(
                "class A { record Item() {} }",
                "class B { record Item() {} }",
                "class C { void m(Item item) {} }"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Item is ambiguous");
    }
}
