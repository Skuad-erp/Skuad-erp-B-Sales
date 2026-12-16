package com.skuad.sales.repository;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("postgres")
public class ShipmentDraftProgressRepository {

    private static final String LEGACY_COLUMN_EXISTS = """
            SELECT EXISTS (
                SELECT 1
                FROM pg_catalog.pg_attribute
                WHERE attrelid = pg_catalog.to_regclass('sales_orders')
                  AND attname = 'shipment_retry_started'
                  AND attnum > 0
                  AND NOT attisdropped
            )
            """;

    private final JdbcTemplate jdbc;

    public ShipmentDraftProgressRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void markRetryStarted(long orderId) {
        setRetryStarted(orderId, true);
    }

    public void clearRetryStarted(long orderId) {
        setRetryStarted(orderId, false);
    }

    private void setRetryStarted(long orderId, boolean retryStarted) {
        if (Boolean.TRUE.equals(jdbc.queryForObject(LEGACY_COLUMN_EXISTS, Boolean.class))) {
            jdbc.update("UPDATE sales_orders SET shipment_retry_started = ? WHERE id = ?", retryStarted, orderId);
        }
    }
}
