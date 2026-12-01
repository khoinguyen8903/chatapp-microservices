package com.chatapp.auth_service.config;

import com.chatapp.auth_service.security.JwtFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtFilter jwtFilter;
    private final AuthenticationProvider authenticationProvider;

    public SecurityConfig(JwtFilter jwtFilter, AuthenticationProvider authenticationProvider) {
        this.jwtFilter = jwtFilter;
        this.authenticationProvider = authenticationProvider;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/v3/api-docs").permitAll()
                        // Public endpoints: registration, login, verification
                        .requestMatchers("/api/auth/register", "/api/auth/login", "/api/auth/verify", "/api/auth/resend-verification").permitAll()
                        .requestMatchers("/api/auth/check/**").permitAll()
                        .requestMatchers("/api/auth/users/**").authenticated()
                        // Protected endpoint: current user profile (requires authentication)
                        .requestMatchers("/api/users/profile").authenticated()
                        // Protected endpoint: search users (requires authentication - only logged-in users can search)
                        .requestMatchers("GET", "/api/users/search").authenticated()
                        // Public endpoint for service-to-service calls: GET /api/users/{userId} (UUID pattern only)
                        // This allows chat-service to query user info by ID without authentication
                        .requestMatchers(request -> request.getMethod().equals("GET") 
                                && request.getRequestURI().matches("/api/users/[a-fA-F0-9\\-]{36}$")).permitAll()
                        // Protected endpoints: all other /api/users/** operations (requires authentication)
                        // This includes /api/users/{userId}/profile and other endpoints
                        .requestMatchers("/api/users/**").authenticated()
                        // Protected endpoint: current user info
                        .requestMatchers("/api/auth/me").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/internal/friend-profiles").permitAll()
                        .anyRequest().authenticated()
                )
                .exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .sessionManagement(sess -> sess.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authenticationProvider(authenticationProvider)
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}