package com.skuad.sales.controller;

import com.skuad.sales.dto.*;
import com.skuad.sales.exception.SalesOrderNotFoundException;
import com.skuad.sales.service.SalesOrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.Set;

@RestController
@Profile("postgres")
@RequestMapping("/api/sales-orders")
@RequiredArgsConstructor
public class SalesOrderController {

    private static final Set<String> HQ_ROLES = Set.of("ADMIN", "HQ_MANAGER", "HQ_STAFF");
    private static final Set<String> BRANCH_ROLES = Set.of("BRANCH_MANAGER", "BRANCH_STAFF");

    private final SalesOrderService salesOrderService;

    @GetMapping("/{soNumber}")
    public ApiResponse<SalesOrderDetailResponse> getSalesOrder(
            @PathVariable("soNumber") String soNumber,
            @AuthenticationPrincipal Jwt user
    ) {
        if (user == null) {
            throw new AuthenticationCredentialsNotFoundException("유효한 로그인 토큰이 필요합니다.");
        }

        String role = user.getClaimAsString("role");
        String tenancyType = user.getClaimAsString("tenancy_type");
        String tenancyCode = user.getClaimAsString("tenancy_code");

        if (!"ACTIVE".equals(user.getClaimAsString("status")) || role == null) {
            throw new AccessDeniedException("이 기능을 사용할 권한이 없습니다.");
        }

        if (HQ_ROLES.contains(role) && "HQ".equals(tenancyType) && "HQ".equals(tenancyCode)) {
            return ApiResponse.success(salesOrderService.getSalesOrder(soNumber));
        }

        if (BRANCH_ROLES.contains(role) && "BRANCH".equals(tenancyType)
                && tenancyCode != null && tenancyCode.startsWith("WH-BR-")) {
            return ApiResponse.success(salesOrderService.getBranchSalesOrder(soNumber, tenancyCode));
        }

        throw new AccessDeniedException("이 기능을 사용할 권한이 없습니다.");
    }

    @ExceptionHandler(SalesOrderNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ApiResponse<Void> handleOrderNotFound(SalesOrderNotFoundException exception) {
        return ApiResponse.failure("SO_NOT_FOUND", exception.getMessage(), null);
    }
}