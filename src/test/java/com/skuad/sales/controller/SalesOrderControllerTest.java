package com.skuad.sales.controller;

import com.skuad.sales.client.inventory.InventoryStockChangeRequest.Actor;
import com.skuad.sales.dto.SalesOrderCreateRequest;
import com.skuad.sales.dto.SalesOrderCreateResponse;
import com.skuad.sales.dto.SalesOrderShipRequest;
import com.skuad.sales.dto.SalesOrderShipResponse;
import com.skuad.sales.entity.SalesOrderStatus;
import com.skuad.sales.service.SalesOrderService;
import com.skuad.sales.service.SalesOrderService.Requester;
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
import java.util.List;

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

    @Test
    void submitsUsingRequesterAndBranchFromTheAuthenticatedToken() {
        String warehouseCode = "WH-BR-001";
        Jwt user = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .subject("BR002")
                .claim("name", "발주 직원")
                .claim("role", "BRANCH_STAFF")
                .claim("status", "ACTIVE")
                .claim("tenancy_type", "BRANCH")
                .claim("tenancy_code", warehouseCode)
                .build();
        var request = new SalesOrderCreateRequest(LocalDate.of(2026, 12, 18), null, null,
                List.of(new SalesOrderCreateRequest.Line("ENG-OIL-5W30-1L", 2)));
        var response = new SalesOrderCreateResponse("SO-2026-0007", SalesOrderStatus.REQUESTED);
        var requester = new Requester("BR002", "발주 직원", "BRANCH_STAFF");
        when(salesOrderService.submitSalesOrder(request, requester, warehouseCode)).thenReturn(response);

        assertEquals(response, salesOrderController.submitSalesOrder(request, user).data());
    }

    @Test
    void passesApprovalActorFromTheAuthenticatedToken() {
        String soNumber = "SO-2026-0001";
        Jwt user = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .subject("HQ001")
                .claim("name", "승인 담당자")
                .build();

        salesOrderController.approveSalesOrder(soNumber, user);

        verify(salesOrderService).approveSalesOrder(soNumber, new Actor("HQ001", "승인 담당자"));
    }

    @Test
    void passesCancellationActorAndBranchFromTheAuthenticatedToken() {
        String soNumber = "SO-2026-0001";
        String branch = "WH-BR-004";
        Jwt user = Jwt.withTokenValue("test-token")
                .header("alg", "RS256")
                .subject("BR002")
                .claim("name", "취소 담당자")
                .claim("status", "ACTIVE")
                .claim("role", "BRANCH_MANAGER")
                .claim("tenancy_type", "BRANCH")
                .claim("tenancy_code", branch)
                .build();

        salesOrderController.cancelSalesOrder(soNumber, user);

        verify(salesOrderService).cancelSalesOrder(
                soNumber, new Actor("BR002", "취소 담당자"), branch, "BRANCH_MANAGER");
    }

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
