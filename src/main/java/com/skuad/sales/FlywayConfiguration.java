package com.skuad.sales;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.Location;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.util.LinkedHashSet;
import java.util.List;

@Configuration(proxyBeanMethods = false)
@Profile("postgres")
class FlywayConfiguration {

    private static final String SHIPMENT_DRAFT_SCRIPT = "R__add_shipment_retry_started.sql";
    private static final Location SHIPMENT_DRAFT_LOCATION =
            Location.fromPath("classpath:", "db/compat/shipment-draft");
    private static final MigrationVersion SALES_ORDER_SEED_VERSION = MigrationVersion.fromVersion("2");
    private static final String SALES_ORDER_SEED_DESCRIPTION = "seed sales orders";
    private static final Location SALES_ORDER_SEED_LOCATION =
            Location.fromPath("classpath:", "db/demo/sales-orders");

    @Bean
    FlywayMigrationStrategy migrateSalesSchema() {
        return flyway -> {
            Flyway configured = withAppliedMigrationLocations(flyway);
            try {
                configured.migrate();
            } catch (FlywayValidateException failure) {
                // A different instance can apply a migration between the history check and validation.
                Flyway refreshed = withAppliedMigrationLocations(configured);
                if (refreshed == configured) {
                    throw failure;
                }
                refreshed.migrate();
            }
        };
    }

    private static Flyway withAppliedMigrationLocations(Flyway flyway) {
        var configuration = flyway.getConfiguration();
        LinkedHashSet<Location> locations = new LinkedHashSet<>(List.of(configuration.getLocations()));
        int initialLocationCount = locations.size();
        for (var migration : flyway.info().applied()) {
            if (migration.getState().isFailed() || migration.getState() == MigrationState.DELETED) {
                continue;
            }
            if (migration.getVersion() == null && SHIPMENT_DRAFT_SCRIPT.equals(migration.getScript())) {
                locations.add(SHIPMENT_DRAFT_LOCATION);
            }
            if (SALES_ORDER_SEED_VERSION.equals(migration.getVersion())
                    && SALES_ORDER_SEED_DESCRIPTION.equals(migration.getDescription())) {
                locations.add(SALES_ORDER_SEED_LOCATION);
            }
        }
        if (locations.size() == initialLocationCount) {
            return flyway;
        }
        return Flyway.configure(configuration.getClassLoader())
                .configuration(configuration)
                .locations(locations.toArray(Location[]::new))
                .load();
    }
}
