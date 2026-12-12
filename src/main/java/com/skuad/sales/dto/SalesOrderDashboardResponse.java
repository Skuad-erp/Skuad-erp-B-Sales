package com.skuad.sales.dto;

import java.time.LocalDate;
import java.util.List;

public record SalesOrderDashboardResponse(
        long requestedCount,
        long approvedCount,
        List<WaitingOrder> requestedOrders,
        List<WaitingOrder> approvedOrders,
        List<DelayedOrder> delayedOrders
) {
    public record WaitingOrder(
            String soNumber,
            String orderType,
            String toWarehouseCode,
            LocalDate referenceDate,
            String itemSummary
    ) {
    }

    public record DelayedOrder(
            String soNumber,
            String orderType,
            String toWarehouseCode,
            LocalDate requestedDeliveryDate,
            String itemSummary,
            long delayDays
    ) {
    }
}