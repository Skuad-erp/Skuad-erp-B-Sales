package com.skuad.sales.service;

import com.skuad.sales.client.inventory.InventoryStockChangeClient;
import com.skuad.sales.client.inventory.InventoryStockChangeClient.StockChangeRejectedException;
import com.skuad.sales.client.inventory.InventoryStockChangeClient.StockChangeUnavailableException;
import com.skuad.sales.client.inventory.InventoryStockChangeRequest;
import com.skuad.sales.client.inventory.InventoryStockChangeResultResponse;
import com.skuad.sales.dto.ApiResponse;
import com.skuad.sales.dto.SalesOrderShipRequest;
import com.skuad.sales.entity.SalesOrder;
import com.skuad.sales.entity.SalesOrderLine;
import com.skuad.sales.entity.SalesOrderStatus;
import com.skuad.sales.repository.SalesDeliveryRepository;
import com.skuad.sales.repository.SalesOrderLineRepository;
import com.skuad.sales.repository.SalesOrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SalesOrderShipmentTest {

    private static final long ORDER_ID = 42L;
    private static final String ORDER_NUMBER = "SO-2026-0005";
    private static final String SKU = "BRK-PAD-FR-001";
    private static final LocalDate SHIPPED_DATE = LocalDate.of(2026, 4, 20);
    private static final InventoryStockChangeRequest.Actor FIRST_ACTOR =
            new InventoryStockChangeRequest.Actor("HQ001", "출고 담당자");
    private static final InventoryStockChangeRequest.Actor RETRY_ACTOR =
            new InventoryStockChangeRequest.Actor("HQ002", "재시도 담당자");

    @Mock
    private SalesOrderRepository orders;
    @Mock
    private SalesOrderLineRepository lines;
    @Mock
    private SalesDeliveryRepository deliveries;
    @Mock
    private PlatformTransactionManager transactions;
    @Mock
    private InventoryStockChangeClient inventory;

    private SalesOrder order;
    private SalesOrderService service;

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        order = SalesOrder.builder()
                .soNumber(ORDER_NUMBER)
                .fromWarehouseCode("WH-HQ-002")
                .toWarehouseCode("WH-BR-038")
                .requestedBy("BR002")
                .requestedAt(SHIPPED_DATE.atStartOfDay())
                .build();
        order.approve("HQ003", SHIPPED_DATE.atStartOfDay());

        var id = SalesOrder.class.getDeclaredField("id");
        id.setAccessible(true);
        id.set(order, ORDER_ID);

        when(orders.findForUpdateBySoNumber(ORDER_NUMBER)).thenReturn(Optional.of(order));
        when(lines.findAllBySoIdOrderByLineNoAsc(ORDER_ID)).thenReturn(List.of(
                new SalesOrderLine(ORDER_ID, 1, SKU, "브레이크 패드 전륜", "SET", BigDecimal.valueOf(38500), 10)));
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        service = new SalesOrderService(orders, lines, deliveries, Optional.empty(), Optional.empty(),
                transactions, Optional.of(inventory), JsonMapper.builder().build());
    }

    @Test
    void firstStockInsufficientRejectionClearsProgressAndPreservesInventoryError() {
        StockChangeRejectedException rejection = stockInsufficient();
        when(inventory.prepareChange(anyString())).thenReturn(() -> {
            assertEquals(SalesOrder.SHIPMENT_CHANGE_TYPE, order.getInventoryChangeType());
            assertNotNull(order.getInventoryRequest());
            throw rejection;
        });

        StockChangeRejectedException failure = assertThrows(StockChangeRejectedException.class,
                () -> service.shipSalesOrder(ORDER_NUMBER, new SalesOrderShipRequest(SHIPPED_DATE), FIRST_ACTOR));

        assertSame(rejection, failure);
        assertEquals(SalesOrderStatus.APPROVED, order.getStatus());
        assertNull(order.getInventoryChangeType());
        assertNull(order.getInventoryRequest());
        verifyNoInteractions(deliveries);
    }

    @Test
    void retryStockInsufficientRejectionKeepsUnresolvedFirstSnapshot() {
        StockChangeUnavailableException timeout = new StockChangeUnavailableException("Inventory 응답 지연");
        StockChangeRejectedException rejection = stockInsufficient();
        when(inventory.findResult(ORDER_NUMBER, SalesOrder.SHIPMENT_CHANGE_TYPE)).thenReturn(
                new InventoryStockChangeResultResponse(InventoryStockChangeResultResponse.Status.NOT_APPLIED, null));
        when(inventory.prepareChange(anyString())).thenReturn(() -> {
            throw timeout;
        }).thenReturn(() -> {
            throw rejection;
        });

        assertThrows(StockChangeUnavailableException.class,
                () -> service.shipSalesOrder(ORDER_NUMBER, new SalesOrderShipRequest(SHIPPED_DATE), FIRST_ACTOR));
        String firstRequestJson = order.getInventoryRequest();
        assertNotNull(firstRequestJson);
        assertEquals(SalesOrder.SHIPMENT_CHANGE_TYPE, order.getInventoryChangeType());

        StockChangeUnavailableException failure = assertThrows(StockChangeUnavailableException.class,
                () -> service.shipSalesOrder(ORDER_NUMBER, new SalesOrderShipRequest(SHIPPED_DATE), RETRY_ACTOR));

        assertSame(rejection, failure.getCause());
        assertEquals(SalesOrderStatus.APPROVED, order.getStatus());
        assertEquals(SalesOrder.SHIPMENT_CHANGE_TYPE, order.getInventoryChangeType());
        assertEquals(firstRequestJson, order.getInventoryRequest());
        assertTrue(order.isShipmentRetryStarted());
        verify(inventory, times(2)).prepareChange(firstRequestJson);
        verify(inventory, times(2)).findResult(ORDER_NUMBER, SalesOrder.SHIPMENT_CHANGE_TYPE);
        verifyNoInteractions(deliveries);
    }

    @Test
    void firstStockInsufficientRejectionKeepsProgressWhenAnotherWorkerHasClaimedReplay() {
        StockChangeRejectedException rejection = stockInsufficient();
        when(inventory.prepareChange(anyString())).thenReturn(() -> {
            assertNotNull(order.getInventoryRequest());
            order.markShipmentRetryStarted();
            throw rejection;
        });

        StockChangeUnavailableException failure = assertThrows(StockChangeUnavailableException.class,
                () -> service.shipSalesOrder(ORDER_NUMBER, new SalesOrderShipRequest(SHIPPED_DATE), FIRST_ACTOR));

        assertSame(rejection, failure.getCause());
        assertEquals(SalesOrderStatus.APPROVED, order.getStatus());
        assertEquals(SalesOrder.SHIPMENT_CHANGE_TYPE, order.getInventoryChangeType());
        assertNotNull(order.getInventoryRequest());
        assertTrue(order.isShipmentRetryStarted());
        verify(inventory).prepareChange(order.getInventoryRequest());
        verifyNoInteractions(deliveries);
    }

    private static StockChangeRejectedException stockInsufficient() {
        return new StockChangeRejectedException(409, new ApiResponse.ErrorBody(
                "STOCK_INSUFFICIENT", "가용 재고가 부족합니다.", Map.of("items", List.of(Map.of(
                        "sku", SKU, "requestedQuantity", 10, "availableQuantity", 4)))));
    }
}
