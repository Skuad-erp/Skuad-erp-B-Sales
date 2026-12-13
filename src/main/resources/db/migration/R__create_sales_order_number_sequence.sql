DO $$
DECLARE
    first_order_number BIGINT;
BEGIN
    IF to_regclass('sales_order_number_seq') IS NULL THEN
        -- The demo orders use 0001 through 0006, even when installed later.
        SELECT GREATEST(
            6,
            COALESCE(MAX(SUBSTRING(so_number FROM '^SO-[0-9]{4}-([0-9]+)$')::BIGINT), 0)
        ) + 1
        INTO first_order_number
        FROM sales_orders;

        EXECUTE format('CREATE SEQUENCE sales_order_number_seq AS BIGINT START WITH %s', first_order_number);
    END IF;
END;
$$;
