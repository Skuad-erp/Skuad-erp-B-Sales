package com.skuad.sales.controller;

import com.skuad.sales.dto.ApiResponse;
import com.skuad.sales.dto.WarehouseOutboundStatusResponse;
import com.skuad.sales.service.SalesOrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("postgres")
@RequestMapping("/internal/sales")
@RequiredArgsConstructor
public class InternalSalesOrderController {

    private final SalesOrderService salesOrderService;

    @GetMapping("/warehouses/{warehouseCode}/outbound-status")
    public ApiResponse<WarehouseOutboundStatusResponse> getWarehouseOutboundStatus(
            @PathVariable("warehouseCode") String warehouseCode
    ) {
        WarehouseOutboundStatusResponse response =
                salesOrderService.getWarehouseOutboundStatus(warehouseCode);

        return ApiResponse.success(response);
    }
}
