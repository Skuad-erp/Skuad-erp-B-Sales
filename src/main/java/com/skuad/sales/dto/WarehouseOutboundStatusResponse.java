package com.skuad.sales.dto;

public record WarehouseOutboundStatusResponse(
        boolean hasShippedOrders,
        boolean hasUnresolvedShipment
) {
}
