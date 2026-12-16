package com.skuad.sales.controller;

import com.skuad.sales.client.inventory.InventoryStockChangeRequest.Actor;
import com.skuad.sales.dto.SalesOrderShipRequest;
import com.skuad.sales.dto.SalesOrderShipResponse;
import com.skuad.sales.entity.SalesOrderStatus;
import com.skuad.sales.service.SalesOrderService;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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

    @Test
    void rejectsOverlongShipmentActorBeforeCallingSalesService() {
        Jwt user = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .subject("HQ" + "1".repeat(31))
                .claim("name", "출고 담당자")
                .build();
        SalesOrderShipRequest request = new SalesOrderShipRequest(LocalDate.of(2026, 12, 16));

        assertThrows(InvalidBearerTokenException.class,
                () -> salesOrderController.shipSalesOrder("SO-2026-0001", request, user));

        verifyNoInteractions(salesOrderService);
    }

    @Test
    void acceptsShipmentActorAtEmployeeNumberLengthLimit() {
        String soNumber = "SO-2026-0001";
        String employeeNumber = "HQ" + "1".repeat(30);
        String name = "출고 담당자";
        Jwt user = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .subject(employeeNumber)
                .claim("name", name)
                .build();
        SalesOrderShipRequest request = new SalesOrderShipRequest(LocalDate.of(2026, 12, 16));
        when(salesOrderService.shipSalesOrder(soNumber, request, new Actor(employeeNumber, name)))
                .thenReturn(SalesOrderStatus.SHIPPED);

        assertEquals(new SalesOrderShipResponse(soNumber, SalesOrderStatus.SHIPPED),
                salesOrderController.shipSalesOrder(soNumber, request, user).data());
    }
}
