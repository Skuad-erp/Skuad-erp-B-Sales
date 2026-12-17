CREATE TABLE sales_order_auto_replenish_requests (
    usage_no VARCHAR(13) PRIMARY KEY,
    request_body JSONB NOT NULL,
    so_number VARCHAR(40) NOT NULL,
    created BOOLEAN NOT NULL,

    CONSTRAINT ck_sales_auto_replenish_usage_no CHECK (usage_no ~ '^USE-[0-9]{4}-[0-9]{4}$'),
    CONSTRAINT ck_sales_auto_replenish_request_body CHECK (jsonb_typeof(request_body) = 'object'),
    CONSTRAINT fk_sales_auto_replenish_order FOREIGN KEY (so_number) REFERENCES sales_orders (so_number)
);
