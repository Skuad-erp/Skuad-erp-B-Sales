package com.skuad.sales.dto;

import java.math.BigDecimal;

public record SalesOrderLineResponse(
        int lineNo,
        String sku,
        String itemName,
        String unit,
        BigDecimal unitPrice,
        int orderedQuantity,
        Integer receivedQuantity,
        Integer differenceQuantity,
        Integer availableQuantity,
        BigDecimal lineAmount
) {
}
