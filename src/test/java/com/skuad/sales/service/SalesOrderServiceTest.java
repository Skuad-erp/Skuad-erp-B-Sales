package com.skuad.sales.service;

import com.skuad.sales.exception.SalesOrderNotFoundException;
import com.skuad.sales.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SalesOrderServiceTest {

    @Mock
    private SalesOrderRepository salesOrderRepository;

    @Mock
    private SalesOrderLineRepository salesOrderLineRepository;

    @Mock
    private SalesDeliveryRepository salesDeliveryRepository;

    @InjectMocks
    private SalesOrderService salesOrderService;

    @Test
    void rejectsOrderFromAnotherBranch() {
        String soNumber = "SO-2026-0001";
        String branchCode = "WH-BR-004";
        when(salesOrderRepository.findBySoNumberAndToWarehouseCode(soNumber, branchCode))
                .thenReturn(Optional.empty());

        assertThrows(SalesOrderNotFoundException.class,
                () -> salesOrderService.getBranchSalesOrder(soNumber, branchCode));
    }
}
