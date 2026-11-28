package com.chatapp.auth_service.service;

import com.chatapp.auth_service.dto.LoginRequest;
import com.chatapp.auth_service.dto.LoginResponse;
import com.chatapp.auth_service.entity.User;
import com.chatapp.auth_service.repository.UserRepository;
import com.chatapp.auth_service.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private JwtService jwtService;
    @Mock private EmailService emailService;

    private AuthService authService;

    @BeforeEach
    void setUp() {
        authService = new AuthService(userRepository, passwordEncoder, jwtService, emailService);
    }

    @Test
    void loginReturnsTokenAndUserDetailsWhenPasswordMatchesAndEmailIsVerified() {
        User user = userWithVerifiedEmail(true);
        LoginRequest request = loginRequest(user.getUsername(), "correct-password");
        when(userRepository.findByUsername(request.getUsername())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(request.getPassword(), user.getPassword())).thenReturn(true);
        when(jwtService.generateToken(user)).thenReturn("test-jwt");

        LoginResponse response = authService.login(request);

        assertEquals("test-jwt", response.getToken());
        assertEquals(user.getId(), response.getUserId());
        assertEquals(user.getFullName(), response.getFullName());
        assertEquals(user.getUsername(), response.getUsername());
        assertEquals(user.getEmail(), response.getEmail());
        verify(jwtService).generateToken(same(user));
    }

    @Test
    void loginRejectsWrongPasswordWithoutIssuingToken() {
        User user = userWithVerifiedEmail(true);
        LoginRequest request = loginRequest(user.getUsername(), "wrong-password");
        when(userRepository.findByUsername(request.getUsername())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(request.getPassword(), user.getPassword())).thenReturn(false);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> authService.login(request));

        assertEquals("Invalid username or password", error.getMessage());
        verifyNoInteractions(jwtService);
    }

    @Test
    void loginRejectsUnverifiedEmailEvenWhenPasswordMatches() {
        User user = userWithVerifiedEmail(false);
        LoginRequest request = loginRequest(user.getUsername(), "correct-password");
        when(userRepository.findByUsername(request.getUsername())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(request.getPassword(), user.getPassword())).thenReturn(true);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> authService.login(request));

        assertEquals("Please verify your email before logging in", error.getMessage());
        verifyNoInteractions(jwtService);
    }

    @Test
    void loginRejectsUnknownUsernameBeforeCheckingPasswordOrIssuingToken() {
        LoginRequest request = loginRequest("unknown-user", "any-password");
        when(userRepository.findByUsername(request.getUsername())).thenReturn(Optional.empty());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> authService.login(request));

        assertEquals("Invalid username or password", error.getMessage());
        verifyNoInteractions(passwordEncoder, jwtService);
    }

    private static User userWithVerifiedEmail(boolean verified) {
        return User.builder()
                .id("test-user-id")
                .username("mai")
                .password("stored-password-hash")
                .fullName("Mai Nguyen")
                .email("mai@example.test")
                .isActive(verified)
                .build();
    }

    private static LoginRequest loginRequest(String username, String password) {
        LoginRequest request = new LoginRequest();
        request.setUsername(username);
        request.setPassword(password);
        return request;
    }
}
