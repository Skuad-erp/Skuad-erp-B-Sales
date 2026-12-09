package com.skuad.sales.dto;

import com.skuad.sales.entity.SalesOrderStatus;

import java.time.LocalDate;

public record SalesOrderListItemResponse(
        String soNumber,
        LocalDate requestedDate,
        LocalDate requestedDeliveryDate,
        int lineCount,
        Long totalQuantity,
        String totalQuantityUnit,
        SalesOrderStatus status
) {
}
