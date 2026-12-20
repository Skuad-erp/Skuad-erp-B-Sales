package com.skuad.sales.service;

import com.skuad.sales.client.inventory.InventoryStockChangeClient;
import com.skuad.sales.client.inventory.InventoryStockChangeClient.StockChangeRejectedException;
import com.skuad.sales.client.inventory.InventoryStockChangeClient.StockChangeUnavailableException;
import com.skuad.sales.client.inventory.InventoryStockChangeRequest;
import com.skuad.sales.client.inventory.InventoryStockChangeResponse;
import com.skuad.sales.client.inventory.InventoryStockChangeResultResponse;
import com.skuad.sales.dto.ApiResponse;
import com.skuad.sales.dto.SalesOrderArrivalRequest;
import com.skuad.sales.entity.SalesDelivery;
import com.skuad.sales.entity.SalesOrder;
import com.skuad.sales.entity.SalesOrderLine;
import com.skuad.sales.entity.SalesOrderStatus;
import com.skuad.sales.repository.SalesDeliveryRepository;
import com.skuad.sales.repository.SalesOrderLineRepository;
import com.skuad.sales.repository.SalesOrderRepository;
import com.skuad.sales.repository.ShipmentDraftProgressRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SalesOrderArrivalRecoveryTest {

    private static final long ORDER_ID = 42L;
    private static final String ORDER_NUMBER = "SO-2026-0005";
    private static final String BRANCH = "WH-BR-038";
    private static final String SKU = "BRK-PAD-FR-001";
    private static final String ARRIVAL = SalesOrder.ARRIVAL_CHANGE_TYPE;
    private static final String DB_URL = "jdbc:postgresql://localhost/test";
    private static final String DB_USERNAME = "test";
    private static final String DB_PASSWORD = "test";
    private static final InventoryStockChangeRequest.Actor FIRST_ACTOR =
            new InventoryStockChangeRequest.Actor("BR002", "도착 담당자");
    private static final InventoryStockChangeRequest.Actor RETRY_ACTOR =
            new InventoryStockChangeRequest.Actor("BR003", "재시도 담당자");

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
    @Mock
    private Connection connection;
    @Mock
    private PreparedStatement lockStatement;
    @Mock
    private ResultSet lockResult;
    @Mock
    private Supplier<InventoryStockChangeResponse> sendArrival;

    private final LocalDate receivedDate = LocalDate.now(ZoneId.of("Asia/Seoul")).minusDays(1);
    private final SalesOrderArrivalRequest request = new SalesOrderArrivalRequest(
            receivedDate, "DAMAGED", "포장 파손", List.of(new SalesOrderArrivalRequest.Line(1, 8)));
    private SalesOrder order;
    private SalesDelivery delivery;
    private SalesOrderLine line;
    private SalesOrderService service;

    @BeforeEach
    void setUp() throws ReflectiveOperationException, SQLException {
        LocalDate shippedDate = receivedDate.minusDays(1);
        order = SalesOrder.builder()
                .soNumber(ORDER_NUMBER)
                .fromWarehouseCode("WH-HQ-002")
                .toWarehouseCode(BRANCH)
                .requestedBy("BR002")
                .requestedAt(shippedDate.atStartOfDay())
                .build();
        order.completeShipment();
        var id = SalesOrder.class.getDeclaredField("id");
        id.setAccessible(true);
        id.set(order, ORDER_ID);

        line = new SalesOrderLine(ORDER_ID, 1, SKU, "브레이크 패드 전륜", "SET", BigDecimal.valueOf(38500), 10);
        delivery = new SalesDelivery(ORDER_ID);
        delivery.recordShipment("HQ001", null, shippedDate, shippedDate.atStartOfDay());
        service = new SalesOrderService(orders, lines, deliveries, Optional.empty(), Optional.empty(),
                transactions, Optional.of(inventory), JsonMapper.builder().build(), draftProgress);
        var lockDataSource = SalesOrderService.class.getDeclaredField("arrivalLockDataSource");
        lockDataSource.setAccessible(true);
        var dataSourceProperties = new DataSourceProperties();
        dataSourceProperties.setUrl(DB_URL);
        dataSourceProperties.setUsername(DB_USERNAME);
        dataSourceProperties.setPassword(DB_PASSWORD);
        lockDataSource.set(service, dataSourceProperties);

        when(orders.findBySoNumberAndToWarehouseCode(ORDER_NUMBER, BRANCH)).thenReturn(Optional.of(order));
        when(orders.findForUpdateBySoNumberAndToWarehouseCode(ORDER_NUMBER, BRANCH)).thenReturn(Optional.of(order));
        when(lines.findAllBySoIdOrderByLineNoAsc(ORDER_ID)).thenReturn(List.of(line));
        when(deliveries.findById(ORDER_ID)).thenReturn(Optional.of(delivery));
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(connection.prepareStatement(anyString())).thenReturn(lockStatement);
        when(lockStatement.executeQuery()).thenReturn(lockResult);
        when(lockResult.next()).thenReturn(true);
        when(lockResult.getBoolean(1)).thenReturn(true);
        when(inventory.prepareChange(anyString())).thenReturn(sendArrival);
    }

    @Test
    void lostFirstResponseCompletesFromAppliedWithoutSendingAnotherPost() {
        when(sendArrival.get()).thenAnswer(invocation -> {
            assertEquals(ARRIVAL, order.getInventoryChangeType());
            assertNotNull(order.getInventoryRequest());
            throw new StockChangeUnavailableException("Inventory 응답 유실");
        });
        when(inventory.findResult(ORDER_NUMBER, ARRIVAL)).thenReturn(applied());

        try (var driver = mockConnection()) {
            assertEquals(SalesOrderStatus.RECEIVED,
                    service.arriveSalesOrder(ORDER_NUMBER, BRANCH, request, FIRST_ACTOR));
        }

        assertEquals(SalesOrderStatus.RECEIVED, order.getStatus());
        assertEquals(8, line.getReceivedQuantity());
        assertEquals(FIRST_ACTOR.employeeNumber(), delivery.getReceivedBy());
        assertEquals(FIRST_ACTOR.name(), delivery.getReceivedByNameSnapshot());
        assertEquals(receivedDate, delivery.getReceivedDate());
        assertEquals("포장 파손", delivery.getArrivalDifferenceNote());
        assertNull(order.getInventoryRequest());
        assertNull(order.getInventoryChangeType());
        var calls = inOrder(inventory, sendArrival);
        calls.verify(inventory).prepareChange(anyString());
        calls.verify(sendArrival).get();
        calls.verify(inventory).findResult(ORDER_NUMBER, ARRIVAL);
        verifyNoMoreInteractions(inventory, sendArrival);
    }

    @Test
    void recoveryByAnotherEmployeeKeepsTheFirstArrivalActor() {
        when(sendArrival.get()).thenThrow(new StockChangeUnavailableException("Inventory 응답 유실"));
        when(inventory.findResult(ORDER_NUMBER, ARRIVAL)).thenReturn(
                new InventoryStockChangeResultResponse(InventoryStockChangeResultResponse.Status.NOT_APPLIED, null),
                applied());

        try (var driver = mockConnection()) {
            assertThrows(StockChangeUnavailableException.class,
                    () -> service.arriveSalesOrder(ORDER_NUMBER, BRANCH, request, FIRST_ACTOR));
            assertEquals(SalesOrderStatus.RECEIVED,
                    service.arriveSalesOrder(ORDER_NUMBER, BRANCH, request, RETRY_ACTOR));
        }

        assertEquals(FIRST_ACTOR.employeeNumber(), delivery.getReceivedBy());
        assertEquals(FIRST_ACTOR.name(), delivery.getReceivedByNameSnapshot());
        assertNull(order.getInventoryRequest());
        verify(sendArrival).get();
    }

    @Test
    void connectionCloseFailureDoesNotOverrideConfirmedArrival() throws SQLException {
        when(sendArrival.get()).thenReturn(stockChanged(false));
        doThrow(new SQLException("잠금 연결 정리 실패")).when(connection).close();

        try (var driver = mockConnection()) {
            assertEquals(SalesOrderStatus.RECEIVED,
                    service.arriveSalesOrder(ORDER_NUMBER, BRANCH, request, FIRST_ACTOR));
        }

        assertEquals(SalesOrderStatus.RECEIVED, order.getStatus());
        assertEquals(FIRST_ACTOR.name(), delivery.getReceivedByNameSnapshot());
        assertNull(order.getInventoryRequest());
        verify(connection).close();
    }

    @Test
    void confirmedKeyMismatchRemainsPendingWhenTheSameInputIsRetried() {
        var rejection = new StockChangeRejectedException(422, new ApiResponse.ErrorBody(
                "STOCK_CHANGE_KEY_MISMATCH", "최초 요청과 내용이 다릅니다.", Map.of("lineCount", 1)));
        when(sendArrival.get()).thenThrow(rejection);
        when(inventory.findResult(ORDER_NUMBER, ARRIVAL)).thenReturn(applied());

        try (var driver = mockConnection()) {
            var first = assertThrows(StockChangeRejectedException.class,
                    () -> service.arriveSalesOrder(ORDER_NUMBER, BRANCH, request, FIRST_ACTOR));
            var retry = assertThrows(StockChangeRejectedException.class,
                    () -> service.arriveSalesOrder(ORDER_NUMBER, BRANCH, request, FIRST_ACTOR));
            assertEquals(first.getHttpStatus(), retry.getHttpStatus());
            assertEquals(first.getError(), retry.getError());
        }

        assertEquals(SalesOrderStatus.SHIPPED, order.getStatus());
        assertEquals(ARRIVAL, order.getInventoryChangeType());
        assertNull(delivery.getReceivedBy());
        verify(inventory).prepareChange(anyString());
        verify(sendArrival).get();
        verify(inventory).findResult(ORDER_NUMBER, ARRIVAL);
        verifyNoMoreInteractions(inventory, sendArrival);
    }

    private MockedStatic<DriverManager> mockConnection() {
        var driver = mockStatic(DriverManager.class);
        driver.when(() -> DriverManager.getConnection(DB_URL, DB_USERNAME, DB_PASSWORD)).thenReturn(connection);
        return driver;
    }

    private InventoryStockChangeResultResponse applied() {
        return new InventoryStockChangeResultResponse(
                InventoryStockChangeResultResponse.Status.APPLIED, stockChanged(null));
    }

    private InventoryStockChangeResponse stockChanged(Boolean replayed) {
        return new InventoryStockChangeResponse(ARRIVAL, ORDER_NUMBER, BRANCH, null, receivedDate,
                receivedDate.atTime(10, 15).atOffset(ZoneOffset.ofHours(9)), replayed,
                List.of(new InventoryStockChangeResponse.LineResult(1, SKU, 8, 10)));
    }
}
