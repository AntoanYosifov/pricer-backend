package com.antdevrealm.pricer_backend.catalog.seed;

import com.antdevrealm.pricer_backend.TestcontainersConfiguration;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.io.IOException;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class SeedRunnerTest {

    private final SeedLoader loader = mock(SeedLoader.class);

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(SeedLoader.class, () -> loader)
            .withUserConfiguration(SeedRunner.class);

    @Test
    void isRegisteredWhenSeedIsEnabled() {
        contextRunner.withPropertyValues("pricer.seed.enabled=true")
                .run(ctx -> assertThat(ctx).hasSingleBean(SeedRunner.class));
    }

    @Test
    void isNotRegisteredWhenSeedIsDisabled() {
        contextRunner.withPropertyValues("pricer.seed.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(SeedRunner.class));
    }

    @Test
    void isNotRegisteredWhenThePropertyIsMissing() {
        contextRunner.run(ctx -> assertThat(ctx).doesNotHaveBean(SeedRunner.class));
    }

    @Test
    void loadsTheBundledSeedFile() {
        new SeedRunner(loader).run(null);

        verify(loader).load(argThat(r -> r instanceof ClassPathResource c && c.getPath().equals("seed/products.yaml")));
    }

    @Test
    void bundledSeedFileExists() {
        assertThat(SeedRunner.SEED.exists()).isTrue();
    }

    // ---- adversarial additions (qa-tester, issue #14) ----

    @Test
    void aFailingLoadPropagatesSoStartupFails() {
        InvalidSeedException boom = new InvalidSeedException("product 'x' is invalid", null);
        doThrow(boom).when(loader).load(any());

        assertThatThrownBy(() -> new SeedRunner(loader).run(null)).isSameAs(boom);
    }

    @Test
    void loadsExactlyOncePerRun() {
        new SeedRunner(loader).run(null);

        verify(loader, times(1)).load(any());
    }

    @Test
    void isNotRegisteredForAnyValueOtherThanTrue() {
        contextRunner.withPropertyValues("pricer.seed.enabled=").run(ctx -> assertThat(ctx).doesNotHaveBean(SeedRunner.class));
        contextRunner.withPropertyValues("pricer.seed.enabled=no").run(ctx -> assertThat(ctx).doesNotHaveBean(SeedRunner.class));
    }

    @Test
    void doesNotLoadAnythingWhileTheContextIsBeingBuiltWhenDisabled() {
        contextRunner.withPropertyValues("pricer.seed.enabled=false")
                .run(ctx -> verifyNoInteractions(loader));
    }

    @Test
    void theProductionConfigEnablesTheSeed() throws IOException {
        Properties production = PropertiesLoaderUtils.loadProperties(new ClassPathResource("application.properties"));

        assertThat(production.getProperty("pricer.seed.enabled")).isEqualTo("true");
    }

    @Nested
    @SpringBootTest
    @Import(TestcontainersConfiguration.class)
    class UnderTheTestProfile {

        @Autowired
        ApplicationContext context;

        @Autowired
        Environment environment;

        @Test
        void seedIsSwitchedOffSoIntegrationTestsStartWithEmptyTables() {
            assertThat(environment.getProperty("pricer.seed.enabled", Boolean.class)).isFalse();
            assertThat(context.getBeansOfType(SeedRunner.class)).isEmpty();
        }
    }
}
