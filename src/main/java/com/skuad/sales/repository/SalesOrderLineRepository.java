package com.skuad.sales.repository;

import com.skuad.sales.entity.SalesOrderLine;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SalesOrderLineRepository extends JpaRepository<SalesOrderLine, Long> {
    List<SalesOrderLine> findAllBySoIdOrderByLineNoAsc(Long soId);
}
