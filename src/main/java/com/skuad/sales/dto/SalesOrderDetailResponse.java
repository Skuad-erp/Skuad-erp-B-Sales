package com.skuad.sales.dto;

import com.skuad.sales.entity.SalesOrderStatus;
import com.skuad.sales.entity.SalesOrderUrgency;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record SalesOrderDetailResponse(
        String soNumber,
        String fromWarehouseCode,
        String toWarehouseCode,
        SalesOrderStatus status,
        SalesOrderUrgency urgency,
        String requestedBy,
        String requesterName,
        LocalDate requestedDate,
        LocalDateTime requestedAt,
        LocalDate requestedDeliveryDate,
        String note,
        String approvedBy,
        String approvedByName,
        LocalDate approvedDate,
        LocalDateTime approvedAt,
        String rejectionReasonCode,
        String rejectionNote,
        String canceledBy,
        String canceledByName,
        LocalDateTime canceledAt,
        String shippedBy,
        String shippedByName,
        LocalDate shippedDate,
        LocalDateTime shippedAt,
        String receivedBy,
        String receivedByName,
        LocalDate receivedDate,
        LocalDateTime receivedAt,
        String arrivalDifferenceReasonCode,
        String arrivalDifferenceNote,
        BigDecimal totalAmount,
        List<SalesOrderLineResponse> lines
) {
}
