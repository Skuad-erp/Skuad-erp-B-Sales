ALTER TABLE sales_orders
    ADD COLUMN IF NOT EXISTS shipment_retry_started BOOLEAN NOT NULL DEFAULT FALSE
    CONSTRAINT ck_sales_orders_shipment_retry
    CHECK (NOT shipment_retry_started OR inventory_change_type IS NOT DISTINCT FROM 'SO_SHIP');
