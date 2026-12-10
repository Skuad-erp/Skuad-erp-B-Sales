package com.skuad.sales.dto;

public record SalesOrderSummaryResponse(
        long totalCount,
        long requestedCount,
        long approvedCount,
        long shippedCount,
        long delayedCount
) {
}