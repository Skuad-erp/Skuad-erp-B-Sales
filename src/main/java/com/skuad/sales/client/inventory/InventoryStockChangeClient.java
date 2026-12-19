package com.skuad.sales.client.inventory;

import com.skuad.sales.client.ServiceAuthenticatedClient;
import com.skuad.sales.client.inventory.InventoryStockChangeResultResponse.Status;
import com.skuad.sales.dto.ApiResponse;
import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.function.Supplier;

@Component
@Profile("service-auth")
public class InventoryStockChangeClient {

    private static final String STOCK_CHANGES = "/internal/inventory/stock-changes";
    private static final Set<Integer> REJECTION_STATUSES = Set.of(400, 403, 404, 409, 422);

    private static final ParameterizedTypeReference<ApiResponse<InventoryStockChangeResponse>>
            CHANGE_RESPONSE = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<ApiResponse<InventoryStockChangeResultResponse>>
            RESULT_RESPONSE = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<ApiResponse<Void>>
            ERROR_RESPONSE = new ParameterizedTypeReference<>() {};

    private final ServiceAuthenticatedClient serviceClient;

    public InventoryStockChangeClient(
            ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientService authorizedClients,
            @Value("${INVENTORY_BASE_URL}") String inventoryBaseUrl
    ) {
        this.serviceClient = new ServiceAuthenticatedClient(
                registrations, authorizedClients, "inventory", inventoryBaseUrl);
    }

    public Supplier<InventoryStockChangeResponse> prepareChange(String requestJson) {
        try {
            Supplier<InventoryStockChangeResponse> exchange = serviceClient.prepareExchange(
                    client -> client.post()
                            .uri(STOCK_CHANGES)
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(requestJson.getBytes(StandardCharsets.UTF_8)),
                    (request, response) -> readChangeResponse(response));
            return () -> sendChange(exchange);
        } catch (OAuth2AuthorizationException | RestClientException | IllegalArgumentException e) {
            throw new StockChangeUnavailableException("Inventory 서비스 토큰을 발급받을 수 없습니다.", e);
        }
    }

    private InventoryStockChangeResponse sendChange(Supplier<InventoryStockChangeResponse> exchange) {
        try {
            return exchange.get();
        } catch (OAuth2AuthorizationException | RestClientException | IllegalArgumentException e) {
            throw new StockChangeUnavailableException("Inventory 재고 변경 결과를 확인할 수 없습니다.", e);
        }
    }

    public InventoryStockChangeResultResponse findResult(String orderNo, String changeType) {
        try {
            return serviceClient.exchange(
                    client -> client.get()
                            .uri(STOCK_CHANGES + "/{orderNo}/{changeType}", orderNo, changeType),
                    (request, response) -> readResultResponse(response));
        } catch (OAuth2AuthorizationException | RestClientException | IllegalArgumentException e) {
            throw new StockChangeUnavailableException("Inventory 재고 변경 결과 조회에 실패했습니다.", e);
        }
    }

    public InventoryStockChangeResultResponse voidChange(String orderNo, String changeType) {
        try {
            return serviceClient.exchange(
                    client -> client.post().uri(STOCK_CHANGES + "/{orderNo}/{changeType}/void", orderNo, changeType),
                    (request, response) -> {
                        InventoryStockChangeResultResponse result = readResultResponse(response);
                        if (result.status() == Status.NOT_APPLIED) {
                            throw new StockChangeUnavailableException("Inventory 재고 변경 차단 결과가 확정되지 않았습니다.");
                        }
                        return result;
                    });
        } catch (OAuth2AuthorizationException | RestClientException | IllegalArgumentException e) {
            throw new StockChangeUnavailableException("Inventory 재고 변경 차단 결과를 확인할 수 없습니다.", e);
        }
    }

    private InventoryStockChangeResponse readChangeResponse(
            ConvertibleClientHttpResponse response
    ) throws IOException {
        int status = response.getStatusCode().value();
        if (REJECTION_STATUSES.contains(status)) {
            ApiResponse<Void> errorResponse = response.bodyTo(ERROR_RESPONSE);
            if (errorResponse != null && !errorResponse.success() && errorResponse.error() != null
                    && errorResponse.error().code() != null && !errorResponse.error().code().isBlank()) {
                throw new StockChangeRejectedException(status, errorResponse.error());
            }

            throw new StockChangeUnavailableException("Inventory 재고 변경 오류 응답이 올바르지 않습니다.");
        }

        return readData(response, CHANGE_RESPONSE);
    }

    private InventoryStockChangeResultResponse readResultResponse(
            ConvertibleClientHttpResponse response
    ) throws IOException {
        InventoryStockChangeResultResponse data = readData(response, RESULT_RESPONSE);
        if (data.status() == null || (data.status() == Status.APPLIED) != (data.result() != null)) {
            throw new StockChangeUnavailableException("Inventory 재고 변경 결과의 응답 형식이 올바르지 않습니다.");
        }
        return data;
    }

    private <T> T readData(
            ConvertibleClientHttpResponse response,
            ParameterizedTypeReference<ApiResponse<T>> responseType
    ) throws IOException {
        if (!HttpStatus.OK.equals(response.getStatusCode())) {
            throw new StockChangeUnavailableException("Inventory 응답 상태: " + response.getStatusCode().value());
        }

        ApiResponse<T> body = response.bodyTo(responseType);
        if (body == null || !body.success() || body.data() == null) {
            throw new StockChangeUnavailableException("Inventory 재고 응답이 올바르지 않습니다.");
        }
        return body.data();
    }

    @Getter
    public static class StockChangeRejectedException extends RuntimeException {
        private final int httpStatus;
        private final ApiResponse.ErrorBody error;

        public StockChangeRejectedException(int httpStatus, ApiResponse.ErrorBody error) {
            super(error.message());
            this.httpStatus = httpStatus;
            this.error = error;
        }
    }

    public static class StockChangeUnavailableException extends RuntimeException {

        public StockChangeUnavailableException(String message) {
            super(message);
        }

        public StockChangeUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
