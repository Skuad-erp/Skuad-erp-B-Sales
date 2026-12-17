package com.skuad.sales.exception;

import com.skuad.sales.client.inventory.InventoryStockChangeClient.StockChangeRejectedException;
import com.skuad.sales.client.inventory.InventoryStockChangeClient.StockChangeUnavailableException;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.StockLookupUnavailableException;
import com.skuad.sales.client.inventory.InventoryWarehouseClient.WarehouseLookupUnavailableException;
import com.skuad.sales.client.item.ItemLookupClient.ItemLookupUnavailableException;
import com.skuad.sales.dto.ApiResponse;
import com.skuad.sales.service.SalesOrderAutoReplenishService.AutoReplenishBusinessException;
import com.skuad.sales.service.SalesOrderAutoReplenishService.AutoReplenishKeyMismatchException;
import com.skuad.sales.service.SalesOrderService;
import com.skuad.sales.service.SalesOrderService.ApprovalPrerequisiteException;
import com.skuad.sales.service.SalesOrderService.InvalidArrivalRequestException;
import com.skuad.sales.service.SalesOrderService.InvalidCreateRequestException;
import com.skuad.sales.service.SalesOrderService.InvalidShipmentRequestException;
import com.skuad.sales.service.SalesOrderService.RejectionMemoRequiredException;
import com.skuad.sales.service.SalesOrderService.SalesOrderStatusConflictException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestControllerAdvice
@Profile("postgres")
@Slf4j
public class ApiExceptionHandler {

