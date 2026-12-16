package com.skuad.sales.client;

import com.skuad.sales.dto.ApiResponse;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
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
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClient.RequestHeadersSpec;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ExchangeFunction;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Function;
import java.util.function.Supplier;

public final class ServiceAuthenticatedClient {

    private static final String PRINCIPAL_NAME = "sales";
    private static final ParameterizedTypeReference<ApiResponse<Void>> ERROR_RESPONSE =
            new ParameterizedTypeReference<>() {};

    private final RestClient restClient;
    private final OAuth2AuthorizedClientService authorizedClients;
    private final AuthorizedClientServiceOAuth2AuthorizedClientManager authorizedClientManager;
    private final String registrationId;

    public ServiceAuthenticatedClient(
            ClientRegistrationRepository registrations,
            OAuth2AuthorizedClientService authorizedClients,
            String registrationId,
            String baseUrl
    ) {
        this.authorizedClients = authorizedClients;
        this.registrationId = registrationId;

        var httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(5));
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();

        var tokenErrorHandler = new OAuth2ErrorResponseErrorHandler();
        var tokenClient = new RestClientClientCredentialsTokenResponseClient();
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
        this.authorizedClientManager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(credentials -> credentials.accessTokenResponseClient(tokenClient))
                .build());
    }

    public <T> T exchange(
            Function<RestClient, RequestHeadersSpec<?>> requestFactory,
            ExchangeFunction<T> responseReader
    ) {
        return exchange(requestFactory, responseReader, authorize());
    }

    public <T> Supplier<T> prepareExchange(
            Function<RestClient, RequestHeadersSpec<?>> requestFactory,
            ExchangeFunction<T> responseReader
    ) {
        OAuth2AuthorizedClient client = authorize();
        return () -> exchange(requestFactory, responseReader, client);
    }

    private <T> T exchange(
            Function<RestClient, RequestHeadersSpec<?>> requestFactory,
            ExchangeFunction<T> responseReader,
            OAuth2AuthorizedClient client
    ) {
        OAuth2AuthorizedClient replacement;
        try {
            return exchangeOnce(requestFactory, responseReader, client);
        } catch (InvalidServiceTokenException e) {
            replacement = refresh(client);
        }
        try {
            return exchangeOnce(requestFactory, responseReader, replacement);
        } catch (InvalidServiceTokenException e) {
            evictIfCached(replacement);
            throw e;
        }
    }

    private <T> T exchangeOnce(
            Function<RestClient, RequestHeadersSpec<?>> requestFactory,
            ExchangeFunction<T> responseReader,
            OAuth2AuthorizedClient client
    ) {
        return requestFactory.apply(restClient)
                .headers(headers -> headers.setBearerAuth(client.getAccessToken().getTokenValue()))
                .exchange((request, response) -> {
                    if (HttpStatus.UNAUTHORIZED.equals(response.getStatusCode())) {
                        ApiResponse<Void> error = response.bodyTo(ERROR_RESPONSE);
                        if (error != null && !error.success() && error.error() != null
                                && "AUTH_SERVICE_TOKEN_INVALID".equals(error.error().code())) {
                            throw new InvalidServiceTokenException();
                        }
                        throw new RestClientException("내부 서비스 인증 응답이 올바르지 않습니다.");
                    }
                    return responseReader.exchange(request, response);
                });
    }

    private synchronized OAuth2AuthorizedClient authorize() {
        OAuth2AuthorizedClient client = authorizedClientManager.authorize(
                OAuth2AuthorizeRequest.withClientRegistrationId(registrationId)
                        .principal(PRINCIPAL_NAME)
                        .build());
        if (client == null) {
            throw new RestClientException("내부 서비스 토큰을 받을 수 없습니다.");
        }
        return client;
    }

    private synchronized OAuth2AuthorizedClient refresh(OAuth2AuthorizedClient rejected) {
        evictIfCached(rejected);
        return authorize();
    }

    private synchronized void evictIfCached(OAuth2AuthorizedClient rejected) {
        OAuth2AuthorizedClient cached = authorizedClients.loadAuthorizedClient(registrationId, PRINCIPAL_NAME);
        if (cached != null && cached.getAccessToken().getTokenValue().equals(rejected.getAccessToken().getTokenValue())) {
            authorizedClients.removeAuthorizedClient(registrationId, PRINCIPAL_NAME);
        }
    }

    private static final class InvalidServiceTokenException extends RestClientException {

        private InvalidServiceTokenException() {
            super("내부 서비스가 토큰을 거부했습니다.");
        }
    }
}
