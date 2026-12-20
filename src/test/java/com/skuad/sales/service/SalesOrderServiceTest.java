package com.skuad.sales.service;

import com.skuad.sales.client.inventory.InventoryStockChangeRequest.Actor;
import com.skuad.sales.client.inventory.InventoryWarehouseClient;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.SearchUnavailableException;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.StockLookupUnavailableException;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.WarehouseDetails;
import com.skuad.sales.client.item.ItemLookupClient;
import com.skuad.sales.client.item.ItemLookupClient.ItemLookupResponse;
import com.skuad.sales.client.item.ItemLookupClient.LookupItem;
import com.skuad.sales.dto.SalesOrderDetailResponse;
import com.skuad.sales.dto.SalesOrderListRequest;
import com.skuad.sales.entity.SalesDelivery;
import com.skuad.sales.entity.SalesOrder;
import com.skuad.sales.entity.SalesOrderLine;
import com.skuad.sales.entity.SalesOrderStatus;
import com.skuad.sales.entity.SalesOrderUrgency;
import com.skuad.sales.exception.SalesOrderNotFoundException;
import com.skuad.sales.repository.*;
import com.skuad.sales.service.SalesOrderService.InvalidListRequestException;
import com.skuad.sales.service.SalesOrderService.PreparedCreateLine;
import com.skuad.sales.service.SalesOrderService.Requester;
import com.skuad.sales.service.SalesOrderService.SalesOrderStatusConflictException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SalesOrderServiceTest {

    @Mock
    private SalesOrderRepository salesOrderRepository;

    @Mock
    private SalesOrderLineRepository salesOrderLineRepository;

    @Mock
    private SalesDeliveryRepository salesDeliveryRepository;

    @Mock
    private PlatformTransactionManager transactionManager;

    private SalesOrderService salesOrderService;

    @Mock
    private ShipmentDraftProgressRepository shipmentDraftProgressRepository;

    @BeforeEach
    void setUp() {
        salesOrderService = new SalesOrderService(salesOrderRepository, salesOrderLineRepository,
                salesDeliveryRepository, Optional.empty(), Optional.empty(), transactionManager,
                Optional.empty(), JsonMapper.builder().build(), shipmentDraftProgressRepository);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "BRANCH_STAFF")
    void savesTheRequesterSnapshotIncludingAnUnknownRole(String requesterRole) {
        var requestedAt = LocalDateTime.of(2026, 12, 17, 9, 30);
        var requester = new Requester("BR002", "발주 직원", requesterRole);
        var line = new PreparedCreateLine("ENG-OIL-5W30-1L", 2, "엔진오일", "EA", BigDecimal.valueOf(8500));
        when(salesOrderRepository.nextSalesOrderSequence()).thenReturn(7L);
        when(salesOrderRepository.save(any(SalesOrder.class))).thenAnswer(call -> call.getArgument(0));

        salesOrderService.saveRequestedSalesOrder("WH-HQ-001", "WH-BR-001", SalesOrderUrgency.NORMAL,
                requester, requestedAt, requestedAt.toLocalDate().plusDays(7), null, List.of(line));

        var saved = ArgumentCaptor.forClass(SalesOrder.class);
        verify(salesOrderRepository).save(saved.capture());
        assertEquals("BR002", saved.getValue().getRequestedBy());
        assertEquals("발주 직원", saved.getValue().getRequesterNameSnapshot());
        assertEquals(requesterRole, saved.getValue().getRequesterRoleSnapshot());
    }

    @Test
    void rejectsOrderFromAnotherBranch() {
        String soNumber = "SO-2026-0001";
        String branchCode = "WH-BR-004";
        when(salesOrderRepository.findBySoNumberAndToWarehouseCode(soNumber, branchCode))
                .thenReturn(Optional.empty());

        assertThrows(SalesOrderNotFoundException.class,
                () -> salesOrderService.getBranchSalesOrder(soNumber, branchCode));
    }

    @ParameterizedTest
    @EnumSource(value = SalesOrderStatus.class, names = {"CANCELED", "RECEIVED"})
    void exposesActorNamesOnHeadquartersAndOwnBranchDetails(SalesOrderStatus status)
            throws ReflectiveOperationException {
        String soNumber = "SO-2026-0012";
        String branchCode = "WH-BR-001";
        var time = LocalDateTime.of(2026, 12, 17, 9, 30);
        SalesOrder order = SalesOrder.builder()
                .soNumber(soNumber)
                .fromWarehouseCode("WH-HQ-001")
                .toWarehouseCode(branchCode)
                .requestedBy("BR002")
                .requesterNameSnapshot("요청자")
                .requestedAt(time)
                .build();
        var id = SalesOrder.class.getDeclaredField("id");
        id.setAccessible(true);
        id.set(order, 1L);
        order.approve("HQ001", "승인자", time.plusHours(1));

        if (status == SalesOrderStatus.CANCELED) {
            order.cancel("BR003", "취소자", time.plusHours(2));
        } else {
            var delivery = new SalesDelivery(order.getId());
            delivery.recordShipment("HQ002", "출고자", time.toLocalDate(), time.plusHours(2));
            order.completeShipment();
            delivery.recordArrival("BR004", "수령자", time.toLocalDate(), time.plusHours(3), null, null);
            order.completeArrival();
            when(salesDeliveryRepository.findById(order.getId())).thenReturn(Optional.of(delivery));
        }

        when(salesOrderRepository.findBySoNumber(soNumber)).thenReturn(Optional.of(order));
        when(salesOrderRepository.findBySoNumberAndToWarehouseCode(soNumber, branchCode))
                .thenReturn(Optional.of(order));
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        SalesOrderDetailResponse detail = salesOrderService.getSalesOrder(soNumber);

        assertEquals(detail, salesOrderService.getBranchSalesOrder(soNumber, branchCode));
        assertEquals("요청자", detail.requesterName());
        assertEquals("승인자", detail.approvedByName());
        if (status == SalesOrderStatus.CANCELED) {
            assertEquals("취소자", detail.canceledByName());
            assertNull(detail.shippedByName());
            assertNull(detail.receivedByName());
        } else {
            assertNull(detail.canceledByName());
            assertEquals("출고자", detail.shippedByName());
            assertEquals("수령자", detail.receivedByName());
        }
    }

    @Test
    void rejectsCancellationWhenOrderIsOutsideTheLockedBranchScope() {
        String soNumber = "SO-2026-0001";
        String branchCode = "WH-BR-004";
        when(salesOrderRepository.findForUpdateBySoNumberAndToWarehouseCode(soNumber, branchCode))
                .thenReturn(Optional.empty());

        assertThrows(SalesOrderNotFoundException.class,
                () -> salesOrderService.cancelSalesOrder(soNumber, new Actor("BR004", null), branchCode, "BRANCH_MANAGER"));
        verify(salesOrderRepository).findForUpdateBySoNumberAndToWarehouseCode(soNumber, branchCode);
    }

    @Test
    void rejectsStaffCancellationOfCoworkersOrderUsingAnOwnerScopedLockQuery() {
        String soNumber = "SO-2026-0001";
        String branchCode = "WH-BR-001";
        String employeeNumber = "BR002";
        when(salesOrderRepository.findForUpdateBySoNumberAndToWarehouseCodeAndRequestedBy(
                soNumber, branchCode, employeeNumber)).thenReturn(Optional.empty());
        when(salesOrderRepository.findBySoNumberAndToWarehouseCode(soNumber, branchCode))
                .thenReturn(Optional.of(mock(SalesOrder.class)));

        assertThrows(AccessDeniedException.class,
                () -> salesOrderService.cancelSalesOrder(
                        soNumber, new Actor(employeeNumber, null), branchCode, "BRANCH_STAFF"));
        verify(salesOrderRepository).findForUpdateBySoNumberAndToWarehouseCodeAndRequestedBy(
                soNumber, branchCode, employeeNumber);
    }

    @Test
    void keepsHeadquartersOrderDetailWhenStockLookupFails() {
        String soNumber = "SO-2026-0001";
        String warehouseCode = "WH-HQ-001";
        String sku = "ENG-OIL-5W30-1L";
        SalesOrder order = mock(SalesOrder.class);
        when(order.getId()).thenReturn(1L);
        when(order.getSoNumber()).thenReturn(soNumber);
        when(order.getFromWarehouseCode()).thenReturn(warehouseCode);
        when(order.getStatus()).thenReturn(SalesOrderStatus.REJECTED);
        when(order.getRequestedBy()).thenReturn("BR001");
        when(order.getRejectionReasonCode()).thenReturn("OTHER");
        when(order.getRejectionNote()).thenReturn("요청을 다시 확인해 주세요.");
        when(salesOrderRepository.findBySoNumber(soNumber)).thenReturn(Optional.of(order));
        SalesOrderLine line = SalesOrderLine.builder()
                .soId(1L)
                .lineNo(1)
                .sku(sku)
                .unitPriceSnapshot(BigDecimal.valueOf(8500))
                .orderedQuantity(2)
                .build();
        when(salesOrderLineRepository.findAllBySoIdOrderByLineNoAsc(1L)).thenReturn(List.of(line));

        InventoryWarehouseClient inventoryClient = mock(InventoryWarehouseClient.class);
        when(inventoryClient.getStockAvailability(warehouseCode, List.of(sku)))
                .thenThrow(new StockLookupUnavailableException("Inventory 가용재고 조회에 실패했습니다."));
        TransactionStatus readTransaction = mock(TransactionStatus.class);
        when(transactionManager.getTransaction(any())).thenReturn(readTransaction);
        salesOrderService = new SalesOrderService(salesOrderRepository, salesOrderLineRepository,
                salesDeliveryRepository, Optional.of(inventoryClient), Optional.empty(), transactionManager,
                Optional.empty(), JsonMapper.builder().build(), shipmentDraftProgressRepository);

        SalesOrderDetailResponse detail = salesOrderService.getSalesOrder(soNumber);

        assertEquals(soNumber, detail.soNumber());
        assertEquals(SalesOrderStatus.REJECTED, detail.status());
        assertEquals("OTHER", detail.rejectionReasonCode());
        assertEquals("요청을 다시 확인해 주세요.", detail.rejectionNote());
        assertEquals("BR001", detail.requestedBy());
        assertNull(detail.requesterName());
        assertNull(detail.approvedByName());
        assertNull(detail.canceledByName());
        assertNull(detail.shippedByName());
        assertNull(detail.receivedByName());
        assertEquals(1, detail.lines().size());
        assertEquals(sku, detail.lines().get(0).sku());
        assertNull(detail.lines().get(0).availableQuantity());

        ArgumentCaptor<TransactionDefinition> readDefinition = ArgumentCaptor.forClass(TransactionDefinition.class);
        InOrder calls = inOrder(transactionManager, inventoryClient);
        calls.verify(transactionManager).getTransaction(readDefinition.capture());
        calls.verify(transactionManager).commit(readTransaction);
        calls.verify(inventoryClient).getStockAvailability(warehouseCode, List.of(sku));
        assertTrue(readDefinition.getValue().isReadOnly());
        assertEquals(TransactionDefinition.ISOLATION_REPEATABLE_READ, readDefinition.getValue().getIsolationLevel());
    }

    @Test
    void reportsStatusConflictWhenOrderIsRejectedWhileApprovalChecksStock() {
        String soNumber = "SO-2026-0001";
        String warehouseCode = "WH-HQ-001";
        String branchCode = "WH-BR-001";
        String sku = "ENG-OIL-5W30-1L";
        SalesOrder requestedOrder = mock(SalesOrder.class);
        when(requestedOrder.getId()).thenReturn(1L);
        when(requestedOrder.getStatus()).thenReturn(SalesOrderStatus.REQUESTED);
        when(requestedOrder.getFromWarehouseCode()).thenReturn(warehouseCode);
        when(requestedOrder.getToWarehouseCode()).thenReturn(branchCode);
        SalesOrder rejectedOrder = mock(SalesOrder.class);
        when(rejectedOrder.getStatus()).thenReturn(SalesOrderStatus.REJECTED);
        when(salesOrderRepository.findBySoNumber(soNumber))
                .thenReturn(Optional.of(requestedOrder))
                .thenReturn(Optional.of(rejectedOrder));
        SalesOrderLine line = SalesOrderLine.builder().sku(sku).orderedQuantity(2).build();
        when(salesOrderLineRepository.findAllBySoIdOrderByLineNoAsc(1L)).thenReturn(List.of(line));

        InventoryWarehouseClient inventoryClient = mock(InventoryWarehouseClient.class);
        when(inventoryClient.findByCode(branchCode))
                .thenReturn(Optional.of(new WarehouseDetails(branchCode, "BRANCH", true, null)));
        when(inventoryClient.findByCode(warehouseCode))
                .thenReturn(Optional.of(new WarehouseDetails(warehouseCode, "HQ", true, null)));
        when(inventoryClient.getStockAvailability(warehouseCode, List.of(sku)))
                .thenThrow(new StockLookupUnavailableException("Inventory 가용재고 조회에 실패했습니다."));
        ItemLookupClient itemClient = mock(ItemLookupClient.class);
        when(itemClient.lookup(List.of(sku)))
                .thenReturn(new ItemLookupResponse(List.of(new LookupItem(sku, "엔진오일", "EA", 8500, true)),
                        List.of()));
        salesOrderService = new SalesOrderService(salesOrderRepository, salesOrderLineRepository,
                salesDeliveryRepository, Optional.of(inventoryClient), Optional.of(itemClient), transactionManager,
                Optional.empty(), JsonMapper.builder().build(), shipmentDraftProgressRepository);

        assertThrows(SalesOrderStatusConflictException.class,
                () -> salesOrderService.approveSalesOrder(soNumber, new Actor("HQ001", null)));
        verifyNoInteractions(transactionManager);
    }

    @Test
    void rejectsHeadquartersKeywordSearchWhenInventoryIsUnavailable() {
        SalesOrderListRequest request = new SalesOrderListRequest(null, null, null, null);

        assertThrows(SearchUnavailableException.class, () -> salesOrderService.listSalesOrders(
                request, null, null, null, null, "  강남  ", false));
        verifyNoInteractions(salesOrderRepository, transactionManager);
    }

    @Test
    void includesTodayInTheDefaultNinetyDaySummary() {
        ZoneId seoul = ZoneId.of("Asia/Seoul");
        LocalDate beforeQuery = LocalDate.now(seoul);
        SalesOrderSummaryRow row = mock(SalesOrderSummaryRow.class);
        when(salesOrderRepository.findSummary(any(LocalDate.class), any(LocalDate.class), eq("")))
                .thenReturn(row);

        salesOrderService.getSalesOrderSummary();

        ArgumentCaptor<LocalDate> startDate = ArgumentCaptor.forClass(LocalDate.class);
        ArgumentCaptor<LocalDate> endDate = ArgumentCaptor.forClass(LocalDate.class);
        verify(salesOrderRepository).findSummary(startDate.capture(), endDate.capture(), eq(""));
        assertTrue(!endDate.getValue().isBefore(beforeQuery) && !endDate.getValue().isAfter(LocalDate.now(seoul)));
        assertEquals(endDate.getValue().minusDays(89), startDate.getValue());
    }

    @Test
    void usesNinetyInclusiveDatesWhenListStartDateIsOmitted() {
        LocalDate endDate = LocalDate.of(2026, 12, 10);
        TransactionStatus transactionStatus = mock(TransactionStatus.class);
        when(transactionManager.getTransaction(any())).thenReturn(transactionStatus);

        salesOrderService.listSalesOrders(new SalesOrderListRequest(null, null, null, null),
                null, endDate, null, null, null, false);

        verify(salesOrderRepository).countListRows(eq(LocalDate.of(2026, 9, 12)), eq(endDate),
                anyList(), eq(""), eq(true), eq(""), any(String[].class), eq(false), any(LocalDate.class));
    }

    @Test
    void acceptsAnInclusiveListPeriodOf365Days() {
        LocalDate start = LocalDate.of(2026, 1, 1);
        LocalDate end = LocalDate.of(2026, 12, 31);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        salesOrderService.listSalesOrders(new SalesOrderListRequest(null, null, null, null),
                start, end, null, null, null, false);

        verify(salesOrderRepository).countListRows(eq(start), eq(end), anyList(), eq(""), eq(true),
                eq(""), any(String[].class), eq(false), any(LocalDate.class));
    }

    @Test
    void rejectsAnInclusiveListPeriodOf366Days() {
        var request = new SalesOrderListRequest(null, null, null, null);

        InvalidListRequestException error = assertThrows(InvalidListRequestException.class,
                () -> salesOrderService.listSalesOrders(request, LocalDate.of(2026, 1, 1),
                        LocalDate.of(2027, 1, 1), null, null, null, false));

        assertEquals("endDate", error.getField());
        verifyNoInteractions(salesOrderRepository, transactionManager);
    }

    @Test
    void exposesRequesterNameAndRoleOnlyOnTheHeadquartersList() {
        String branchCode = "WH-BR-001";
        LocalDate orderDate = LocalDate.of(2026, 12, 17);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        SalesOrderListRow row = mock(SalesOrderListRow.class);
        when(row.getStatus()).thenReturn("REQUESTED");
        when(row.getRequesterEmployeeNumber()).thenReturn("BR002");
        when(row.getRequesterName()).thenReturn("발주 직원");
        when(row.getRequesterRole()).thenReturn("BRANCH_STAFF");
        when(salesOrderRepository.countListRows(eq(orderDate), eq(orderDate), anyList(), anyString(),
                anyBoolean(), eq(""), any(String[].class), eq(false), any(LocalDate.class))).thenReturn(1L);
        when(salesOrderRepository.findListRows(eq(orderDate), eq(orderDate), anyList(), anyString(), anyBoolean(),
                eq(""), any(String[].class), eq(false), any(LocalDate.class), anyString(), anyString(),
                anyInt(), anyLong())).thenReturn(List.of(row));

        var request = new SalesOrderListRequest(null, null, null, null);
        var headquartersItem = salesOrderService.listSalesOrders(
                request, orderDate, orderDate, null, branchCode, null, false).items().get(0);
        var branchItem = salesOrderService.listBranchSalesOrders(
                request, orderDate, orderDate, null, branchCode, null, false).items().get(0);

        assertEquals("BR002", headquartersItem.requesterEmployeeNumber());
        assertEquals("발주 직원", headquartersItem.requesterName());
        assertEquals("BRANCH_STAFF", headquartersItem.requesterRole());
        assertEquals("BR002", branchItem.requesterEmployeeNumber());
        assertNull(branchItem.requesterName());
        assertNull(branchItem.requesterRole());
    }
}
