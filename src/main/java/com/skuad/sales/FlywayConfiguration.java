package com.skuad.sales;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.Location;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;

@Configuration(proxyBeanMethods = false)
@Profile("postgres")
class FlywayConfiguration {

    private static final String SHIPMENT_DRAFT_SCRIPT = "R__add_shipment_retry_started.sql";
    private static final Location SHIPMENT_DRAFT_LOCATION =
            Location.fromPath("classpath:", "db/compat/shipment-draft");

    @Bean
    FlywayMigrationStrategy migrateSalesSchema() {
        return flyway -> {
            if (!hasAppliedShipmentDraft(flyway)) {
                try {
                    flyway.migrate();
                    return;
                } catch (FlywayValidateException failure) {
                    if (!hasAppliedShipmentDraft(flyway)) {
                        throw failure;
                    }
                }
            }

            withShipmentDraft(flyway).migrate();
        };
    }

    private static boolean hasAppliedShipmentDraft(Flyway flyway) {
        return Arrays.stream(flyway.info().applied())
                .anyMatch(migration -> migration.getVersion() == null
                        && SHIPMENT_DRAFT_SCRIPT.equals(migration.getScript())
                        && !migration.getState().isFailed()
                        && migration.getState() != MigrationState.DELETED);
    }

    private static Flyway withShipmentDraft(Flyway flyway) {
        var configuration = flyway.getConfiguration();
        LinkedHashSet<Location> locations = new LinkedHashSet<>(List.of(configuration.getLocations()));
        locations.add(SHIPMENT_DRAFT_LOCATION);
        return Flyway.configure(configuration.getClassLoader())
                .configuration(configuration)
                .locations(locations.toArray(Location[]::new))
                .load();
    }
}