    @ExceptionHandler(InvalidCreateRequestException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidCreateRequest(InvalidCreateRequestException exception) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.failure(
                        "VALIDATION_ERROR",
                        "요청 값이 올바르지 않습니다.",
                        Map.of(exception.getField(), exception.getMessage())
                ));
    }

    @ExceptionHandler(AutoReplenishBusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleAutoReplenishBusiness(
            AutoReplenishBusinessException exception
    ) {
        String code = exception.getCode();
        HttpStatus status = switch (code) {
            case "ITEM_NOT_FOUND", "WAREHOUSE_NOT_FOUND" -> HttpStatus.NOT_FOUND;
            default -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status)
                .body(ApiResponse.failure(code, exception.getMessage(), null));
    }

    @ExceptionHandler(AutoReplenishKeyMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleAutoReplenishKeyMismatch(
            AutoReplenishKeyMismatchException exception
    ) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT)
                .body(ApiResponse.failure(
                        "SO_AUTO_REPLENISH_KEY_MISMATCH",
                        exception.getMessage(),
                        Map.of("usageNo", exception.getUsageNo(), "soNumber", exception.getSoNumber())
                ));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleBodyValidation(MethodArgumentNotValidException exception) {
        Map<String, String> details = new LinkedHashMap<>();

        for (FieldError error : exception.getBindingResult().getFieldErrors()) {
            String message = error.isBindingFailure()
                    ? "입력값의 형식이 올바르지 않습니다."
                    : error.getDefaultMessage();
            details.putIfAbsent(error.getField(), message);
        }

        return ApiResponse.failure("VALIDATION_ERROR", "요청 값이 올바르지 않습니다.", details);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleInvalidBodyFormat() {
        return ApiResponse.failure("REQUEST_INVALID_FORMAT", "요청 형식이 올바르지 않습니다.", null);
    }

    @ExceptionHandler(InvalidShipmentRequestException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidShipmentRequest(InvalidShipmentRequestException exception) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.failure("VALIDATION_ERROR", "요청 값이 올바르지 않습니다.",
                        Map.of("shippedDate", exception.getMessage())));
    }

    @ExceptionHandler(InvalidArrivalRequestException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidArrivalRequest(InvalidArrivalRequestException exception) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.failure("VALIDATION_ERROR", "요청 값이 올바르지 않습니다.",
                        Map.of(exception.getField(), exception.getMessage())));
    }

    @ExceptionHandler(ItemLookupUnavailableException.class)
    public ResponseEntity<ApiResponse<Void>> handleItemLookupUnavailable() {
        return dependencyUnavailable("item", "부품 정보를 확인할 수 없습니다.");
    }

    @ExceptionHandler(WarehouseLookupUnavailableException.class)
    public ResponseEntity<ApiResponse<Void>> handleWarehouseLookupUnavailable() {
        return dependencyUnavailable("inventory", "창고 정보를 확인할 수 없습니다.");
    }

    @ExceptionHandler(StockLookupUnavailableException.class)
    public ResponseEntity<ApiResponse<Void>> handleStockLookupUnavailable() {
        return dependencyUnavailable("inventory", "가용재고를 확인할 수 없습니다.");
    }

    @ExceptionHandler(StockChangeRejectedException.class)
    public ResponseEntity<ApiResponse<Void>> handleStockChangeRejected(StockChangeRejectedException exception) {
        ApiResponse.ErrorBody error = exception.getError();
        int status = exception.getHttpStatus();
        String code = error.code();

        if (status == 409 && "STOCK_INSUFFICIENT".equals(code)) {
            String message = error.message() == null || error.message().isBlank()
                    ? "가용재고가 부족한 품목이 있습니다."
                    : error.message();
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.failure(code, message, Map.of("items", shipmentShortages(error.details()))));
        }

        boolean businessRejection = switch (status) {
            case 400 -> "WAREHOUSE_INACTIVE".equals(code) || "WAREHOUSE_TYPE_MISMATCH".equals(code)
                    || "VALIDATION_ERROR".equals(code);
            case 404 -> "WAREHOUSE_NOT_FOUND".equals(code) || "ITEM_NOT_FOUND".equals(code);
            case 422 -> "STOCK_CHANGE_KEY_MISMATCH".equals(code);
            default -> false;
        };
        if (businessRejection) {
            return ResponseEntity.status(status).body(ApiResponse.failure(code, error.message(), error.details()));
        }

        return handleStockChangeUnavailable();
    }

    @ExceptionHandler(StockChangeUnavailableException.class)
    public ResponseEntity<ApiResponse<Void>> handleStockChangeUnavailable() {
        return dependencyUnavailable("inventory", "재고 반영 결과를 확인할 수 없습니다.");
    }

    private static List<Map<String, Object>> shipmentShortages(Object details) {
        if (!(details instanceof Map<?, ?> fields) || !(fields.get("lines") instanceof List<?> lines)) {
            return List.of();
        }

        List<Map<String, Object>> items = new ArrayList<>();
        for (Object entry : lines) {
            if (entry instanceof Map<?, ?> line
                    && line.get("sku") instanceof String sku && !sku.isBlank()
                    && line.get("requestedQuantity") instanceof Integer requestedQuantity
                    && line.get("currentQuantity") instanceof Integer currentQuantity
                    && currentQuantity >= 0 && requestedQuantity > currentQuantity) {
                items.add(Map.of("sku", sku, "requestedQuantity", requestedQuantity,
                        "availableQuantity", currentQuantity));
            }
        }
        return items;
    }

    @ExceptionHandler(SalesOrderService.ApprovalStockInsufficientException.class)
    public ResponseEntity<ApiResponse<Void>> handleApprovalStockInsufficient(
            SalesOrderService.ApprovalStockInsufficientException
                    exception
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiResponse.failure("STOCK_INSUFFICIENT",
                exception.getMessage(),
                Map.of("items",
                        exception.getItems())));
    }

    @ExceptionHandler(SalesOrderService.ApprovalWarehouseInactiveException.class)
    public ResponseEntity<ApiResponse<Void>>
    handleApprovalWarehouseInactiveException (SalesOrderService.ApprovalWarehouseInactiveException exception)
    {
        return ResponseEntity.badRequest().body(ApiResponse.failure("WAREHOUSE_INACTIVE",
                exception.getMessage(),null));
    }

    @ExceptionHandler(SalesOrderStatusConflictException.class)
    public ResponseEntity<ApiResponse<Void>> handleSalesOrderStatusConflict(
            SalesOrderStatusConflictException exception
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResponse.failure("SO_STATUS_CONFLICT", exception.getMessage(), null));
    }

    @ExceptionHandler(RejectionMemoRequiredException.class)
    public ResponseEntity<ApiResponse<Void>> handleRejectionMemoRequired(
            RejectionMemoRequiredException exception
    ) {
        return ResponseEntity.badRequest()
                .body(ApiResponse.failure(
                        "VALIDATION_ERROR",
                        "요청 값이 올바르지 않습니다.",
                        Map.of("memo", exception.getMessage())));
    }

    @ExceptionHandler(ApprovalPrerequisiteException.class)
    public ResponseEntity<ApiResponse<Void>> handleApprovalPrerequisite(
            ApprovalPrerequisiteException exception
    ) {
        String code = exception.getCode();
        HttpStatus status = switch (code) {
            case "WAREHOUSE_NOT_FOUND", "ITEM_NOT_FOUND" -> HttpStatus.NOT_FOUND;
            default -> HttpStatus.BAD_REQUEST;
        };

        return ResponseEntity.status(status)
                .body(ApiResponse.failure(code, exception.getMessage(), null));
    }

    private ResponseEntity<ApiResponse<Void>> dependencyUnavailable(String service, String message) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponse.failure("SO_DEPENDENCY_UNAVAILABLE", message, Map.of("service", service)));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ApiResponse<Void>> handleDatabaseFailure(DataAccessException exception) {
        log.error("판매 서비스 데이터베이스 작업에 실패했습니다. 예외 유형={}", exception.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.failure("INTERNAL_SERVER_ERROR", "요청을 처리하지 못했습니다.", null));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotAllowed(
            HttpRequestMethodNotSupportedException exception
    ) {
        return ResponseEntity.status(exception.getStatusCode())
                .headers(exception.getHeaders())
                .body(ApiResponse.failure(
                        "REQUEST_METHOD_NOT_ALLOWED",
                        "지원하지 않는 요청 메서드입니다.",
                        null
                ));
    }
}
