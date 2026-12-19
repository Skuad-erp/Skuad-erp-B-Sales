ALTER TABLE sales_orders
    ADD COLUMN shipment_retry_unresolved BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN shipment_cancellation_pending BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_sales_orders_shipment_recovery_flags CHECK (
        (NOT shipment_cancellation_pending OR shipment_retry_unresolved)
        AND (NOT shipment_retry_unresolved OR (
            status = 'APPROVED'
            AND inventory_change_type IS NOT DISTINCT FROM 'SO_SHIP'
            AND inventory_request IS NOT NULL
        ))
    );
