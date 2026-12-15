package com.skuad.sales.dto;

import com.skuad.sales.entity.SalesOrderStatus;

public record SalesOrderApprovalResponse(
        String soNumber,
        SalesOrderStatus status
) {
}
