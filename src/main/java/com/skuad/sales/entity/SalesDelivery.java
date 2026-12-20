package com.skuad.sales.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "sales_deliveries")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SalesDelivery {

    @Id
    @Column(name = "so_id", nullable = false)
    private Long soId;

    @Column(name = "shipped_by", length = 32)
    private String shippedBy;

    @Column(name = "shipped_by_name_snapshot", columnDefinition = "text")
    private String shippedByNameSnapshot;

    @Column(name = "shipped_at")
    private LocalDateTime shippedAt;

    @Column(name = "shipped_date")
    private LocalDate shippedDate;

    @Column(name = "received_by", length = 32)
    private String receivedBy;

    @Column(name = "received_by_name_snapshot", columnDefinition = "text")
    private String receivedByNameSnapshot;

    @Column(name = "received_at")
    private LocalDateTime receivedAt;

    @Column(name = "received_date")
    private LocalDate receivedDate;

    @Column(name = "arrival_difference_reason_code", length = 32)
    private String arrivalDifferenceReasonCode;

    @Column(name = "arrival_difference_note", length = 500)
    private String arrivalDifferenceNote;

    public SalesDelivery(Long soId) {
        this.soId = soId;
    }

    public void recordShipment(
            String shippedBy,
            String shippedByName,
            LocalDate shippedDate,
            LocalDateTime shippedAt
    ) {
        this.shippedBy = shippedBy;
        this.shippedByNameSnapshot = shippedByName;
        this.shippedDate = shippedDate;
        this.shippedAt = shippedAt;
    }

    public void recordArrival(
            String receivedBy, String receivedByName, LocalDate receivedDate, LocalDateTime receivedAt,
            String reasonCode, String note
    ) {
        this.receivedBy = receivedBy;
        this.receivedByNameSnapshot = receivedByName;
        this.receivedDate = receivedDate;
        this.receivedAt = receivedAt;
        this.arrivalDifferenceReasonCode = reasonCode;
        this.arrivalDifferenceNote = note;
    }
}
