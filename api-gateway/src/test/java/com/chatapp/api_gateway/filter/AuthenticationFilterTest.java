package com.chatapp.api_gateway.filter;

import com.chatapp.api_gateway.util.JwtUtil;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AuthenticationFilterTest {
    private static final String SECRET = "chat-history-test-key-used-only-in-tests";
    private GatewayFilter filter;

    @BeforeEach
    void setUp() {
        JwtUtil jwt = new JwtUtil();
        ReflectionTestUtils.setField(jwt, "secret", SECRET);
        jwt.init();
        AuthenticationFilter factory = new AuthenticationFilter();
        ReflectionTestUtils.setField(factory, "validator", new RouteValidator());
        ReflectionTestUtils.setField(factory, "jwtUtil", jwt);
        filter = factory.apply(new AuthenticationFilter.Config());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/messages/A/B", "/messages/A/eureka"})
    void missingTokenReturnsUnauthorized(String path) {
        assertUnauthorized(MockServerHttpRequest.get(path).header("X-User-Id", "A").build());
    }

    @Test
    void invalidSignatureReturnsUnauthorized() {
        String invalid = Jwts.builder().setSubject("A")
                .signWith(Keys.secretKeyFor(SignatureAlgorithm.HS256)).compact();
        assertUnauthorized(MockServerHttpRequest.get("/messages/A/B")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + invalid).build());
    }

    @Test
    void tokenWithoutSubjectReturnsUnauthorized() {
        String token = Jwts.builder().claim("name", "A")
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).compact();
        assertUnauthorized(MockServerHttpRequest.get("/messages/A/B")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).build());
    }

    @Test
    void authenticatedRequestForwardsOnlyTheVerifiedSubject() {
        String token = Jwts.builder().setSubject("C")
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).compact();
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/messages/A/B")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("x-user-id", "A", "B"));
        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        when(chain.filter(any())).thenReturn(Mono.empty());

        filter.filter(exchange, chain).block();
        verify(chain).filter(argThat(forwarded ->
                List.of("C").equals(forwarded.getRequest().getHeaders().get("X-User-Id"))));
    }

    private void assertUnauthorized(MockServerHttpRequest request) {
        var exchange = MockServerWebExchange.from(request);
        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        filter.filter(exchange, chain).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(chain);
    }
}
