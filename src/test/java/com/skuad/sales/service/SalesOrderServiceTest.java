package com.skuad.sales.service;

import com.skuad.sales.client.inventory.InventoryWarehouseClient.SearchUnavailableException;
import com.skuad.sales.dto.SalesOrderListRequest;
import com.skuad.sales.exception.SalesOrderNotFoundException;
import com.skuad.sales.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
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

    @BeforeEach
    void setUp() {
        salesOrderService = new SalesOrderService(salesOrderRepository, salesOrderLineRepository,
                salesDeliveryRepository, Optional.empty(), Optional.empty(), transactionManager);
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

    @Test
    void rejectsHeadquartersKeywordSearchWhenInventoryIsUnavailable() {
        SalesOrderListRequest request = new SalesOrderListRequest(null, null, null, null);

        assertThrows(SearchUnavailableException.class, () -> salesOrderService.listSalesOrders(
                request, null, null, null, null, "  강남  "));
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
                null, endDate, null, null, null);

        verify(salesOrderRepository).countListRows(eq(LocalDate.of(2026, 9, 12)), eq(endDate),
                anyList(), eq(""), eq(true), eq(""), any(String[].class));
    }
}
