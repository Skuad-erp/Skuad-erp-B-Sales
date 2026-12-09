package com.skuad.sales.client.inventory;

import com.skuad.sales.dto.ApiResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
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
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

@Component
@Profile("service-auth")
public class InventoryWarehouseClient {

    public static final int MAX_SEARCH_KEYWORD_LENGTH = 50;

    private static final ParameterizedTypeReference<ApiResponse<InventoryWarehouseSearchResponse>>
            SEARCH_RESPONSE_TYPE = new ParameterizedTypeReference<>() {};

    private final RestClient restClient;
    private final AuthorizedClientServiceOAuth2AuthorizedClientManager authorizedClientManager;
    private final String inventoryBaseUrl;

    public InventoryWarehouseClient(
            ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientService authorizedClients,
            @Value("${INVENTORY_BASE_URL:}") String inventoryBaseUrl
    ) {
        this.inventoryBaseUrl = inventoryBaseUrl.strip();
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(3));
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
            OAuth2AuthorizedClient client = authorizedClientManager.authorize(
                    OAuth2AuthorizeRequest.withClientRegistrationId("inventory")
                            .principal("sales")
                            .build());
            if (client == null) {
                throw new SearchUnavailableException("Inventory 서비스 토큰을 사용할 수 없습니다.");
            }

            ApiResponse<InventoryWarehouseSearchResponse> response = restClient.get()
                    .uri("/internal/inventory/warehouses/search?keyword={keyword}", search)
                    .headers(headers -> headers.setBearerAuth(client.getAccessToken().getTokenValue()))
                    .retrieve()
                    .body(SEARCH_RESPONSE_TYPE);

            if (response == null || !response.success()
                    || response.data() == null || response.data().warehouseCodes() == null) {
                throw new SearchUnavailableException("Inventory 지점 검색 응답이 올바르지 않습니다.");
            }
            return response.data().warehouseCodes();
        } catch (OAuth2AuthorizationException | RestClientException | IllegalArgumentException exception) {
            throw new SearchUnavailableException("Inventory 지점 검색 요청에 실패했습니다.", exception);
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
