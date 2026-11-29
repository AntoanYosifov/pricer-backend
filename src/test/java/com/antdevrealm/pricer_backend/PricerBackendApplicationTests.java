package com.antdevrealm.pricer_backend;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PricerBackendApplicationTests {

    @Test
    void contextLoadsAgainstMigratedSchema() {
    }
}
