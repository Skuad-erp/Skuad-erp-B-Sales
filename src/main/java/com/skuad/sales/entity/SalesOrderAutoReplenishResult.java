package com.skuad.sales.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "sales_order_auto_replenish_requests")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SalesOrderAutoReplenishResult {

    @Id
    @Column(name = "usage_no", nullable = false, length = 13)
    private String usageNo;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "request_body", nullable = false, columnDefinition = "jsonb")
    private String requestBody;

    @Column(name = "so_number", nullable = false, length = 40)
    private String soNumber;

    @Column(nullable = false)
    private boolean created;
}
