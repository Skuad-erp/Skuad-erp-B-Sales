package com.skuad.sales.controller;

import com.skuad.sales.client.inventory.InventoryStockChangeRequest.Actor;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.SearchUnavailableException;
import com.skuad.sales.dto.*;
import com.skuad.sales.entity.SalesOrderStatus;
import com.skuad.sales.exception.SalesOrderNotFoundException;
import com.skuad.sales.service.SalesOrderService;
import com.skuad.sales.service.SalesOrderService.InvalidListRequestException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@RestController
@Profile("postgres")
@RequestMapping("/api/sales-orders")
@RequiredArgsConstructor
public class SalesOrderController {

    private static final Set<String> HQ_ROLES = Set.of("ADMIN", "HQ_MANAGER", "HQ_STAFF");
    private static final Set<String> BRANCH_ROLES = Set.of("BRANCH_MANAGER", "BRANCH_STAFF");
    private static final int MAX_EMPLOYEE_NUMBER_LENGTH = 32;

    private final SalesOrderService salesOrderService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<SalesOrderCreateResponse> submitSalesOrder(
            @Valid @RequestBody SalesOrderCreateRequest request,
            @AuthenticationPrincipal Jwt user
    ) {
        String branchWarehouseCode = resolveBranchWarehouseCode(user);
        if (branchWarehouseCode == null) {
            throw new AccessDeniedException("지점 역할만 발주를 제출할 수 있습니다.");
        }

        return ApiResponse.success(
                salesOrderService.submitSalesOrder(request, user.getSubject(), branchWarehouseCode));
    }

    @PostMapping("/{soNumber}/approve")
    public ApiResponse<SalesOrderApprovalResponse> approveSalesOrder(
            @PathVariable("soNumber") String soNumber,
            @AuthenticationPrincipal Jwt user
    ) {
        SalesOrderStatus status = salesOrderService.approveSalesOrder(soNumber, user.getSubject());
        return ApiResponse.success(new SalesOrderApprovalResponse(soNumber, status));
    }

    @PostMapping("/{soNumber}/ship")
    public ApiResponse<SalesOrderShipResponse> shipSalesOrder(
            @PathVariable("soNumber") String soNumber,
            @Valid @RequestBody SalesOrderShipRequest request,
            @AuthenticationPrincipal Jwt user
    ) {
        String employeeNumber = user == null ? null : user.getSubject();
        if (employeeNumber == null || employeeNumber.isBlank()
                || employeeNumber.length() > MAX_EMPLOYEE_NUMBER_LENGTH) {
            throw new InvalidBearerTokenException("출고 담당자의 사번이 올바르지 않습니다.");
        }

        Actor actor = new Actor(employeeNumber, user.getClaimAsString("name"));
        SalesOrderStatus status = salesOrderService.shipSalesOrder(soNumber, request, actor);
        return ApiResponse.success(new SalesOrderShipResponse(soNumber, status));
    }

    @PostMapping("/{soNumber}/arrive")
    public ApiResponse<SalesOrderArrivalResponse> arriveSalesOrder(
            @PathVariable("soNumber") String soNumber,
            @Valid @RequestBody SalesOrderArrivalRequest request,
            @AuthenticationPrincipal Jwt user
    ) {
        String branchWarehouseCode = resolveBranchWarehouseCode(user);
        if (branchWarehouseCode == null) {
            throw new AccessDeniedException("지점 역할만 도착을 확인할 수 있습니다.");
        }

        String employeeNumber = user.getSubject();
        if (employeeNumber == null || employeeNumber.isBlank()
                || employeeNumber.length() > MAX_EMPLOYEE_NUMBER_LENGTH) {
            throw new InvalidBearerTokenException("도착 확인자의 사번이 올바르지 않습니다.");
        }

        Actor actor = new Actor(employeeNumber, user.getClaimAsString("name"));
        SalesOrderStatus status = salesOrderService.arriveSalesOrder(soNumber, branchWarehouseCode, request, actor);
        return ApiResponse.success(new SalesOrderArrivalResponse(soNumber, status));
    }

