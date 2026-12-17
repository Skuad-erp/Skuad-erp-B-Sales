package com.skuad.sales.repository;

import java.math.BigDecimal;
import java.time.LocalDate;

public interface SalesOrderListRow {

    String getSoNumber();

    LocalDate getRequestedDate();

    LocalDate getRequestedDeliveryDate();

    long getLineCount();

    Long getTotalQuantity();

    String getTotalQuantityUnit();

    String getStatus();

    String getBranchCode();

    BigDecimal getTotalAmount();

    String getRequesterEmployeeNumber();

    String getRequesterName();

    String getRequesterRole();
}
