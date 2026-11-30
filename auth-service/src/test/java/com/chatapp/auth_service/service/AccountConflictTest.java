package com.chatapp.auth_service.service;

import com.chatapp.auth_service.dto.RegisterRequest;
import com.chatapp.auth_service.exception.AccountProblem;
import com.chatapp.auth_service.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AccountConflictTest {
    @Test void duplicateUsernameIsAConflictBeforeMailOrPersistence() {
        var users = mock(UserRepository.class);
        var mail = mock(EmailService.class);
        when(users.existsByUsername("member")).thenReturn(true);
        var request = new RegisterRequest();
        request.setUsername("member");
        var service = new AuthService(users,null,null,mail);
        var problem = catchThrowableOfType(() -> service.register(request), AccountProblem.class);
        assertThat(problem.status()).isEqualTo(HttpStatus.CONFLICT);
        verify(users,never()).save(any());
        verifyNoInteractions(mail);
    }
}
