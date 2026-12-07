package com.skuad.sales.repository;

import com.skuad.sales.entity.SalesOrder;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface SalesOrderRepository extends JpaRepository<SalesOrder, Long> {

    Optional<SalesOrder> findBySoNumber(String soNumber);

    Optional<SalesOrder> findBySoNumberAndToWarehouseCode(String soNumber, String toWarehouseCode);
}