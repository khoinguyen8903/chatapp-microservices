package com.chatapp.api_gateway.config;

import org.springframework.context.annotation.*;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;

@Configuration
public class ApiGatewaySecurityConfig {
    @Bean
    SecurityWebFilterChain routes(ServerHttpSecurity http) {
        // AuthenticationFilter validates bearer identity for the protected routes in application.yaml.
        return http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .authorizeExchange(routes -> routes.anyExchange().permitAll()).build();
    }
}
