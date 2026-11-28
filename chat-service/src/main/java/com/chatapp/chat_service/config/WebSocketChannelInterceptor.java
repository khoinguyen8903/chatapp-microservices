package com.chatapp.chat_service.config;

import com.chatapp.chat_service.service.ChatRoomService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.stomp.*;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class WebSocketChannelInterceptor implements ChannelInterceptor {
    private static final Set<String> SEND = Set.of("/app/chat", "/app/chat.react", "/app/chat.revoke",
            "/app/status", "/app/typing", "/app/call", "/app/user.addUser");
    private static final String ROOM_TOPIC = "/topic/chat/";
    private final JwtParser parser;
    private final ChatRoomService rooms;
    private final ConcurrentHashMap<String, String> sessions = new ConcurrentHashMap<>();

    public WebSocketChannelInterceptor(@Value("${JWT_SECRET}") String secret, ChatRoomService rooms) {
        this.rooms = rooms;
        parser = Jwts.parserBuilder().setSigningKey(Keys.hmacShaKeyFor(secret.trim().getBytes(StandardCharsets.UTF_8)))
                .build();
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        var headers = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (headers == null || headers.getCommand() == null) return message; // heartbeat
        switch (headers.getCommand()) {
            case CONNECT, STOMP -> {
                String bearer = headers.getFirstNativeHeader("Authorization");
                if (bearer == null || !bearer.startsWith("Bearer ")) throw ChatRoomService.forbidden();
                Claims claims = parser.parseClaimsJws(bearer.substring(7)).getBody();
                String id = claims.getSubject();
                ChatRoomService.requireUserId(id);
                String name = claims.get("fullName", String.class);
                if (name == null) name = claims.get("username", String.class);
                if (sessions.putIfAbsent(headers.getSessionId(), id) != null) throw ChatRoomService.forbidden();
                headers.setUser(new ChatPrincipal(id, name == null ? id : name));
            }
            case SEND, SUBSCRIBE -> {
                if (headers.getUser() == null || headers.getDestination() == null) throw ChatRoomService.forbidden();
                String id = headers.getUser().getName();
                String dest = headers.getDestination();
                if (headers.getCommand() == StompCommand.SEND) {
                    if (!SEND.contains(dest)) throw ChatRoomService.forbidden();
                } else if (dest.startsWith(ROOM_TOPIC)) {
                    String room = dest.substring(ROOM_TOPIC.length());
                    if (!room.matches("[a-zA-Z0-9_-]+")) throw ChatRoomService.forbidden();
                    rooms.requireRoom(room, id);
                } else if (!dest.equals("/topic/" + id) && !dest.equals("/topic/call/" + id)
                        && !dest.equals("/topic/presence/" + id)) {
                    throw ChatRoomService.forbidden();
                }
            }
            case UNSUBSCRIBE, DISCONNECT -> { }
            default -> throw ChatRoomService.forbidden();
        }
        return message;
    }

    @EventListener
    public void disconnected(SessionDisconnectEvent event) {
        sessions.remove(event.getSessionId());
    }

    public Message<?> authorizeDelivery(Message<?> message) {
        String dest = SimpMessageHeaderAccessor.getDestination(message.getHeaders());
        String room = (String) message.getHeaders().get("chatRoomId");
        if (dest != null && dest.startsWith(ROOM_TOPIC)) room = dest.substring(ROOM_TOPIC.length());
        if (room != null) {
            String session = SimpMessageHeaderAccessor.getSessionId(message.getHeaders());
            String user = session == null ? null : sessions.get(session);
            if (user == null || rooms.findByChatId(room).filter(r -> ChatRoomService.isMember(r, user)).isEmpty()) return null;
        }
        return message;
    }
}
