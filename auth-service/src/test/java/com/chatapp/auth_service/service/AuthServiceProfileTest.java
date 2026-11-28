package com.chatapp.auth_service.service;

import com.chatapp.auth_service.dto.UserProfileResponse;
import com.chatapp.auth_service.entity.User;
import com.chatapp.auth_service.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceProfileTest {
    @Mock private UserRepository users;
    @InjectMocks private AuthService auth;

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    void blankSearchReturnsNoUsersWithoutQueryingTheRepository(String query) {
        assertThat(auth.searchUsers(query)).isEmpty();

        verifyNoInteractions(users);
    }

    @Test
    void searchTrimsTheQueryAndReturnsMatchingUsers() {
        User user = profile();
        when(users.searchUsers("mai")).thenReturn(List.of(user));

        assertThat(auth.searchUsers("  mai ")).containsExactly(user);
    }

    @Test
    void updateProfileSavesAndReturnsTheEditedDetails() {
        User user = profile();
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        when(users.save(user)).thenReturn(user);

        User result = auth.updateProfile(user.getId(), "New Name", "123", "New bio", "new.png");

        assertThat(result.getFullName()).isEqualTo("New Name");
        assertThat(result.getPhone()).isEqualTo("123");
        assertThat(result.getBio()).isEqualTo("New bio");
        assertThat(result.getAvatarUrl()).isEqualTo("new.png");
        verify(users).save(user);
    }

    @ParameterizedTest
    @NullAndEmptySource
    void updateProfilePreservesExistingDetailsWhenNoEditsAreProvided(String name) {
        User user = profile();
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        when(users.save(user)).thenReturn(user);

        User result = auth.updateProfile(user.getId(), name, null, null, null);

        assertThat(result.getFullName()).isEqualTo("Mai Nguyen");
        assertThat(result.getPhone()).isEqualTo("456");
        assertThat(result.getBio()).isEqualTo("Original bio");
        assertThat(result.getAvatarUrl()).isEqualTo("original.png");
    }

    @Test
    void updateProfileRejectsMissingUserWithoutSaving() {
        when(users.findById("missing")).thenReturn(Optional.empty());

        assertThatIllegalArgumentException().isThrownBy(() -> auth.updateProfile("missing", "Name", null, null, null))
                .withMessage("User not found");

        verify(users, never()).save(any(User.class));
    }

    @Test
    void getProfileReturnsTheRequestedUser() {
        User user = profile();
        when(users.findById(user.getId())).thenReturn(Optional.of(user));

        assertThat(auth.getProfile(user.getId())).isSameAs(user);
    }

    @Test
    void getProfileRejectsMissingUser() {
        when(users.findById("missing")).thenReturn(Optional.empty());

        assertThatIllegalArgumentException().isThrownBy(() -> auth.getProfile("missing"))
                .withMessage("User not found");
    }

    @Test
    void mapToProfileResponseCopiesThePublicProfileFields() {
        User user = profile();

        UserProfileResponse result = auth.mapToProfileResponse(user);

        assertThat(result.getId()).isEqualTo(user.getId());
        assertThat(result.getUsername()).isEqualTo(user.getUsername());
        assertThat(result.getFullName()).isEqualTo(user.getFullName());
        assertThat(result.getEmail()).isEqualTo(user.getEmail());
        assertThat(result.getPhone()).isEqualTo(user.getPhone());
        assertThat(result.getBio()).isEqualTo(user.getBio());
        assertThat(result.getAvatarUrl()).isEqualTo(user.getAvatarUrl());
        assertThat(result.getIsActive()).isEqualTo(user.getIsActive());
    }

    @Test
    void mapToProfileResponseReturnsNullForAbsentUser() {
        assertThat(auth.mapToProfileResponse(null)).isNull();
    }

    private static User profile() {
        return User.builder()
                .id("user-id").username("mai").email("mai@example.test").fullName("Mai Nguyen")
                .phone("456").bio("Original bio").avatarUrl("original.png").isActive(true).build();
    }
}
