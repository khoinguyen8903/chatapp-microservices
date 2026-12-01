package com.chatapp.friend_service;

import com.chatapp.friend_service.client.AuthClient;
import com.chatapp.friend_service.client.NotificationClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class FriendServiceIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Value("${jwt.secret}") String jwtSecret;

    @MockBean AuthClient authClient;
    @MockBean NotificationClient notificationClient;

    private static final Map<String, AuthClient.AuthUserResponse> DIRECTORY = Map.of(
            "user-a", new AuthClient.AuthUserResponse("user-a", "alice", "Alice Nguyen", "/avatars/a.png"),
            "user-b", new AuthClient.AuthUserResponse("user-b", "bob", "Bob Tran", "/avatars/b.png"),
            "user-c", new AuthClient.AuthUserResponse("user-c", "charlie", "Charlie Le", "/avatars/c.png")
    );

    @BeforeEach
    void stubAuthDirectory() {
        when(authClient.getUserById(anyString())).thenAnswer(call -> {
            String id = call.getArgument(0);
            AuthClient.AuthUserResponse user = DIRECTORY.get(id);
            if (user == null) {
                throw new RuntimeException("Not found");
            }
            return user;
        });
        when(authClient.getProfiles(anyList())).thenAnswer(call -> {
            List<String> ids = call.getArgument(0);
            return ids.stream().filter(DIRECTORY::containsKey).map(DIRECTORY::get).toList();
        });
    }

    private String bearer(String userId) {
        AuthClient.AuthUserResponse u = DIRECTORY.get(userId);
        String token = Jwts.builder()
                .setSubject(userId)
                .claim("username", u != null ? u.getUsername() : userId)
                .claim("fullName", u != null ? u.getFullName() : userId)
                .signWith(Keys.hmacShaKeyFor(jwtSecret.trim().getBytes(StandardCharsets.UTF_8)), SignatureAlgorithm.HS256)
                .compact();
        return "Bearer " + token;
    }

    @Test
    void fullLifecycleCoversRejectResendUnfriendResendReplayProtectionAndBlockUnblock() throws Exception {
        // 1. Unauthenticated -> 401
        mvc.perform(get("/api/friends")).andExpect(status().isUnauthorized());

        // 2. Self friend request -> 400; Missing user -> 404
        mvc.perform(post("/api/friends/requests/send")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-a"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"receiverId\":\"user-a\"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/friends/requests/send")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-a"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"receiverId\":\"missing-user\"}"))
                .andExpect(status().isNotFound());

        // 3. Send A -> B, check status & enriched received/sent DTOs, then B rejects
        String sendRes1 = mvc.perform(post("/api/friends/requests/send")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-a"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"receiverId\":\"user-b\",\"message\":\"First hello\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.receiverUsername").value("bob"))
                .andReturn().getResponse().getContentAsString();
        String reqId1 = objectMapper.readTree(sendRes1).get("id").asText();

        mvc.perform(get("/api/friends/user-b/status")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-a")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_REQUEST"))
                .andExpect(jsonPath("$.canSendRequest").value(false));

        mvc.perform(get("/api/friends/requests/received")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-b")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].senderUsername").value("alice"))
                .andExpect(jsonPath("$[0].senderFullName").value("Alice Nguyen"));

        mvc.perform(put("/api/friends/requests/" + reqId1 + "/reject")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-b")))
                .andExpect(status().isOk());

        // Replay accept after reject MUST fail with 409
        mvc.perform(put("/api/friends/requests/" + reqId1 + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-b")))
                .andExpect(status().isConflict());

        // 4. Re-send after reject (B -> A) MUST succeed (no 409 lockout!)
        String sendRes2 = mvc.perform(post("/api/friends/requests/send")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-b"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"receiverId\":\"user-a\",\"message\":\"Second chance\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String reqId2 = objectMapper.readTree(sendRes2).get("id").asText();

        mvc.perform(put("/api/friends/requests/" + reqId2 + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-a")))
                .andExpect(status().isOk());

        // 5. Unfriend -> Replay old accept MUST fail with 404 (deleted) -> Re-send MUST succeed!
        mvc.perform(delete("/api/friends/user-b")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-a")))
                .andExpect(status().isNoContent());

        mvc.perform(put("/api/friends/requests/" + reqId2 + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-a")))
                .andExpect(status().isNotFound());

        String sendRes3 = mvc.perform(post("/api/friends/requests/send")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-a"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"receiverId\":\"user-b\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String reqId3 = objectMapper.readTree(sendRes3).get("id").asText();

        // 6. Block user-c & user-b -> verify enriched BlockedUserDTO -> Unblock!
        mvc.perform(post("/api/friends/user-b/block?reason=TestBlock")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-a")))
                .andExpect(status().isOk());

        // Pending reqId3 should have been cleaned up by block
        mvc.perform(get("/api/friends/requests/received")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-b")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());

        String blockedJson = mvc.perform(get("/api/friends/blocked")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-a")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].blockedUserId").value("user-b"))
                .andExpect(jsonPath("$[0].blockedUsername").value("bob"))
                .andExpect(jsonPath("$[0].createdAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        JsonNode arr = objectMapper.readTree(blockedJson);
        assertThat(arr).hasSize(1);

        mvc.perform(delete("/api/friends/user-b/block")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-a")))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/friends/blocked")
                        .header(HttpHeaders.AUTHORIZATION, bearer("user-a")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
    }
}
