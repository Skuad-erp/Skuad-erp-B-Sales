package com.skuad.sales.client.inventory;

import java.time.LocalDate;
import java.util.List;

public record InventoryStockChangeRequest(
        String changeType,
        String orderNo,
        String warehouseCode,
        String destinationWarehouseCode,
        LocalDate businessDate,
        Actor actor,
        List<Line> lines
) {
    public record Actor(String employeeNumber, String name) {
    }

    public record Line(int lineNo, String sku, int quantity) {
    }
}