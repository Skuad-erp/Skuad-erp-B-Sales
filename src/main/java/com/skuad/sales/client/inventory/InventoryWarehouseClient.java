package com.skuad.sales.client.inventory;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.skuad.sales.dto.ApiResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.*;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

@Component
@Profile("service-auth")
public class InventoryWarehouseClient {

    public static final int MAX_SEARCH_KEYWORD_LENGTH = 50;

    private static final String REGISTRATION_ID = "inventory";
    private static final String CALLER = "sales";

    private static final ParameterizedTypeReference<ApiResponse<InventoryWarehouseSearchResponse>>
            SEARCH_RESPONSE_TYPE = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<ApiResponse<WarehouseDetails>>
            WAREHOUSE_RESPONSE_TYPE = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<ApiResponse<StockAvailability>>
            STOCK_AVAILABILITY_RESPONSE_TYPE = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<ApiResponse<Void>>
            ERROR_RESPONSE_TYPE = new ParameterizedTypeReference<>() {};

    private final RestClient restClient;
    private final AuthorizedClientServiceOAuth2AuthorizedClientManager authorizedClientManager;
    private final OAuth2AuthorizedClientService authorizedClients;
    private final String inventoryBaseUrl;

    public InventoryWarehouseClient(
            ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientService authorizedClients,
            @Value("${INVENTORY_BASE_URL:}") String inventoryBaseUrl
    ) {
        this.authorizedClients = authorizedClients;
        this.inventoryBaseUrl = inventoryBaseUrl.strip();
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(5));
        this.restClient = RestClient.builder()
                .baseUrl(this.inventoryBaseUrl)
                .requestFactory(requestFactory)
                .build();

