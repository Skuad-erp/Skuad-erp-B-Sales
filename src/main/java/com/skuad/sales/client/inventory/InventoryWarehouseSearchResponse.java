package com.skuad.sales.client.inventory;

import java.util.List;

public record InventoryWarehouseSearchResponse(
        List<String> warehouseCodes
) {
}