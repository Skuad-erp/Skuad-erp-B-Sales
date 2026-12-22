package com.skuad.sales.repository;

import com.skuad.sales.entity.SalesOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface SalesOrderRepository extends JpaRepository<SalesOrder, Long> {

    String DELAYED_ORDER_CONDITION = """
            so.status IN ('REQUESTED', 'APPROVED', 'SHIPPED')
              AND so.requested_delivery_date < :today
            """;

    String LIST_FILTER = """
            FROM sales_orders so
            WHERE so.requested_date BETWEEN :startDate AND :endDate
              AND so.status IN (:statuses)
              AND (:warehouseCode = '' OR so.to_warehouse_code = :warehouseCode)
              AND (NOT :delayed OR (
            """ + DELAYED_ORDER_CONDITION + """
              ))
              AND (
                  :keyword = ''
                  OR strpos(lower(so.so_number), lower(:keyword)) > 0
                  OR (:includeWarehouseInSearch AND (
                      strpos(lower(so.to_warehouse_code), lower(:keyword)) > 0
                      OR so.to_warehouse_code = ANY(CAST(:matchingWarehouseCodes AS varchar[]))
                  ))
                  OR EXISTS (
                      SELECT 1
                      FROM sales_order_lines sol
                      WHERE sol.so_id = so.id
                        AND (strpos(lower(sol.sku), lower(:keyword)) > 0
                             OR strpos(lower(sol.name_snapshot), lower(:keyword)) > 0)
                  )
              )
            """;

    Optional<SalesOrder> findBySoNumber(String soNumber);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<SalesOrder> findForUpdateBySoNumber(String soNumber);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<SalesOrder> findForUpdateBySoNumberAndToWarehouseCode(String soNumber, String toWarehouseCode);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<SalesOrder> findForUpdateBySoNumberAndToWarehouseCodeAndRequestedBy(
            String soNumber, String toWarehouseCode, String requestedBy
    );

    Optional<SalesOrder> findBySoNumberAndToWarehouseCode(String soNumber, String toWarehouseCode);

    @Query(value = """
            SELECT so.so_number
            FROM sales_orders so
            WHERE so.to_warehouse_code = :warehouseCode
              AND so.status IN ('REQUESTED', 'APPROVED', 'SHIPPED')
              AND EXISTS (
                  SELECT 1
                  FROM sales_order_lines sol
                  WHERE sol.so_id = so.id
                    AND sol.sku = :sku
              )
            ORDER BY so.id ASC
            LIMIT 1
            FOR UPDATE OF so
            """, nativeQuery = true)
    Optional<String> findInProgressSoNumberForUpdate(
            @Param("warehouseCode") String warehouseCode,
            @Param("sku") String sku
    );

    @Query(value = """
            SELECT EXISTS (
                SELECT 1
                FROM sales_orders
                WHERE to_warehouse_code = :warehouseCode
                  AND status = 'SHIPPED'
            ) AS "hasShippedOrders",
            EXISTS (
                SELECT 1
                FROM sales_orders
                WHERE to_warehouse_code = :warehouseCode
                  AND inventory_change_type = 'SO_SHIP'
            ) AS "hasUnresolvedShipment"
            """, nativeQuery = true)
    BranchShipmentStatus findBranchShipmentStatus(@Param("warehouseCode") String warehouseCode);

    @Query(value = "SELECT nextval('sales_order_number_seq')", nativeQuery = true)
    long nextSalesOrderSequence();

    @Query(value = """
            WITH matched_orders AS (
                SELECT so.id, so.so_number, so.requested_date, so.requested_at, so.requested_delivery_date, so.status,
                       so.to_warehouse_code, so.requested_by,
                       so.requester_name_snapshot, so.requester_role_snapshot
            """ + LIST_FILTER + """
            ),
            list_rows AS (
                SELECT so.so_number, so.requested_date, so.requested_at, so.requested_delivery_date, so.status,
                       so.to_warehouse_code, so.requested_by,
                       so.requester_name_snapshot, so.requester_role_snapshot,
                       totals.line_count,
                       CASE WHEN totals.unit IS NOT NULL THEN totals.quantity END AS total_quantity,
                       totals.unit AS total_quantity_unit,
                       totals.amount AS total_amount
                FROM matched_orders so
                CROSS JOIN LATERAL (
                    SELECT count(*) AS line_count,
                           sum(sol.ordered_quantity) AS quantity,
                           CASE WHEN count(DISTINCT sol.unit_snapshot) = 1
                                     AND min(sol.unit_snapshot) IN ('EA', 'SET', 'L', 'BOX')
                                THEN min(sol.unit_snapshot) END AS unit,
                           coalesce(sum(sol.unit_price_snapshot * sol.ordered_quantity), 0) AS amount
                    FROM sales_order_lines sol
                    WHERE sol.so_id = so.id
                ) totals
            )
            SELECT so_number AS "soNumber",
                   requested_date AS "requestedDate",
                   requested_delivery_date AS "requestedDeliveryDate",
                   line_count AS "lineCount",
                   total_quantity AS "totalQuantity",
                   total_quantity_unit AS "totalQuantityUnit",
                   status AS "status",
                   to_warehouse_code AS "branchCode",
                   total_amount AS "totalAmount",
                   requested_by AS "requesterEmployeeNumber",
                   requester_name_snapshot AS "requesterName",
                   requester_role_snapshot AS "requesterRole"
            FROM list_rows
            ORDER BY
                CASE WHEN :sort = 'requestedDate' AND :direction = 'asc'
                     THEN requested_date END ASC,
                CASE WHEN :sort = 'requestedDate' AND :direction = 'desc'
                     THEN requested_date END DESC,
                CASE WHEN :sort = 'requestedDate' AND :direction = 'desc'
                     THEN requested_at END DESC NULLS LAST,
                CASE WHEN :sort = 'requestedDeliveryDate' AND :direction = 'asc'
                     THEN requested_delivery_date END ASC NULLS LAST,
                CASE WHEN :sort = 'requestedDeliveryDate' AND :direction = 'desc'
                     THEN requested_delivery_date END DESC NULLS LAST,
                CASE WHEN :sort = 'totalQuantity'
                     THEN total_quantity_unit END ASC NULLS LAST,
                CASE WHEN :sort = 'totalQuantity' AND :direction = 'asc'
                     THEN total_quantity END ASC NULLS LAST,
                CASE WHEN :sort = 'totalQuantity' AND :direction = 'desc'
                     THEN total_quantity END DESC NULLS LAST,
                CASE WHEN :sort = 'totalAmount' AND :direction = 'asc'
                     THEN total_amount END ASC,
                CASE WHEN :sort = 'totalAmount' AND :direction = 'desc'
                     THEN total_amount END DESC,
                so_number ASC
            LIMIT :pageSize OFFSET :offset
            """, nativeQuery = true)
    List<SalesOrderListRow> findListRows(
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate,
            @Param("statuses") List<String> statuses,
            @Param("warehouseCode") String warehouseCode,
            @Param("includeWarehouseInSearch") boolean includeWarehouseInSearch,
            @Param("keyword") String keyword,
            @Param("matchingWarehouseCodes") String[] matchingWarehouseCodes,
            @Param("delayed") boolean delayed,
            @Param("today") LocalDate today,
            @Param("sort") String sort,
            @Param("direction") String direction,
            @Param("pageSize") int pageSize,
            @Param("offset") long offset
    );

    @Query(value = "SELECT count(*) " + LIST_FILTER, nativeQuery = true)
    long countListRows(
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate,
            @Param("statuses") List<String> statuses,
            @Param("warehouseCode") String warehouseCode,
            @Param("includeWarehouseInSearch") boolean includeWarehouseInSearch,
            @Param("keyword") String keyword,
            @Param("matchingWarehouseCodes") String[] matchingWarehouseCodes,
            @Param("delayed") boolean delayed,
            @Param("today") LocalDate today
    );
    @Query(value = """
            SELECT count(*) AS "totalCount",
                   count(*) FILTER (WHERE so.status = 'REQUESTED') AS "requestedCount",
                   count(*) FILTER (WHERE so.status = 'APPROVED') AS "approvedCount",
                   count(*) FILTER (WHERE so.status = 'SHIPPED') AS "shippedCount",
                   count(*) FILTER (
                       WHERE
            """ + DELAYED_ORDER_CONDITION + """
                   ) AS "delayedCount"
            FROM sales_orders so
            WHERE so.requested_date BETWEEN :startDate AND :today
              AND so.status NOT IN ('CANCELED', 'REJECTED')
              AND (:warehouseCode = '' OR so.to_warehouse_code = :warehouseCode)
            """, nativeQuery = true)
    SalesOrderSummaryRow findSummary(
            @Param("startDate") LocalDate startDate,
            @Param("today") LocalDate today,
            @Param("warehouseCode") String warehouseCode
    );

    @Query(value = """
            SELECT count(*) FILTER (WHERE so.status = 'REQUESTED') AS "requestedCount",
                   count(*) FILTER (WHERE so.status = 'APPROVED') AS "approvedCount"
            FROM sales_orders so
            WHERE so.status IN ('REQUESTED', 'APPROVED')
            """, nativeQuery = true)
    DashboardCounts findDashboardCounts();

    @Query(value = """
            WITH latest_orders AS (
                SELECT so.id, so.so_number, so.to_warehouse_code,
                       CASE WHEN so.status = 'APPROVED' THEN so.approved_date
                            ELSE so.requested_date END AS reference_date,
                       CASE WHEN so.status = 'APPROVED' THEN so.approved_at
                            ELSE so.requested_at END AS reference_at
                FROM sales_orders so
                WHERE so.status = :status
                ORDER BY reference_date DESC NULLS LAST,
                         reference_at DESC NULLS LAST,
                         so.so_number ASC
                LIMIT 7
            )
            SELECT so.so_number AS "soNumber",
                   so.to_warehouse_code AS "toWarehouseCode",
                   so.reference_date AS "referenceDate",
                   items.first_item_name AS "firstItemName",
                   items.line_count AS "lineCount"
            FROM latest_orders so
            CROSS JOIN LATERAL (
                SELECT (array_agg(sol.name_snapshot ORDER BY sol.line_no))[1] AS first_item_name,
                       count(*) AS line_count
                FROM sales_order_lines sol
                WHERE sol.so_id = so.id
            ) items
            ORDER BY so.reference_date DESC NULLS LAST,
                     so.reference_at DESC NULLS LAST,
                     so.so_number ASC
            """, nativeQuery = true)
    List<WaitingDashboardOrderRow> findLatestDashboardOrders(@Param("status") String status);

    @Query(value = """
            SELECT so.so_number AS "soNumber",
                   so.to_warehouse_code AS "toWarehouseCode",
                   so.requested_delivery_date AS "requestedDeliveryDate",
                   items.first_item_name AS "firstItemName",
                   items.line_count AS "lineCount"
            FROM sales_orders so
            CROSS JOIN LATERAL (
                SELECT (array_agg(sol.name_snapshot ORDER BY sol.line_no))[1] AS first_item_name,
                       count(*) AS line_count
                FROM sales_order_lines sol
                WHERE sol.so_id = so.id
            ) items
            WHERE so.status = 'SHIPPED'
              AND so.requested_delivery_date < :today
            ORDER BY so.requested_delivery_date ASC, so.so_number ASC
            """, nativeQuery = true)
    List<DelayedDashboardOrderRow> findDelayedDashboardOrders(@Param("today") LocalDate today);

    interface BranchShipmentStatus {
        boolean getHasShippedOrders();

        boolean getHasUnresolvedShipment();
    }

    interface DashboardCounts {
        long getRequestedCount();
        long getApprovedCount();
    }

    interface WaitingDashboardOrderRow {
        String getSoNumber();
        String getToWarehouseCode();
        LocalDate getReferenceDate();
        String getFirstItemName();
        long getLineCount();
    }

    interface DelayedDashboardOrderRow {
        String getSoNumber();
        String getToWarehouseCode();
        LocalDate getRequestedDeliveryDate();
        String getFirstItemName();
        long getLineCount();
    }
}
