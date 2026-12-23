package com.antdevrealm.pricer_backend.ingestion.devhistory;

import org.flywaydb.core.Flyway;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Refuses any database that isn't named {@value #NAME}, before Flyway touches it. Otherwise a wrong URL would apply a
 * feature branch's migrations to the real database before {@link DevHistorySeeder} gets to refuse it.
 */
@Component
@Profile("dev")
class DevDatabase implements FlywayMigrationStrategy {

    static final String NAME = "pricer_dev";

    @Override
    public void migrate(Flyway flyway) {
        require(new JdbcTemplate(flyway.getConfiguration().getDataSource()));
        flyway.migrate();
    }

    static void require(JdbcTemplate jdbc) {
        String database = jdbc.queryForObject("SELECT current_database()", String.class);
        if (!NAME.equals(database)) {
            throw new IllegalStateException("the dev profile deletes all prices and only runs in '" + NAME
                    + "', but this is '" + database + "'. No price or run was changed.");
        }
    }
}
