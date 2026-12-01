package com.chatapp.auth_service;

import com.chatapp.auth_service.dto.RegisterRequest;
import com.chatapp.auth_service.entity.User;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validator;
import com.chatapp.auth_service.repository.UserRepository;
import com.chatapp.auth_service.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ProfilePrivacyTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired JwtService jwt;
    @Autowired ObjectMapper json;
    @Autowired Validator validator;

    @Test
    void webRegistrationAcceptsFullNameAndChecksFieldLengths() throws Exception {
        RegisterRequest request = json.readValue("""
                {"username":"mai","password":"secret","email":"mai@example.test","fullName":"Mai Nguyen"}
                """, RegisterRequest.class);
        assertThat(request.getDisplayName()).isEqualTo("Mai Nguyen");
        assertThat(validator.validate(request)).isEmpty();
        request.setPassword("p".repeat(73));
        request.setEmail("a".repeat(244) + "@example.test");
        assertThat(validator.validate(request)).extracting(error -> error.getPropertyPath().toString())
                .contains("email", "password");
    }

    private User saveUser(String name) {
        return users.save(User.builder().username(name).password("unused").isActive(true)
                .email(name + "@example.test").phone("123").build());
    }

    @Test
    void contactDetailsAreVisibleOnlyToTheOwnerOnBothRoutes() throws Exception {
        User owner = saveUser("owner");
        User viewer = saveUser("viewer");
        for (String path : new String[]{"/api/auth/users/{id}", "/api/users/{id}/profile"}) {
            mvc.perform(get(path, owner.getId())).andExpect(status().isUnauthorized());
            mvc.perform(get(path, owner.getId()).header("Authorization", "Bearer " + jwt.generateToken(viewer)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.username").value("owner"))
                    .andExpect(jsonPath("$.email").doesNotHaveJsonPath()).andExpect(jsonPath("$.phone").doesNotHaveJsonPath());
            mvc.perform(get(path, owner.getId()).header("Authorization", "Bearer " + jwt.generateToken(owner)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(owner.getEmail()))
                    .andExpect(jsonPath("$.phone").value(owner.getPhone()));
        }
    }

    @Test
    void searchTreatsWildcardsLiterallyAndLimitsMatchesToPublicUsernames() throws Exception {
        User caller = saveUser("person");
        for (int i = 0; i < 22; i++) saveUser("person" + i);
        User special = saveUser("literal%_\\name");
        for (String keyword : new String[]{"%", "_", "\\", "%_\\"}) {
            assertThat(users.searchUsers(keyword)).containsExactly(special);
        }
        assertThat(users.searchUsers("example.test")).isEmpty();
        assertThat(users.searchUsers("PERSON")).hasSize(20);
        mvc.perform(get("/api/users/search").param("keyword", "person")
                        .header("Authorization", "Bearer " + jwt.generateToken(caller)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.username == 'person')]").isEmpty())
                .andExpect(jsonPath("$[0].username").value("person0"));
    }

    @Test
    void friendProfilesReturnNormalizedAvatarUrls() throws Exception {
        User owner = saveUser("owner");
        owner.setAvatarUrl("/chatapp-files/photo.png");
        mvc.perform(post("/internal/friend-profiles").contentType("application/json")
                        .content("[\"" + owner.getId() + "\"]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].avatarUrl").value("/avatars/legacy/" + owner.getId() + "/photo.png"));
    }

    @Test
    void expiredTokenReturnsBadRequestAndLeavesAccountInactive() throws Exception {
        User owner = saveUser("owner");
        owner.setIsActive(false);
        owner.setVerificationToken(UUID.randomUUID() + "-1");
        mvc.perform(get("/api/auth/verify").param("token", owner.getVerificationToken()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Verification token has expired"));
        assertThat(owner.getIsActive()).isFalse();
    }
}
