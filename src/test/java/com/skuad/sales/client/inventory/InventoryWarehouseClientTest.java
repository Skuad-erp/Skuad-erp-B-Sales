package com.skuad.sales.client.inventory;

import com.skuad.sales.client.inventory.InventoryWarehouseClient.SearchUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InventoryWarehouseClientTest {

    @Test
    void reportsUnresolvedTokenUriAsSearchUnavailable() {
        ClientRegistration registration = ClientRegistration.withRegistrationId("inventory")
                .clientId("sales")
                .clientSecret("test-only")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope("inventory")
                .tokenUri("${AUTH_SERVICE_TOKEN_URI}")
                .build();
        InMemoryClientRegistrationRepository registrations = new InMemoryClientRegistrationRepository(registration);
        InventoryWarehouseClient client = new InventoryWarehouseClient(registrations,
                new InMemoryOAuth2AuthorizedClientService(registrations), "http://inventory.invalid");

        SearchUnavailableException exception = assertThrows(SearchUnavailableException.class,
                () -> client.searchBranchWarehouseCodes("강남"));

        assertInstanceOf(IllegalArgumentException.class, exception.getCause());
    }
}
