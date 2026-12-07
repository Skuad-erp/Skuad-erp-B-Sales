CREATE TABLE sales_orders (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    so_number VARCHAR(40) NOT NULL,
    from_warehouse_code VARCHAR(32) NOT NULL,
    to_warehouse_code VARCHAR(32) NOT NULL,
    status VARCHAR(24) NOT NULL,
    urgency VARCHAR(10) NOT NULL DEFAULT 'NORMAL',
    requested_by VARCHAR(32) NOT NULL,
    requested_at TIMESTAMP,
    requested_date DATE NOT NULL,
    requested_delivery_date DATE,
    approved_by VARCHAR(32),
    approved_at TIMESTAMP,
    approved_date DATE,
    canceled_by VARCHAR(32),
    canceled_at TIMESTAMP,
    rejection_reason_code VARCHAR(32),
    rejection_note VARCHAR(500),
    inventory_change_type VARCHAR(20),
    inventory_request JSONB,
    note VARCHAR(500),

    CONSTRAINT uq_sales_orders_so_number UNIQUE (so_number),
    CONSTRAINT ck_sales_orders_status CHECK (
        status IN ('REQUESTED', 'APPROVED', 'SHIPPED', 'RECEIVED', 'REJECTED', 'CANCELED')
    ),
    CONSTRAINT ck_sales_orders_urgency CHECK (urgency IN ('NORMAL', 'URGENT')),
    CONSTRAINT ck_sales_orders_inventory_request CHECK (
        (inventory_change_type IS NULL AND inventory_request IS NULL)
        OR (
            inventory_change_type IS NOT NULL
            AND inventory_change_type IN ('SO_SHIP', 'SO_ARRIVE')
            AND inventory_request IS NOT NULL
            AND jsonb_typeof(inventory_request) = 'object'
        )
    )
);

CREATE TABLE sales_order_lines (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    so_id BIGINT NOT NULL,
    line_no INTEGER NOT NULL,
    sku VARCHAR(64) NOT NULL,
    name_snapshot VARCHAR(200) NOT NULL,
    unit_snapshot VARCHAR(8) NOT NULL,
    unit_price_snapshot DECIMAL(19, 2) NOT NULL,
    ordered_quantity INTEGER NOT NULL,
    received_quantity INTEGER NOT NULL DEFAULT 0,

    CONSTRAINT fk_sales_order_lines_order FOREIGN KEY (so_id) REFERENCES sales_orders (id),
    CONSTRAINT uq_sales_order_lines_so_id_line_no UNIQUE (so_id, line_no),
    CONSTRAINT uq_sales_order_lines_so_id_sku UNIQUE (so_id, sku),
    CONSTRAINT ck_sales_order_lines_quantities CHECK (ordered_quantity > 0 AND received_quantity >= 0),
    CONSTRAINT ck_sales_order_lines_price CHECK (unit_price_snapshot >= 0)
);

CREATE TABLE sales_deliveries (
    so_id BIGINT PRIMARY KEY,
    shipped_by VARCHAR(32),
    shipped_at TIMESTAMP,
    shipped_date DATE,
    received_by VARCHAR(32),
    received_at TIMESTAMP,
    received_date DATE,
    arrival_difference_reason_code VARCHAR(32),
    arrival_difference_note VARCHAR(500),

    CONSTRAINT fk_sales_deliveries_order FOREIGN KEY (so_id) REFERENCES sales_orders (id),
    CONSTRAINT ck_sales_deliveries_dates CHECK (received_date >= shipped_date)
);
