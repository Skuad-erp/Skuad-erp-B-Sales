package com.skuad.sales.dto;

import com.skuad.sales.entity.SalesOrderStatus;

public record SalesOrderCancelResponse(
        String soNumber,
        SalesOrderStatus status
) {
}
