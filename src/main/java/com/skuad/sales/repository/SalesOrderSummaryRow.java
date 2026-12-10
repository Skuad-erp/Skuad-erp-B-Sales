package com.skuad.sales.repository;

public interface SalesOrderSummaryRow {

    long getTotalCount();

    long getRequestedCount();

    long getApprovedCount();

    long getShippedCount();

    long getDelayedCount();
}