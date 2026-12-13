package com.skuad.sales;

import com.skuad.sales.dto.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.*;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

    @Bean
    @Profile("postgres")
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JsonMapper jsonMapper,
            @Qualifier("requestMappingHandlerMapping")
            ObjectProvider<RequestMappingHandlerMapping> handlerMappings
    ) throws Exception {
        AuthenticationEntryPoint unauthorized = (request, response, exception) -> {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            writeError(response, jsonMapper, HttpStatus.UNAUTHORIZED,
                    "AUTH_ACCESS_TOKEN_INVALID", "유효한 로그인 토큰이 필요합니다.");
        };

        var dashboardRoute = PathPatternRequestMatcher.pathPattern("/api/sales/dashboard");
        String salesOrdersPath = "/api/sales-orders";
        var salesOrdersRoute = PathPatternRequestMatcher.pathPattern(salesOrdersPath);
        var submitSalesOrder = PathPatternRequestMatcher.pathPattern(HttpMethod.POST, salesOrdersPath);
        RequestMatcher unsupportedSalesOrdersMethod = request ->
                salesOrdersRoute.matches(request) && isUnsupportedMethod(request, handlerMappings);

        return http
                .csrf(csrf -> csrf.ignoringRequestMatchers(dashboardRoute, submitSalesOrder, unsupportedSalesOrdersMethod))
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(dashboardRoute)
                        .access((authentication, context) ->
                                new AuthorizationDecision(hasActiveHqAccess(authentication.get())))
                        .requestMatchers(submitSalesOrder)
                        .access((authentication, context) ->
                                new AuthorizationDecision(hasActiveBranchAccess(authentication.get())))
                        .requestMatchers(HttpMethod.GET, salesOrdersPath, "/api/sales-orders/summary")
                        .access((authentication, context) -> new AuthorizationDecision(
                                authentication.get() instanceof JwtAuthenticationToken user
                                        && "ACTIVE".equals(user.getToken().getClaimAsString("status"))))
                        .requestMatchers(HttpMethod.GET, "/api/sales-orders/{soNumber}").authenticated()
                        .requestMatchers(unsupportedSalesOrdersMethod)
                        .access((authentication, context) -> {
                            Authentication user = authentication.get();
                            return new AuthorizationDecision(hasActiveHqAccess(user) || hasActiveBranchAccess(user));
                        })
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(unauthorized)
                        .accessDeniedHandler((request, response, exception) ->
                                writeAccessDenied(response, jsonMapper)))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .authenticationEntryPoint(unauthorized)
                        .jwt(Customizer.withDefaults()))
                .build();
    }

    private static boolean isUnsupportedMethod(
            HttpServletRequest request,
            ObjectProvider<RequestMappingHandlerMapping> handlerMappings
    ) {
        try {
            handlerMappings.getObject().getHandler(request);
            return false;
        } catch (HttpRequestMethodNotSupportedException exception) {
            return true;
        } catch (Exception exception) {
            // Only confirmed method mismatches can reach the MVC error handler.
            return false;
        }
    }

    private static boolean hasActiveBranchAccess(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken user)) {
            return false;
        }

        Jwt token = user.getToken();
        String role = token.getClaimAsString("role");
        String tenancyCode = token.getClaimAsString("tenancy_code");

        return ("BRANCH_MANAGER".equals(role) || "BRANCH_STAFF".equals(role))
                && "ACTIVE".equals(token.getClaimAsString("status"))
                && "BRANCH".equals(token.getClaimAsString("tenancy_type"))
                && tenancyCode != null
                && tenancyCode.startsWith("WH-BR-");
    }

    private static boolean hasActiveHqAccess(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken user)) {
            return false;
        }

        Jwt token = user.getToken();
        String role = token.getClaimAsString("role");

        return ("ADMIN".equals(role) || "HQ_MANAGER".equals(role) || "HQ_STAFF".equals(role))
                && "ACTIVE".equals(token.getClaimAsString("status"))
                && "HQ".equals(token.getClaimAsString("tenancy_type"))
                && "HQ".equals(token.getClaimAsString("tenancy_code"));
    }

    @Bean
    @Profile("postgres")
    OAuth2TokenValidator<Jwt> userAccessTokenValidator() {
        return new DelegatingOAuth2TokenValidator<>(
                new JwtClaimValidator<Object>("sid",
                        sid -> (sid instanceof Integer || sid instanceof Long)
                                && ((Number) sid).longValue() > 0),
                new JwtClaimValidator<Instant>("exp",
                        exp -> exp != null && exp.isAfter(Instant.now()))
        );
    }

    @Bean
    @Profile("!postgres")
    SecurityFilterChain localSecurityFilterChain(HttpSecurity http) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .anyRequest().denyAll())
                .build();
    }

    private void writeAccessDenied(HttpServletResponse response, JsonMapper jsonMapper)
            throws IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        if (authentication instanceof JwtAuthenticationToken user
                && "PENDING".equals(user.getToken().getClaimAsString("status"))) {
            writeError(response, jsonMapper, HttpStatus.FORBIDDEN,
                    "AUTH_PASSWORD_CHANGE_REQUIRED", "비밀번호를 먼저 변경해 주세요.");
            return;
        }

        writeError(response, jsonMapper, HttpStatus.FORBIDDEN,
                "AUTH_ACCESS_DENIED", "이 기능을 사용할 권한이 없습니다.");
    }

    private void writeError(HttpServletResponse response, JsonMapper jsonMapper,
                            HttpStatus status, String code, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        jsonMapper.writeValue(response.getWriter(), ApiResponse.failure(code, message, null));
    }
}
