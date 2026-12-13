package com.skuad.sales.dto;

import com.skuad.sales.entity.SalesOrderStatus;

public record SalesOrderCreateResponse(
        String soNumber,
        SalesOrderStatus status
) {
}