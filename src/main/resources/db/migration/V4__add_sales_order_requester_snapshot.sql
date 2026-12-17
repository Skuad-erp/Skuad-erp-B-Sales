ALTER TABLE sales_orders
    ADD COLUMN requester_name_snapshot TEXT,
    ADD COLUMN requester_role_snapshot VARCHAR(32);
