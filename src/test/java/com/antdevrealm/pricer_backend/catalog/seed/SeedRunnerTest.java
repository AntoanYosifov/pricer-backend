package com.antdevrealm.pricer_backend.catalog.seed;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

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
}
