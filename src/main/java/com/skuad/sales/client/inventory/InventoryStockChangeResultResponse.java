package com.skuad.sales.client.inventory;

public record InventoryStockChangeResultResponse(
        Status status,
        InventoryStockChangeResponse result
) {
    public enum Status {
        APPLIED,
        NOT_APPLIED,
        VOIDED
    }
}
