package com.skuad.sales.service;

import com.skuad.sales.dto.*;
import com.skuad.sales.entity.*;
import com.skuad.sales.exception.SalesOrderNotFoundException;
import com.skuad.sales.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Service
@Profile("postgres")
@RequiredArgsConstructor
public class SalesOrderService {

    private final SalesOrderRepository salesOrderRepository;
    private final SalesOrderLineRepository salesOrderLineRepository;
    private final SalesDeliveryRepository salesDeliveryRepository;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesOrderDetailResponse getSalesOrder(String soNumber) {
        SalesOrder order = salesOrderRepository.findBySoNumber(soNumber)
                .orElseThrow(SalesOrderNotFoundException::new);
        return toDetailResponse(order);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SalesOrderDetailResponse getBranchSalesOrder(String soNumber, String branchWarehouseCode) {
        SalesOrder order = salesOrderRepository.findBySoNumberAndToWarehouseCode(soNumber, branchWarehouseCode)
                .orElseThrow(SalesOrderNotFoundException::new);
        return toDetailResponse(order);
    }

    private SalesOrderDetailResponse toDetailResponse(SalesOrder order) {
        List<SalesOrderLine> orderLines = salesOrderLineRepository.findAllBySoIdOrderByLineNoAsc(order.getId());
        Optional<SalesDelivery> delivery = salesDeliveryRepository.findById(order.getId());
        boolean arrivalConfirmed = order.getStatus() == SalesOrderStatus.RECEIVED;

        List<SalesOrderLineResponse> lines = new ArrayList<>();
        BigDecimal totalAmount = BigDecimal.ZERO;

        for (SalesOrderLine line : orderLines) {
            int orderedQuantity = line.getOrderedQuantity();
            BigDecimal unitPrice = line.getUnitPriceSnapshot();
            BigDecimal lineAmount = unitPrice.multiply(BigDecimal.valueOf(orderedQuantity));
            Integer receivedQuantity = arrivalConfirmed ? line.getReceivedQuantity() : null;
            Integer differenceQuantity = receivedQuantity == null ? null : orderedQuantity - receivedQuantity;

            lines.add(new SalesOrderLineResponse(
                    line.getLineNo(),
                    line.getSku(),
                    line.getNameSnapshot(),
                    line.getUnitSnapshot(),
                    unitPrice,
                    orderedQuantity,
                    receivedQuantity,
                    differenceQuantity,
                    null, // Inventory 연동 전에는 가용재고 미조회
                    lineAmount
            ));
            totalAmount = totalAmount.add(lineAmount);
        }

        return new SalesOrderDetailResponse(
                order.getSoNumber(),
                order.getFromWarehouseCode(),
                order.getToWarehouseCode(),
                order.getStatus(),
                order.getUrgency(),
                order.getRequestedBy(),
                order.getRequestedDate(),
                order.getRequestedAt(),
                order.getRequestedDeliveryDate(),
                order.getNote(),
                order.getApprovedBy(),
                order.getApprovedDate(),
                order.getApprovedAt(),
                order.getRejectionReasonCode(),
                order.getRejectionNote(),
                order.getCanceledBy(),
                order.getCanceledAt(),
                delivery.map(SalesDelivery::getShippedBy).orElse(null),
                delivery.map(SalesDelivery::getShippedDate).orElse(null),
                delivery.map(SalesDelivery::getShippedAt).orElse(null),
                delivery.map(SalesDelivery::getReceivedBy).orElse(null),
                delivery.map(SalesDelivery::getReceivedDate).orElse(null),
                delivery.map(SalesDelivery::getReceivedAt).orElse(null),
                delivery.map(SalesDelivery::getArrivalDifferenceReasonCode).orElse(null),
                delivery.map(SalesDelivery::getArrivalDifferenceNote).orElse(null),
                totalAmount,
                lines
        );
    }
}