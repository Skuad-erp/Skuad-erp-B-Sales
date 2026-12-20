package com.skuad.sales.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "sales_orders")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SalesOrder {

    public static final String SHIPMENT_CHANGE_TYPE = "SO_SHIP";
    public static final String ARRIVAL_CHANGE_TYPE = "SO_ARRIVE";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "so_number", nullable = false, length = 40)
    private String soNumber;

    @Column(name = "from_warehouse_code", nullable = false, length = 32)
    private String fromWarehouseCode;

    @Column(name = "to_warehouse_code", nullable = false, length = 32)
    private String toWarehouseCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private SalesOrderStatus status;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private SalesOrderUrgency urgency;

    @Column(name = "requested_by", nullable = false, length = 32)
    private String requestedBy;

    @Column(name = "requester_name_snapshot", columnDefinition = "text")
    private String requesterNameSnapshot;

    @Column(name = "requester_role_snapshot", length = 32)
    private String requesterRoleSnapshot;

    @Column(name = "requested_at")
    private LocalDateTime requestedAt;

    @Column(name = "requested_date", nullable = false)
    private LocalDate requestedDate;

    @Column(name = "requested_delivery_date")
    private LocalDate requestedDeliveryDate;

    @Column(name = "approved_by", length = 32)
    private String approvedBy;

    @Column(name = "approved_by_name_snapshot", columnDefinition = "text")
    private String approvedByNameSnapshot;

    @Column(name = "approved_at")
    private LocalDateTime approvedAt;

    @Column(name = "approved_date")
    private LocalDate approvedDate;

    @Column(name = "canceled_by", length = 32)
    private String canceledBy;

    @Column(name = "canceled_by_name_snapshot", columnDefinition = "text")
    private String canceledByNameSnapshot;

    @Column(name = "canceled_at")
    private LocalDateTime canceledAt;

    @Column(name = "rejection_reason_code", length = 32)
    private String rejectionReasonCode;

    @Column(name = "rejection_note", length = 500)
    private String rejectionNote;

    @Column(name = "inventory_change_type", length = 20)
    private String inventoryChangeType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "inventory_request", columnDefinition = "jsonb")
    private String inventoryRequest;

    @Column(name = "shipment_retry_unresolved", nullable = false)
    private boolean shipmentRetryUnresolved;

    @Column(name = "shipment_cancellation_pending", nullable = false)
    private boolean shipmentCancellationPending;

    @Column(length = 500)
    private String note;

    @Builder
    public SalesOrder(
            String soNumber, String fromWarehouseCode, String toWarehouseCode, SalesOrderUrgency urgency,
            String requestedBy, String requesterNameSnapshot, String requesterRoleSnapshot,
            LocalDateTime requestedAt, LocalDate requestedDeliveryDate, String note
    ) {
        this.soNumber = soNumber;
        this.fromWarehouseCode = fromWarehouseCode;
        this.toWarehouseCode = toWarehouseCode;
        this.status = SalesOrderStatus.REQUESTED;
        this.urgency = urgency;
        this.requestedBy = requestedBy;
        this.requesterNameSnapshot = requesterNameSnapshot;
        this.requesterRoleSnapshot = requesterRoleSnapshot;
        this.requestedAt = requestedAt;
        this.requestedDate = requestedAt.toLocalDate();
        this.requestedDeliveryDate = requestedDeliveryDate;
        this.note = note;
    }

    public void approve(String approvedBy, String approvedByName, LocalDateTime approvedAt) {
        this.status = SalesOrderStatus.APPROVED;
        this.approvedBy = approvedBy;
        this.approvedByNameSnapshot = approvedByName;
        this.approvedAt = approvedAt;
        this.approvedDate = approvedAt.toLocalDate();
    }

    public void reject(String reasonCode, String memo) {
        this.status = SalesOrderStatus.REJECTED;
        this.rejectionReasonCode = reasonCode;
        this.rejectionNote = memo;
    }

    public void cancel(String canceledBy, String canceledByName, LocalDateTime canceledAt) {
        this.status = SalesOrderStatus.CANCELED;
        this.canceledBy = canceledBy;
        this.canceledByNameSnapshot = canceledByName;
        this.canceledAt = canceledAt;
    }

    public void saveShipmentProgress(String progressJson) {
        this.inventoryChangeType = SHIPMENT_CHANGE_TYPE;
        this.inventoryRequest = progressJson;
    }

    public void saveArrivalProgress(String progressJson) {
        this.inventoryChangeType = ARRIVAL_CHANGE_TYPE;
        this.inventoryRequest = progressJson;
    }

    public void clearStockChangeProgress() {
        this.inventoryChangeType = null;
        this.inventoryRequest = null;
        this.shipmentRetryUnresolved = false;
        this.shipmentCancellationPending = false;
    }

    public void markShipmentRetryUnresolved() {
        this.shipmentRetryUnresolved = true;
    }

    public void markShipmentCancellationPending() {
        this.shipmentCancellationPending = true;
    }

    public void completeShipment() {
        this.status = SalesOrderStatus.SHIPPED;
        clearStockChangeProgress();
    }

    public void completeArrival() {
        this.status = SalesOrderStatus.RECEIVED;
        clearStockChangeProgress();
    }
}
