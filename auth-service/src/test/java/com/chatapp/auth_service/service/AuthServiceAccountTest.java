package com.chatapp.auth_service.service;

import com.chatapp.auth_service.dto.RegisterRequest;
import com.chatapp.auth_service.entity.User;
import com.chatapp.auth_service.repository.UserRepository;
import com.chatapp.auth_service.security.JwtService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceAccountTest {
    @Mock private UserRepository users;
    @Mock private PasswordEncoder passwords;
    @Mock private JwtService jwt;
    @Mock private EmailService emails;
    @InjectMocks private AuthService auth;

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "Mai Nguyen")
    void registerStoresAnInactiveUserAndSendsTheSavedVerificationToken(String displayName) {
        RegisterRequest request = registrationRequest();
        request.setDisplayName(displayName);
        when(passwords.encode(request.getPassword())).thenReturn("encoded-password");
        when(users.save(any(User.class))).thenAnswer(call -> {
            User user = call.getArgument(0);
            user.setId("new-user-id");
            return user;
        });

        String id = auth.register(request);

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users).save(saved.capture());
        User user = saved.getValue();
        assertThat(id).isEqualTo("new-user-id");
        assertThat(user.getUsername()).isEqualTo(request.getUsername());
        assertThat(user.getFullName()).isEqualTo(displayName == null ? request.getUsername() : displayName);
        assertThat(user.getEmail()).isEqualTo(request.getEmail());
        assertThat(user.getPassword()).isEqualTo("encoded-password");
        assertThat(user.getIsActive()).isFalse();
        assertThat(user.getVerificationToken()).isNotBlank();
        verify(emails).sendVerificationEmail(request.getEmail(), user.getVerificationToken(), request.getUsername());
    }

    @Test
    void registerRejectsDuplicateUsernameBeforeSavingOrSendingEmail() {
        RegisterRequest request = registrationRequest();
        when(users.existsByUsername(request.getUsername())).thenReturn(true);

        assertThatIllegalArgumentException().isThrownBy(() -> auth.register(request))
                .withMessage("Username already exists");

        verify(users, never()).save(any(User.class));
        verifyNoInteractions(emails);
    }

    @Test
    void registerRejectsDuplicateEmailBeforeSavingOrSendingEmail() {
        RegisterRequest request = registrationRequest();
        when(users.existsByEmail(request.getEmail())).thenReturn(true);

        assertThatIllegalArgumentException().isThrownBy(() -> auth.register(request))
                .withMessage("Email already exists");

        verify(users, never()).save(any(User.class));
        verifyNoInteractions(emails);
    }

    @Test
    void verifyEmailActivatesUserClearsTokenAndSendsWelcomeEmail() {
        User user = userAwaitingVerification();
        when(users.findByVerificationToken("original-token")).thenReturn(Optional.of(user));
        when(users.save(user)).thenReturn(user);

        boolean verified = auth.verifyEmail("original-token");

        assertThat(verified).isTrue();
        assertThat(user.getIsActive()).isTrue();
        assertThat(user.getVerificationToken()).isNull();
        verify(users).save(user);
        verify(emails).sendWelcomeEmail(user.getEmail(), user.getUsername());
    }

    @Test
    void verifyEmailRejectsUnknownTokenWithoutSendingWelcomeEmail() {
        when(users.findByVerificationToken("unknown-token")).thenReturn(Optional.empty());

        assertThatIllegalArgumentException().isThrownBy(() -> auth.verifyEmail("unknown-token"))
                .withMessage("Invalid verification token");

        verify(users, never()).save(any(User.class));
        verifyNoInteractions(emails);
    }

    @Test
    void verifyEmailRejectsAlreadyVerifiedUserWithoutSendingAnotherWelcomeEmail() {
        User user = userAwaitingVerification();
        user.setIsActive(true);
        when(users.findByVerificationToken("original-token")).thenReturn(Optional.of(user));

        assertThatIllegalArgumentException().isThrownBy(() -> auth.verifyEmail("original-token"))
                .withMessage("Email already verified");

        verify(users, never()).save(any(User.class));
        verifyNoInteractions(emails);
    }

    @Test
    void resendReplacesStoredTokenAndEmailsTheReplacement() {
        User user = userAwaitingVerification();
        String previousToken = user.getVerificationToken();
        when(users.findByEmail(user.getEmail())).thenReturn(Optional.of(user));

        auth.resendVerificationEmail(user.getEmail());

        assertThat(user.getVerificationToken()).isNotBlank().isNotEqualTo(previousToken);
        assertThat(user.getIsActive()).isFalse();
        verify(users).save(user);
        verify(emails).sendVerificationEmail(user.getEmail(), user.getVerificationToken(), user.getUsername());
    }

    @Test
    void resendRejectsAnUnknownAddress() {
        String email = "unknown@example.test";
        when(users.findByEmail(email)).thenReturn(Optional.empty());

        assertThatIllegalArgumentException().isThrownBy(() -> auth.resendVerificationEmail(email))
                .withMessage("Email not found");

        verify(users, never()).save(any(User.class));
        verifyNoInteractions(emails);
    }

    @Test
    void resendRejectsAnAlreadyVerifiedAddress() {
        User user = userAwaitingVerification();
        user.setIsActive(true);
        when(users.findByEmail(user.getEmail())).thenReturn(Optional.of(user));

        assertThatIllegalArgumentException().isThrownBy(() -> auth.resendVerificationEmail(user.getEmail()))
                .withMessage("Email already verified");

        verify(users, never()).save(any(User.class));
        verifyNoInteractions(emails);
    }

    private static RegisterRequest registrationRequest() {
        RegisterRequest request = new RegisterRequest();
        request.setUsername("mai");
        request.setEmail("mai@example.test");
        request.setPassword("example-password");
        return request;
    }

    private static User userAwaitingVerification() {
        return User.builder().username("mai").email("mai@example.test")
                .isActive(false).verificationToken("original-token").build();
    }
}
