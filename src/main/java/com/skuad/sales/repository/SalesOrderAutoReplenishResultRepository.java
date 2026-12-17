package com.skuad.sales.repository;

import com.skuad.sales.entity.SalesOrderAutoReplenishResult;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface SalesOrderAutoReplenishResultRepository
        extends Repository<SalesOrderAutoReplenishResult, String> {

    Optional<SalesOrderAutoReplenishResult> findById(String usageNo);

    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO sales_order_auto_replenish_requests (usage_no, request_body, so_number, created)
            VALUES (:usageNo, CAST(:requestBody AS jsonb), :soNumber, :created)
            ON CONFLICT (usage_no) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("usageNo") String usageNo,
            @Param("requestBody") String requestBody,
            @Param("soNumber") String soNumber,
            @Param("created") boolean created
    );
}
