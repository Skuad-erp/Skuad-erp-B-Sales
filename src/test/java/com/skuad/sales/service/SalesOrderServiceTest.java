package com.skuad.sales.service;

import com.skuad.sales.client.inventory.InventoryWarehouseClient.SearchUnavailableException;
import com.skuad.sales.dto.SalesOrderListRequest;
import com.skuad.sales.exception.SalesOrderNotFoundException;
import com.skuad.sales.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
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
                salesDeliveryRepository, Optional.empty(), transactionManager);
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
}
