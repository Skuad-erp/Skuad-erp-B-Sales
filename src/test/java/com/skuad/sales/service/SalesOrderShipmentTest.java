package com.skuad.sales.service;

import com.skuad.sales.client.inventory.InventoryStockChangeClient;
import com.skuad.sales.client.inventory.InventoryStockChangeClient.StockChangeRejectedException;
import com.skuad.sales.client.inventory.InventoryStockChangeClient.StockChangeUnavailableException;
import com.skuad.sales.client.inventory.InventoryStockChangeRequest;
import com.skuad.sales.client.inventory.InventoryStockChangeResponse;
import com.skuad.sales.client.inventory.InventoryStockChangeResultResponse;
import com.skuad.sales.dto.ApiResponse;
import com.skuad.sales.dto.SalesOrderShipRequest;
import com.skuad.sales.entity.SalesDelivery;
import com.skuad.sales.entity.SalesOrder;
import com.skuad.sales.entity.SalesOrderLine;
import com.skuad.sales.entity.SalesOrderStatus;
import com.skuad.sales.repository.SalesDeliveryRepository;
import com.skuad.sales.repository.SalesOrderLineRepository;
import com.skuad.sales.repository.SalesOrderRepository;
import com.skuad.sales.repository.ShipmentDraftProgressRepository;
import com.skuad.sales.service.SalesOrderService.SalesOrderStatusConflictException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    private static final InventoryStockChangeResultResponse NOT_APPLIED =
            new InventoryStockChangeResultResponse(InventoryStockChangeResultResponse.Status.NOT_APPLIED, null);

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
    @Mock
    private ShipmentDraftProgressRepository draftProgress;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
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
        order.approve("HQ003", null, SHIPPED_DATE.atStartOfDay());

        var id = SalesOrder.class.getDeclaredField("id");
        id.setAccessible(true);
        id.set(order, ORDER_ID);

        when(orders.findForUpdateBySoNumber(ORDER_NUMBER)).thenReturn(Optional.of(order));
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        service = newService();
    }

    @Test
    void recoveryByAnotherEmployeeKeepsTheFirstShipmentActor() {
        givenNewShipmentLines();
        var replay = new InventoryStockChangeResponse(SalesOrder.SHIPMENT_CHANGE_TYPE, ORDER_NUMBER,
                order.getFromWarehouseCode(), order.getToWarehouseCode(), SHIPPED_DATE,
                SHIPPED_DATE.atStartOfDay().atOffset(ZoneOffset.ofHours(9)), true,
                List.of(new InventoryStockChangeResponse.LineResult(1, SKU, 10, 1)));
        when(inventory.findResult(ORDER_NUMBER, SalesOrder.SHIPMENT_CHANGE_TYPE)).thenReturn(NOT_APPLIED,
                new InventoryStockChangeResultResponse(InventoryStockChangeResultResponse.Status.APPLIED, replay));
        when(inventory.prepareChange(anyString())).thenReturn(() -> {
            throw new StockChangeUnavailableException("Inventory 응답 유실");
        }).thenReturn(() -> replay);

        var request = new SalesOrderShipRequest(SHIPPED_DATE);
        assertThrows(StockChangeUnavailableException.class,
                () -> service.shipSalesOrder(ORDER_NUMBER, request, FIRST_ACTOR));
        String firstRequestJson = shipmentProgress().requestJson();

        assertEquals(SalesOrderStatus.SHIPPED, service.shipSalesOrder(ORDER_NUMBER, request, RETRY_ACTOR));

        var savedDelivery = ArgumentCaptor.forClass(SalesDelivery.class);
        verify(deliveries).save(savedDelivery.capture());
        assertEquals(FIRST_ACTOR.employeeNumber(), savedDelivery.getValue().getShippedBy());
        assertEquals(FIRST_ACTOR.name(), savedDelivery.getValue().getShippedByNameSnapshot());
        verify(inventory, times(2)).prepareChange(firstRequestJson);
    }

    @Test
    void firstStockInsufficientRejectionClearsProgressAndPreservesInventoryError() {
        givenNewShipmentLines();
        StockChangeRejectedException rejection = stockInsufficient();
        when(inventory.prepareChange(anyString())).thenReturn(() -> {
            assertEquals(SalesOrder.SHIPMENT_CHANGE_TYPE, order.getInventoryChangeType());
            assertEquals(1, shipmentProgress().pendingAttempts().size());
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
        givenNewShipmentLines();
        StockChangeUnavailableException timeout = new StockChangeUnavailableException("Inventory 응답 지연");
        StockChangeRejectedException rejection = stockInsufficient();
        when(inventory.findResult(ORDER_NUMBER, SalesOrder.SHIPMENT_CHANGE_TYPE)).thenReturn(NOT_APPLIED);
        when(inventory.prepareChange(anyString())).thenReturn(() -> {
            throw timeout;
        }).thenReturn(() -> {
            assertEquals(2, shipmentProgress().pendingAttempts().size());
            throw rejection;
        });

        assertThrows(StockChangeUnavailableException.class,
                () -> service.shipSalesOrder(ORDER_NUMBER, new SalesOrderShipRequest(SHIPPED_DATE), FIRST_ACTOR));
        StoredShipment firstProgress = shipmentProgress();
        assertEquals(1, firstProgress.pendingAttempts().size());
        assertEquals(FIRST_ACTOR,
                jsonMapper.readValue(firstProgress.requestJson(), InventoryStockChangeRequest.class).actor());
        assertEquals(SalesOrder.SHIPMENT_CHANGE_TYPE, order.getInventoryChangeType());

        StockChangeUnavailableException failure = assertThrows(StockChangeUnavailableException.class,
                () -> service.shipSalesOrder(ORDER_NUMBER, new SalesOrderShipRequest(SHIPPED_DATE), RETRY_ACTOR));

        assertSame(rejection, failure.getCause());
        assertEquals(SalesOrderStatus.APPROVED, order.getStatus());
        assertEquals(SalesOrder.SHIPMENT_CHANGE_TYPE, order.getInventoryChangeType());
        assertEquals(firstProgress, shipmentProgress());
        verify(inventory, times(2)).prepareChange(firstProgress.requestJson());
        verify(inventory, times(2)).findResult(ORDER_NUMBER, SalesOrder.SHIPMENT_CHANGE_TYPE);
        verifyNoInteractions(deliveries);
    }

    @Test
    void clearsProgressAfterBothWorkersConfirmTheirShipmentAttemptsWereRejected() {
        givenNewShipmentLines();
        SalesOrderService secondService = newService();
        StockChangeRejectedException firstRejection = stockInsufficient();
        StockChangeRejectedException secondRejection = stockInsufficient();
        when(inventory.findResult(ORDER_NUMBER, SalesOrder.SHIPMENT_CHANGE_TYPE)).thenReturn(NOT_APPLIED);
        when(inventory.prepareChange(anyString())).thenReturn(() -> {
            StoredShipment firstProgress = shipmentProgress();
            assertEquals(1, firstProgress.pendingAttempts().size());
            StockChangeUnavailableException retryFailure = assertThrows(StockChangeUnavailableException.class,
                    () -> secondService.shipSalesOrder(
                            ORDER_NUMBER, new SalesOrderShipRequest(SHIPPED_DATE), RETRY_ACTOR));
            assertSame(secondRejection, retryFailure.getCause());
            assertEquals(firstProgress, shipmentProgress());
            verify(inventory, times(2)).prepareChange(firstProgress.requestJson());
            throw firstRejection;
        }).thenReturn(() -> {
            assertEquals(2, shipmentProgress().pendingAttempts().size());
            throw secondRejection;
        });

        StockChangeRejectedException failure = assertThrows(StockChangeRejectedException.class,
                () -> service.shipSalesOrder(ORDER_NUMBER, new SalesOrderShipRequest(SHIPPED_DATE), FIRST_ACTOR));

        assertSame(firstRejection, failure);
        assertEquals(SalesOrderStatus.APPROVED, order.getStatus());
        assertNull(order.getInventoryChangeType());
        assertNull(order.getInventoryRequest());
        verifyNoInteractions(deliveries);
    }

    @Test
    void retryRejectionKeepsShipmentFromLegacyRawRequestUnresolved() {
        String requestJson = jsonMapper.writeValueAsString(new InventoryStockChangeRequest(
                SalesOrder.SHIPMENT_CHANGE_TYPE, ORDER_NUMBER, order.getFromWarehouseCode(),
                order.getToWarehouseCode(), SHIPPED_DATE, FIRST_ACTOR,
                List.of(new InventoryStockChangeRequest.Line(1, SKU, 10))));
        order.saveShipmentProgress(requestJson);
        StockChangeRejectedException rejection = stockInsufficient();
        when(inventory.findResult(ORDER_NUMBER, SalesOrder.SHIPMENT_CHANGE_TYPE)).thenReturn(NOT_APPLIED);
        when(inventory.prepareChange(requestJson)).thenReturn(() -> {
            assertEquals(requestJson, order.getInventoryRequest());
            verify(draftProgress).markRetryStarted(ORDER_ID);
            throw rejection;
        });

        StockChangeUnavailableException failure = assertThrows(StockChangeUnavailableException.class,
                () -> service.shipSalesOrder(ORDER_NUMBER, new SalesOrderShipRequest(SHIPPED_DATE), RETRY_ACTOR));

        assertSame(rejection, failure.getCause());
        assertEquals(SalesOrderStatus.APPROVED, order.getStatus());
        assertEquals(SalesOrder.SHIPMENT_CHANGE_TYPE, order.getInventoryChangeType());
        assertEquals(requestJson, order.getInventoryRequest());
        verifyNoInteractions(deliveries);
    }

    @Test
    void recoveryOnlyModeBlocksNewShipmentAndAllowsReplayOfSavedBody() throws ReflectiveOperationException {
        var shipmentStartEnabled = SalesOrderService.class.getDeclaredField("shipmentStartEnabled");
        shipmentStartEnabled.setAccessible(true);
        shipmentStartEnabled.setBoolean(service, false);

        var request = new SalesOrderShipRequest(SHIPPED_DATE);
        assertThrows(SalesOrderStatusConflictException.class,
                () -> service.shipSalesOrder(ORDER_NUMBER, request, FIRST_ACTOR));
        assertEquals(SalesOrderStatus.APPROVED, order.getStatus());
        assertNull(order.getInventoryChangeType());
        assertNull(order.getInventoryRequest());
        verifyNoInteractions(inventory);

        String firstRequestJson = jsonMapper.writeValueAsString(new InventoryStockChangeRequest(
                SalesOrder.SHIPMENT_CHANGE_TYPE, ORDER_NUMBER, order.getFromWarehouseCode(),
                order.getToWarehouseCode(), SHIPPED_DATE, FIRST_ACTOR,
                List.of(new InventoryStockChangeRequest.Line(1, SKU, 10))));
        order.saveShipmentProgress(firstRequestJson);
        StockChangeRejectedException rejection = stockInsufficient();
        when(inventory.findResult(ORDER_NUMBER, SalesOrder.SHIPMENT_CHANGE_TYPE)).thenReturn(NOT_APPLIED);
        when(inventory.prepareChange(firstRequestJson)).thenReturn(() -> {
            assertEquals(firstRequestJson, order.getInventoryRequest());
            verify(draftProgress).markRetryStarted(ORDER_ID);
            throw rejection;
        });

        StockChangeUnavailableException failure = assertThrows(StockChangeUnavailableException.class,
                () -> service.shipSalesOrder(ORDER_NUMBER, request, RETRY_ACTOR));

        assertSame(rejection, failure.getCause());
        assertEquals(firstRequestJson, order.getInventoryRequest());
        verify(inventory).prepareChange(firstRequestJson);
        verifyNoInteractions(deliveries);
    }

    private SalesOrderService newService() {
        return new SalesOrderService(orders, lines, deliveries, Optional.empty(), Optional.empty(),
                transactions, Optional.of(inventory), jsonMapper, draftProgress);
    }

    private void givenNewShipmentLines() {
        when(lines.findAllBySoIdOrderByLineNoAsc(ORDER_ID)).thenReturn(List.of(
                new SalesOrderLine(ORDER_ID, 1, SKU, "브레이크 패드 전륜", "SET", BigDecimal.valueOf(38500), 10)));
    }

    private StoredShipment shipmentProgress() {
        assertNotNull(order.getInventoryRequest());
        return jsonMapper.readValue(order.getInventoryRequest(), StoredShipment.class);
    }

    private record StoredShipment(
            String requestJson, String generation, List<String> pendingAttempts, boolean legacyUncertain
    ) {
    }

    private static StockChangeRejectedException stockInsufficient() {
        return new StockChangeRejectedException(409, new ApiResponse.ErrorBody(
                "STOCK_INSUFFICIENT", "가용 재고가 부족합니다.", Map.of("lines", List.of(Map.of(
                        "lineNo", 1, "sku", SKU, "requestedQuantity", 10, "currentQuantity", 4)))));
    }
}
