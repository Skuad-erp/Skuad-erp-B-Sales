package com.skuad.sales.controller;

import com.skuad.sales.dto.ApiResponse;
import com.skuad.sales.dto.SalesOrderDashboardResponse;
import com.skuad.sales.service.SalesOrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("postgres")
@RequestMapping("/api/sales/dashboard")
@RequiredArgsConstructor
public class SalesDashboardController {

    private final SalesOrderService salesOrderService;

    @GetMapping
    public ApiResponse<SalesOrderDashboardResponse> getDashboard() {
        SalesOrderDashboardResponse response = salesOrderService.getSalesOrderDashboard();
        return ApiResponse.success(response);
    }
}