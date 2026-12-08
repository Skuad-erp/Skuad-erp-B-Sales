package com.skuad.sales.controller;

import com.skuad.sales.service.SalesOrderService;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.jwt.Jwt;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class SalesOrderControllerTest {

    @Mock
    private SalesOrderService salesOrderService;

    @InjectMocks
    private SalesOrderController salesOrderController;

    @ParameterizedTest
    @ValueSource(strings = {"BRANCH_MANAGER", "BRANCH_STAFF"})
    void usesBranchScopedLookupForActiveBranchUser(String role) {
        String soNumber = "SO-2026-0001";
        String warehouseCode = "WH-BR-004";
        Jwt user = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .claim("status", "ACTIVE")
                .claim("role", role)
                .claim("tenancy_type", "BRANCH")
                .claim("tenancy_code", warehouseCode)
                .build();

        salesOrderController.getSalesOrder(soNumber, user);

        verify(salesOrderService).getBranchSalesOrder(soNumber, warehouseCode);
        verify(salesOrderService, never()).getSalesOrder(anyString());
    }
}
