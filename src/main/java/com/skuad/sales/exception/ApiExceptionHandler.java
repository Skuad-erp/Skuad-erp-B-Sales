package com.skuad.sales.exception;

import com.skuad.sales.client.inventory.InventoryWarehouseClient.WarehouseLookupUnavailableException;
import com.skuad.sales.client.item.ItemLookupClient.ItemLookupUnavailableException;
import com.skuad.sales.dto.ApiResponse;
import com.skuad.sales.service.SalesOrderService.InvalidCreateRequestException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.*;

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

    @ExceptionHandler(ItemLookupUnavailableException.class)
    public ResponseEntity<ApiResponse<Void>> handleItemLookupUnavailable() {
        return dependencyUnavailable("item", "부품 정보를 확인할 수 없습니다.");
    }

    @ExceptionHandler(WarehouseLookupUnavailableException.class)
    public ResponseEntity<ApiResponse<Void>> handleWarehouseLookupUnavailable() {
        return dependencyUnavailable("inventory", "창고 정보를 확인할 수 없습니다.");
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
