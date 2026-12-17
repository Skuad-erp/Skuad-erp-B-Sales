package com.skuad.sales.controller;

import com.skuad.sales.dto.ApiResponse;
import com.skuad.sales.dto.SalesOrderAutoReplenishRequest;
import com.skuad.sales.dto.SalesOrderAutoReplenishResponse;
import com.skuad.sales.dto.WarehouseOutboundStatusResponse;
import com.skuad.sales.service.SalesOrderAutoReplenishService;
import com.skuad.sales.service.SalesOrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("postgres")
@RequestMapping("/internal/sales")
@RequiredArgsConstructor
public class InternalSalesOrderController {

    private final SalesOrderService salesOrderService;
    private final SalesOrderAutoReplenishService autoReplenishService;

    @GetMapping("/warehouses/{warehouseCode}/outbound-status")
    public ApiResponse<WarehouseOutboundStatusResponse> getWarehouseOutboundStatus(
            @PathVariable("warehouseCode") String warehouseCode
    ) {
        WarehouseOutboundStatusResponse response =
                salesOrderService.getWarehouseOutboundStatus(warehouseCode);

        return ApiResponse.success(response);
    }

    @PostMapping("/sales-orders/auto-replenish")
    public ApiResponse<SalesOrderAutoReplenishResponse> receiveAutoReplenish(
            @Valid @RequestBody SalesOrderAutoReplenishRequest request
    ) {
        SalesOrderAutoReplenishResponse response = autoReplenishService.receiveAutoReplenish(request);
        return ApiResponse.success(response);
    }
}