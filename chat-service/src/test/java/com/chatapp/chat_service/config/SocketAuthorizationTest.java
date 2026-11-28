package com.chatapp.chat_service.config;

import com.chatapp.chat_service.service.ChatRoomService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class SocketAuthorizationTest {
    private static final String SECRET = "fixture-secret-for-local-stomp-tests-only";
    private final WebSocketChannelInterceptor security = new WebSocketChannelInterceptor(SECRET, mock(ChatRoomService.class));

    private void frame(StompHeaderAccessor headers) {
        headers.setLeaveMutable(true);
        security.preSend(MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders()), null);
    }

    private StompHeaderAccessor connect(long expiration) {
        var headers = StompHeaderAccessor.create(StompCommand.CONNECT);
        headers.setSessionId("fixture");
        String token = Jwts.builder().setSubject("A").claim("fullName", "Member A").setExpiration(new Date(expiration))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).compact();
        headers.setNativeHeader("Authorization", "Bearer " + token);
        headers.setNativeHeader("X-User-Name", "untrusted");
        return headers;
    }

    @Test
    void verifiedSubjectAndNameBecomeThePrincipal() {
        var headers = connect(System.currentTimeMillis() + 60000);
        frame(headers);
        assertEquals(new ChatPrincipal("A", "Member A"), headers.getUser());
    }

    @Test
    void expiredConnectIsRejected() {
        var headers = connect(1000);
        assertThrows(io.jsonwebtoken.ExpiredJwtException.class, () -> frame(headers));
        assertNull(headers.getUser());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/topic/B", "/app/unknown", "/topic/chat/group"})
    void onlyApplicationSendDestinationsAreAllowed(String destination) {
        var headers = StompHeaderAccessor.create(StompCommand.SEND);
        headers.setDestination(destination);
        headers.setUser(new ChatPrincipal("A", "Member A"));
        assertThrows(ResponseStatusException.class, () -> frame(headers));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/topic/call/B", "/topic/presence/B", "/topic/*", "/topic/chat/**"})
    void subscriptionsRequireAnExactAuthorizedDestination(String destination) {
        var headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setDestination(destination);
        headers.setUser(new ChatPrincipal("A", "Member A"));
        assertThrows(ResponseStatusException.class, () -> frame(headers));
    }
}
