ALTER TABLE sales_orders
    ADD COLUMN approved_by_name_snapshot TEXT,
    ADD COLUMN canceled_by_name_snapshot TEXT;

ALTER TABLE sales_deliveries
    ADD COLUMN shipped_by_name_snapshot TEXT,
    ADD COLUMN received_by_name_snapshot TEXT;