        RestClientClientCredentialsTokenResponseClient tokenClient =
                new RestClientClientCredentialsTokenResponseClient();
        OAuth2ErrorResponseErrorHandler tokenErrorHandler = new OAuth2ErrorResponseErrorHandler();
        tokenClient.setRestClient(RestClient.builder()
                .requestFactory(requestFactory)
                .configureMessageConverters(converters -> {
                    converters.addCustomConverter(new FormHttpMessageConverter());
                    converters.addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter());
                })
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) ->
                        tokenErrorHandler.handleError(request.getURI(), request.getMethod(), response))
                .build());

        this.authorizedClientManager =
                new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, authorizedClients);
        this.authorizedClientManager.setAuthorizedClientProvider(
                OAuth2AuthorizedClientProviderBuilder.builder()
                        .clientCredentials(credentials -> credentials.accessTokenResponseClient(tokenClient))
                        .build());
    }

    public List<String> searchBranchWarehouseCodes(String keyword) {
        String search = keyword == null ? "" : keyword.strip();
        if (search.isEmpty() || search.length() > MAX_SEARCH_KEYWORD_LENGTH) {
            return List.of();
        }
        if (inventoryBaseUrl.isEmpty()) {
            throw new SearchUnavailableException("Inventory 호출 주소가 설정되지 않았습니다.");
        }

        try {
            ApiResponse<InventoryWarehouseSearchResponse> response = requestWithTokenRetry(token -> restClient.get()
                    .uri("/internal/inventory/warehouses/search?keyword={keyword}", search)
                    .headers(headers -> headers.setBearerAuth(token))
                    .retrieve()
                    .body(SEARCH_RESPONSE_TYPE));

            if (response == null || !response.success()
                    || response.data() == null || response.data().warehouseCodes() == null) {
                throw new SearchUnavailableException("Inventory 지점 검색 응답이 올바르지 않습니다.");
            }
            return response.data().warehouseCodes();
        } catch (OAuth2AuthorizationException | RestClientException
                 | IllegalArgumentException | IllegalStateException exception) {
            throw new SearchUnavailableException("Inventory 지점 검색 요청에 실패했습니다.", exception);
        }
    }

    public StockAvailability getStockAvailability(String warehouseCode, List<String> skus) {
        if (inventoryBaseUrl.isEmpty()) {
            throw new StockLookupUnavailableException("Inventory 호출 주소가 설정되지 않았습니다.");
        }

        try {
            ApiResponse<StockAvailability> response = requestWithTokenRetry(token -> restClient.post()
                    .uri("/internal/inventory/stocks/availability")
                    .headers(headers -> headers.setBearerAuth(token))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new StockAvailabilityRequest(warehouseCode, skus))
                    .retrieve()
                    .body(STOCK_AVAILABILITY_RESPONSE_TYPE));

            StockAvailability stock = response == null ? null : response.data();
            if (response == null || !response.success() || stock == null
                    || !warehouseCode.equals(stock.warehouseCode()) || stock.warehouseActive() == null
                    || stock.items() == null || stock.missingSkus() == null
                    || stock.items().stream().anyMatch(item -> item == null || item.sku() == null
                            || item.sku().isBlank() || item.availableQuantity() == null
                            || item.availableQuantity() < 0)) {
                throw new StockLookupUnavailableException("Inventory 가용재고 응답이 올바르지 않습니다.");
            }
            return stock;
        } catch (OAuth2AuthorizationException | RestClientException
                 | IllegalArgumentException | IllegalStateException exception) {
            throw new StockLookupUnavailableException("Inventory 가용재고 조회에 실패했습니다.", exception);
        }
    }

    public Optional<WarehouseDetails> findByCode(String warehouseCode) {
        if (inventoryBaseUrl.isEmpty()) {
            throw new WarehouseLookupUnavailableException("Inventory 호출 주소가 설정되지 않았습니다.");
        }

        String code = warehouseCode.strip().toUpperCase(Locale.ROOT);
        try {
            return requestWithTokenRetry(token -> readWarehouse(code, token));
        } catch (OAuth2AuthorizationException | RestClientException
                 | IllegalArgumentException | IllegalStateException exception) {
            throw new WarehouseLookupUnavailableException("Inventory 창고 조회에 실패했습니다.", exception);
        }
    }

    private Optional<WarehouseDetails> readWarehouse(String code, String token) {
        try {
            ApiResponse<WarehouseDetails> response = restClient.get()
                    .uri("/internal/inventory/warehouses/{warehouseCode}", code)
                    .headers(headers -> headers.setBearerAuth(token))
                    .retrieve()
                    .body(WAREHOUSE_RESPONSE_TYPE);

            WarehouseDetails warehouse = response == null ? null : response.data();
            if (response == null || !response.success() || warehouse == null
                    || !code.equals(warehouse.code()) || warehouse.active() == null
                    || (!"BRANCH".equals(warehouse.type()) && !"HQ".equals(warehouse.type()))) {
                throw new WarehouseLookupUnavailableException("Inventory 창고 응답이 올바르지 않습니다.");
            }

            SupplyWarehouse supply = warehouse.supplyWarehouse();
            if (supply != null && (supply.code() == null || supply.code().isBlank() || supply.active() == null)) {
                throw new WarehouseLookupUnavailableException("Inventory 담당 창고 응답이 올바르지 않습니다.");
            }
            return Optional.of(warehouse);
        } catch (HttpClientErrorException.NotFound exception) {
            if (hasErrorCode(exception, "WAREHOUSE_NOT_FOUND")) {
                return Optional.empty();
            }
            throw exception;
        }
    }

    private <T> T requestWithTokenRetry(Function<String, T> request) {
        String token = inventoryAccessToken();
        try {
            return request.apply(token);
        } catch (HttpClientErrorException.Unauthorized exception) {
            if (!hasErrorCode(exception, "AUTH_SERVICE_TOKEN_INVALID")) {
                throw exception;
            }
            return request.apply(refreshInventoryAccessToken(token));
        }
    }

    private String inventoryAccessToken() {
        OAuth2AuthorizedClient client = authorizedClientManager.authorize(
                OAuth2AuthorizeRequest.withClientRegistrationId(REGISTRATION_ID)
                        .principal(CALLER)
                        .build());
        if (client == null) {
            throw new IllegalStateException("Inventory 서비스 토큰을 사용할 수 없습니다.");
        }
        return client.getAccessToken().getTokenValue();
    }

    private synchronized String refreshInventoryAccessToken(String rejectedToken) {
        OAuth2AuthorizedClient cached = authorizedClients.loadAuthorizedClient(REGISTRATION_ID, CALLER);
        if (cached != null && rejectedToken.equals(cached.getAccessToken().getTokenValue())) {
            authorizedClients.removeAuthorizedClient(REGISTRATION_ID, CALLER);
        }
        return inventoryAccessToken();
    }

    private static boolean hasErrorCode(RestClientResponseException exception, String code) {
        ApiResponse<Void> response = exception.getResponseBodyAs(ERROR_RESPONSE_TYPE);
        return response != null && !response.success() && response.error() != null
                && code.equals(response.error().code());
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WarehouseDetails(String code, String type, Boolean active, SupplyWarehouse supplyWarehouse) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SupplyWarehouse(String code, Boolean active) {
    }

    private record StockAvailabilityRequest(String warehouseCode, List<String> skus) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StockAvailability(
            String warehouseCode,
            Boolean warehouseActive,
            List<StockAvailabilityItem> items,
            List<String> missingSkus
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StockAvailabilityItem(String sku, Integer availableQuantity) {
    }

    public static class StockLookupUnavailableException extends RuntimeException {

        public StockLookupUnavailableException(String message) {
            super(message);
        }

        public StockLookupUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static class WarehouseLookupUnavailableException extends RuntimeException {

        public WarehouseLookupUnavailableException(String message) {
            super(message);
        }

        public WarehouseLookupUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static class SearchUnavailableException extends RuntimeException {

        public SearchUnavailableException(String message) {
            super(message);
        }

        public SearchUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