    @GetMapping
    public ApiResponse<PageResponse<SalesOrderListItemResponse>> listSalesOrders(
            @Valid @ModelAttribute SalesOrderListRequest request,
            @RequestParam(name = "startDate", required = false)
            @DateTimeFormat(pattern = "uuuu-MM-dd") LocalDate startDate,
            @RequestParam(name = "endDate", required = false)
            @DateTimeFormat(pattern = "uuuu-MM-dd") LocalDate endDate,
            @RequestParam(name = "statuses", required = false) List<SalesOrderStatus> statuses,
            @RequestParam(name = "warehouseCode", required = false) String warehouseCode,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "delayed", defaultValue = "false") boolean delayed,
            @AuthenticationPrincipal Jwt user
    ) {
        String branchWarehouseCode = resolveBranchWarehouseCode(user);

        if (statuses != null && statuses.stream().anyMatch(Objects::isNull)) {
            throw new InvalidListRequestException("statuses", "발주 상태를 올바르게 입력해 주세요.");
        }

        if (branchWarehouseCode == null) {
            return ApiResponse.success(salesOrderService.listSalesOrders(
                    request, startDate, endDate, statuses, warehouseCode, keyword, delayed));
        }

        return ApiResponse.success(salesOrderService.listBranchSalesOrders(
                request, startDate, endDate, statuses, branchWarehouseCode, keyword, delayed));
    }

    @GetMapping("/summary")
    public ApiResponse<SalesOrderSummaryResponse> getSalesOrderSummary(
            @AuthenticationPrincipal Jwt user
    ) {
        String branchWarehouseCode = resolveBranchWarehouseCode(user);

        if (branchWarehouseCode == null) {
            return ApiResponse.success(salesOrderService.getSalesOrderSummary());
        }

        return ApiResponse.success(
                salesOrderService.getBranchSalesOrderSummary(branchWarehouseCode));
    }

    @GetMapping("/{soNumber}")
    public ApiResponse<SalesOrderDetailResponse> getSalesOrder(
            @PathVariable("soNumber") String soNumber,
            @AuthenticationPrincipal Jwt user
    ) {
        String branchWarehouseCode = resolveBranchWarehouseCode(user);

        if (branchWarehouseCode == null) {
            return ApiResponse.success(salesOrderService.getSalesOrder(soNumber));
        }

        return ApiResponse.success(salesOrderService.getBranchSalesOrder(soNumber, branchWarehouseCode));
    }

    private String resolveBranchWarehouseCode(Jwt user) {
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
            return null;
        }

        if (BRANCH_ROLES.contains(role) && "BRANCH".equals(tenancyType)
                && tenancyCode != null && tenancyCode.startsWith("WH-BR-")) {
            return tenancyCode;
        }

        throw new AccessDeniedException("이 기능을 사용할 권한이 없습니다.");
    }

    @ExceptionHandler(SearchUnavailableException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public ApiResponse<Void> handleWarehouseSearchUnavailable() {
        return ApiResponse.failure("SO_DEPENDENCY_UNAVAILABLE",
                "지점명 검색을 일시적으로 사용할 수 없습니다.", Map.of("service", "inventory"));
    }

    @ExceptionHandler(SalesOrderNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ApiResponse<Void> handleOrderNotFound(SalesOrderNotFoundException exception) {
        return ApiResponse.failure("SO_NOT_FOUND", exception.getMessage(), null);
    }

    @ExceptionHandler(InvalidListRequestException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleInvalidListRequest(InvalidListRequestException exception) {
        return validationFailure(Map.of(exception.getField(), exception.getMessage()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleQueryFormat(MethodArgumentTypeMismatchException exception) {
        return validationFailure(Map.of(exception.getName(), "입력값의 형식이 올바르지 않습니다."));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleValidation(MethodArgumentNotValidException exception) {
        Map<String, String> details = new LinkedHashMap<>();

        for (FieldError error : exception.getBindingResult().getFieldErrors()) {
            String message = error.isBindingFailure()
                    ? "입력값의 형식이 올바르지 않습니다."
                    : error.getDefaultMessage();
            details.putIfAbsent(error.getField(), message);
        }

        return validationFailure(details);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleInvalidRequestFormat() {
        return ApiResponse.failure("REQUEST_INVALID_FORMAT", "요청 형식이 올바르지 않습니다.", null);
    }

    private static ApiResponse<Void> validationFailure(Map<String, String> details) {
        return ApiResponse.failure("VALIDATION_ERROR", "요청 값이 올바르지 않습니다.", details);
    }

    @PostMapping("/{soNumber}/reject")
    public ApiResponse<SalesOrderRejectResponse> rejectSalesOrder(
            @PathVariable("soNumber") String soNumber,
            @Valid @RequestBody SalesOrderRejectRequest request
    ) {
        SalesOrderStatus status = salesOrderService.rejectSalesOrder(soNumber, request);
        return ApiResponse.success(new SalesOrderRejectResponse(soNumber, status));
    }

    @PostMapping("/{soNumber}/cancel")
    public ApiResponse<SalesOrderCancelResponse> cancelSalesOrder(
            @PathVariable("soNumber") String soNumber,
            @AuthenticationPrincipal Jwt user
    ) {
        String branchWarehouseCode = resolveBranchWarehouseCode(user);
        if (branchWarehouseCode == null) {
            throw new AccessDeniedException("지점 역할만 발주를 취소할 수 있습니다.");
        }

        SalesOrderStatus status = salesOrderService.cancelSalesOrder(
                soNumber, user.getSubject(), branchWarehouseCode, user.getClaimAsString("role"));
        return ApiResponse.success(new SalesOrderCancelResponse(soNumber, status));
    }
}
