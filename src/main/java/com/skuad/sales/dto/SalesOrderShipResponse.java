package com.skuad.sales.dto;

import com.skuad.sales.entity.SalesOrderStatus;

public record SalesOrderShipResponse(
        String soNumber,
        SalesOrderStatus status
) {
}
