package com.skuad.sales.dto;

import com.skuad.sales.entity.SalesOrderStatus;

public record SalesOrderArrivalResponse(String soNumber, SalesOrderStatus status) {
}
