package com.skuad.sales.dto;

import com.skuad.sales.entity.SalesOrderStatus;

public record SalesOrderRejectResponse(
        String soNumber,
        SalesOrderStatus status
) {
}