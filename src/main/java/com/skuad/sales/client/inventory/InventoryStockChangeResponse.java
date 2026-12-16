package com.skuad.sales.client.inventory;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

public record InventoryStockChangeResponse(
        String changeType,
        String orderNo,
        String warehouseCode,
        String destinationWarehouseCode,
        LocalDate businessDate,
        OffsetDateTime processedAt,
        Boolean replayed,
        List<LineResult> lines
) {
    public record LineResult(
            int lineNo,
            String sku,
            int quantity,
            Integer quantityAfter
    ) {
    }
}