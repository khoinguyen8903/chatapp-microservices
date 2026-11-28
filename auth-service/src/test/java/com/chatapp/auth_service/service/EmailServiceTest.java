package com.chatapp.auth_service.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class EmailServiceTest {
    @Mock private JavaMailSender mailSender;
    @Captor private ArgumentCaptor<SimpleMailMessage> sentMessage;
    private EmailService emails;

    @BeforeEach
    void setUp() {
        emails = new EmailService(mailSender);
        ReflectionTestUtils.setField(emails, "fromEmail", "chatify@example.test");
        ReflectionTestUtils.setField(emails, "verificationBaseUrl", "https://example.test/verify");
    }

    @Test
    void verificationEmailContainsTheUsersPersonalVerificationLink() {
        emails.sendVerificationEmail("mai@example.test", "test-token", "mai");

        verify(mailSender).send(sentMessage.capture());
        SimpleMailMessage message = sentMessage.getValue();
        assertThat(message.getFrom()).isEqualTo("chatify@example.test");
        assertThat(message.getTo()).containsExactly("mai@example.test");
        assertThat(message.getSubject()).isEqualTo("Chatify - Email Verification");
        assertThat(message.getText()).contains("Hello mai,", "https://example.test/verify?token=test-token");
    }

    @Test
    void welcomeEmailConfirmsVerificationToTheNamedRecipient() {
        emails.sendWelcomeEmail("mai@example.test", "mai");

        verify(mailSender).send(sentMessage.capture());
        SimpleMailMessage message = sentMessage.getValue();
        assertThat(message.getFrom()).isEqualTo("chatify@example.test");
        assertThat(message.getTo()).containsExactly("mai@example.test");
        assertThat(message.getSubject()).isEqualTo("Welcome to Chatify!");
        assertThat(message.getText()).contains("Hello mai,", "Your email has been successfully verified!");
    }
}
