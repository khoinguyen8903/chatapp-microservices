package com.chatapp.chat_service.controller;

import com.chatapp.chat_service.dto.AddMembersRequest;
import com.chatapp.chat_service.dto.KickMemberRequest;
import com.chatapp.chat_service.dto.ReactionRequest;
import com.chatapp.chat_service.dto.RoleActionRequest;
import com.chatapp.chat_service.enums.MessageStatus;
import com.chatapp.chat_service.enums.MessageType;
import com.chatapp.chat_service.model.ChatMessage;
import com.chatapp.chat_service.model.ChatRoom;
import com.chatapp.chat_service.model.TypingMessage;
import com.chatapp.chat_service.model.UserStatus;
import com.chatapp.chat_service.service.ChatMessageService;
import com.chatapp.chat_service.service.ChatRoomService;
import com.chatapp.chat_service.service.UserStatusService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;
import java.util.Date;
import com.chatapp.chat_service.config.ChatPrincipal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Controller
public class ChatController {

    @Autowired private SimpMessagingTemplate messagingTemplate;
    @Autowired private ChatMessageService chatMessageService;
    @Autowired private ChatRoomService chatRoomService;
    @Autowired private UserStatusService userStatusService;

    // 1. XỬ LÝ TIN NHẮN
    @MessageMapping("/chat")
    public void processMessage(@Payload ChatMessage input, Principal principal) {
        String sender = principal.getName();
        ChatPrincipal user = (ChatPrincipal) principal;
        String recipient = input.getRecipientId();
        ChatRoomService.requireUserId(recipient);
        Optional<ChatRoom> group = chatRoomService.findByChatId(recipient).filter(ChatRoom::isGroup);
        String roomId = group.map(room -> ChatRoomService.requireMember(room, sender).getChatId())
                .orElseGet(() -> chatRoomService.getChatRoomId(sender, recipient, true).orElseThrow());
        if (input.getType() == null || input.getType() == MessageType.SYSTEM) throw ChatRoomService.forbidden();
        ChatMessage message = ChatMessage.builder().senderId(sender).senderName(user.displayName())
                .recipientId(recipient).chatId(roomId).type(input.getType()).content(input.getContent())
                .fileName(input.getFileName()).replyToId(input.getReplyToId()).timestamp(new Date()).build();
        ChatMessage saved = chatMessageService.save(message, user.displayName());
        List<String> recipients = group.isPresent() ? chatRoomService.requireRoom(roomId, sender).getMemberIds()
                : List.of(sender, recipient);
        for (String member : recipients) sendRoomEvent("/topic/" + member, roomId, saved);
    }

    private void sendRoomEvent(String destination, String roomId, Object event) {
        messagingTemplate.convertAndSend(destination, event, message -> {
            var headers = org.springframework.messaging.support.MessageBuilder.fromMessage(message);
            return headers.setHeader("chatRoomId", roomId).build();
        });
    }

    /**
     * [NEW] React to a message (toggle/update/remove) and broadcast to room topic.
     * Frontend sends: { messageId, userId, chatId, type }
     * Backend broadcasts updated ChatMessage to: /topic/chat/{chatId}
     */
    @MessageMapping("/chat.react")
    public void reactToMessage(@Payload ReactionRequest request, Principal user) {
        String room = chatRoomService.resolveRoom(request.getChatId(), user.getName()).getChatId();
        chatMessageService.requireMessage(request.getMessageId(), room, user.getName());
        ChatMessage updated = chatMessageService.reactToMessage(request.getMessageId(), user.getName(), request.getType());
        messagingTemplate.convertAndSend("/topic/chat/" + room, updated);
    }

    /**
     * [NEW] Revoke/unsend a message (visible to everyone in the chat).
     * Frontend sends via WebSocket: { messageId, chatId }
     * Backend broadcasts updated message with messageStatus = 'REVOKED' to: /topic/chat/{chatId}
     */
    @MessageMapping("/chat.revoke")
    public void revokeMessage(@Payload Map<String, String> payload, Principal user) {
        String chatId = chatRoomService.resolveRoom(payload.get("chatId"), user.getName()).getChatId();
        ChatMessage original = chatMessageService.requireMessage(payload.get("messageId"), chatId, user.getName());
        ChatRoomService.requireSameUser(user.getName(), original.getSenderId());
        ChatMessage revokedMessage = chatMessageService.revokeMessage(original.getId());
        if (revokedMessage == null) return;
        messagingTemplate.convertAndSend("/topic/chat/" + chatId, revokedMessage);
        Map<String, Object> update = new java.util.HashMap<>();
        update.put("eventType", "MESSAGE_UPDATE");
        update.put("id", revokedMessage.getId());
        update.put("chatId", chatId);
        update.put("senderId", revokedMessage.getSenderId());
        update.put("recipientId", revokedMessage.getRecipientId());
        update.put("timestamp", revokedMessage.getTimestamp());
        update.put("messageStatus", revokedMessage.getMessageStatus());
        ChatRoom room = chatRoomService.requireRoom(chatId, user.getName());
        List<String> members = room.isGroup() ? room.getMemberIds() : List.of(room.getSenderId(), room.getRecipientId());
        for (String member : members) sendRoomEvent("/topic/" + member, chatId, update);
    }

    @org.springframework.messaging.handler.annotation.MessageExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public void denySend(Principal user) {
        messagingTemplate.convertAndSend("/topic/" + user.getName(), Map.of("eventType", "FORBIDDEN"));
    }

    // 2. KHI NGƯỜI DÙNG KẾT NỐI (User Online)
    @MessageMapping("/user.addUser")
    public void addUser(Principal principal) {
        String userId = principal.getName();
        userStatusService.saveUserOnline(userId);
        publishPresence(userId, Map.of("status", "ONLINE", "userId", userId));
    }

    private void publishPresence(String userId, Map<String, Object> status) {
        for (ChatRoom room : chatRoomService.privateRoomsFor(userId)) {
            String peer = userId.equals(room.getSenderId()) ? room.getRecipientId() : room.getSenderId();
            sendRoomEvent("/topic/presence/" + peer, room.getChatId(), status);
        }
    }

    // --- CÁC PHẦN DƯỚI GIỮ NGUYÊN ---

    @MessageMapping("/status")
    public void processStatus(@Payload Map<String, String> payload, Principal user) {
        try {
            String senderId = payload.get("senderId");
            String recipientId = payload.get("recipientId");
            String statusStr = payload.get("status");
            MessageStatus status = MessageStatus.valueOf(statusStr);

            System.out.println("📡 [ChatController] WebSocket /status - Sender: " + senderId + 
                               ", Recipient: " + recipientId + ", Status: " + status);

            long updatedCount = chatMessageService.updateStatuses(senderId, recipientId, status, user.getName());
            
            System.out.println("✅ [ChatController] WebSocket updated " + updatedCount + " messages");

            // Notify the sender that their messages were seen
            messagingTemplate.convertAndSend("/topic/" + senderId, Map.of(
                    "type", "STATUS_UPDATE",
                    "contactId", recipientId,
                    "status", status
            ));
            
            System.out.println("📤 [ChatController] Sent STATUS_UPDATE to /topic/" + senderId);
        } catch (org.springframework.web.server.ResponseStatusException denied) {
            throw denied;
        } catch (Exception e) {
            System.err.println("❌ [ChatController] Error in processStatus: " + e.getMessage());
            e.printStackTrace();
        }
    }

    @PostMapping("/rooms/group")
    public ResponseEntity<ChatRoom> createGroup(@RequestBody Map<String, Object> payload, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String adminId) {
        String groupName = (String) payload.get("groupName");
        Object rawMemberIds = payload.get("memberIds");
        List<String> memberIds = new java.util.ArrayList<>();
        if (rawMemberIds instanceof List<?> list) {
            for (Object o : list) {
                if (o != null) memberIds.add(String.valueOf(o));
            }
        }
        
        ChatRoom groupRoom = chatRoomService.createGroupChat(adminId, groupName, memberIds);
        
        // [NEW] Send WebSocket event to all members so the group appears in their sidebar immediately
        Map<String, Object> roomAddedEvent = new java.util.HashMap<>();
        roomAddedEvent.put("type", "ROOM_ADDED");
        roomAddedEvent.put("room", groupRoom);
        
        // Notify all group members
        for (String memberId : groupRoom.getMemberIds()) {
            System.out.println("📢 [ChatController] Sending ROOM_ADDED event to user: " + memberId);
            sendRoomEvent("/topic/" + memberId, groupRoom.getChatId(), roomAddedEvent);
        }
        
        return ResponseEntity.ok(groupRoom);
    }

    @MessageMapping("/typing")
    public void processTyping(@Payload TypingMessage typingMessage, Principal user) {
        typingMessage.setSenderId(user.getName());
        ChatRoomService.requireUserId(typingMessage.getRecipientId());
        Optional<ChatRoom> groupRoom = chatRoomService.findByChatId(typingMessage.getRecipientId());
        if (groupRoom.isPresent() && groupRoom.get().isGroup()) {
            ChatRoom room = ChatRoomService.requireMember(groupRoom.get(), user.getName());
            for (String memberId : room.getMemberIds()) {
                if (!memberId.equals(typingMessage.getSenderId())) {
                    sendRoomEvent("/topic/" + memberId, room.getChatId(), typingMessage);
                }
            }
        } else {
            messagingTemplate.convertAndSend("/topic/" + typingMessage.getRecipientId(), typingMessage);
        }
    }

    @EventListener
    public void handleWebSocketDisconnectListener(SessionDisconnectEvent event) {
        String userId = event.getUser() == null ? null : event.getUser().getName();
        if (userId != null) {
            System.out.println("User Disconnected: " + userId);
            userStatusService.saveUserOffline(userId);
            publishPresence(userId,
                    Map.of("status", "OFFLINE", "userId", userId, "lastSeen", new java.util.Date()));
        }
    }

    @GetMapping("/rooms/status/{userId}")
    public ResponseEntity<UserStatus> getUserStatus(@PathVariable String userId, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String caller) {
        if (!caller.equals(userId)) chatRoomService.resolveRoom(userId, caller);
        return ResponseEntity.ok(userStatusService.getUserStatus(userId));
    }

    @GetMapping("/messages/{senderId}/{recipientId}")
    public ResponseEntity<List<ChatMessage>> findChatMessages(@PathVariable String senderId,
                                                              @PathVariable String recipientId,
                                                              @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String callerId) {
        return ResponseEntity.ok(chatMessageService.findChatMessages(senderId, recipientId, callerId));
    }

    @GetMapping("/rooms/{userId}")
    public ResponseEntity<List<ChatRoom>> getChatRooms(@PathVariable String userId, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String caller) {
        ChatRoomService.requireSameUser(caller, userId);
        try {
            List<ChatRoom> rooms = chatRoomService.getChatRooms(userId);
            return ResponseEntity.ok(rooms);
        } catch (Exception e) {
            // [FIXED] Log error and return empty list instead of 500 error
            System.err.println("❌ [ChatController] Error loading rooms for user " + userId + ": " + e.getMessage());
            e.printStackTrace();
            
            // Return empty list with 200 status to prevent frontend crash
            return ResponseEntity.ok(new java.util.ArrayList<>());
        }
    }

    /**
     * [NEW] HTTP REST endpoint for marking messages as read
     * More reliable than WebSocket-only approach
     * 
     * @param senderId - For 1-1 chat: partner's ID; For group: current user's ID
     * @param recipientId - For 1-1 chat: current user's ID; For group: group ID
     * @return Updated messages with SEEN status
     */
    @PostMapping("/messages/mark-read/{senderId}/{recipientId}")
    public ResponseEntity<Map<String, Object>> markMessagesAsRead(
            @PathVariable String senderId,
            @PathVariable String recipientId, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String caller) {
        try {
            System.out.println("📖 [ChatController] HTTP Mark as Read - Sender: " + senderId + ", Recipient: " + recipientId);
            
            // Update message statuses in database
            long updatedCount = chatMessageService.updateStatuses(
                    senderId, recipientId, MessageStatus.SEEN, caller);
            
            System.out.println("✅ [ChatController] Marked " + updatedCount + " messages as SEEN");
            
            // Send WebSocket notification to the message sender(s) so they see the read status
            // For 1-1 chat: notify the partner that their messages were read
            // For group chat: notify all group members (handled by updateStatuses logic)
            messagingTemplate.convertAndSend("/topic/" + senderId, Map.of(
                    "type", "STATUS_UPDATE",
                    "contactId", recipientId,
                    "status", MessageStatus.SEEN
            ));
            
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "updatedCount", updatedCount,
                    "message", "Messages marked as read successfully"
            ));
        } catch (org.springframework.web.server.ResponseStatusException denied) {
            throw denied;
        } catch (Exception e) {
            System.err.println("❌ [ChatController] Error marking messages as read: " + e.getMessage());
            e.printStackTrace();
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "Unable to complete the chat operation");
        }
    }

    /**
     * [NEW] Delete message for current user only (others can still see it).
     * Adds the user's ID to the message's deletedForUsers list.
     * Frontend sends: POST /messages/delete/{messageId}/{userId}
     */
    @PostMapping("/messages/delete/{messageId}/{userId}")
    public ResponseEntity<Map<String, Object>> deleteMessageForMe(
            @PathVariable String messageId,
            @PathVariable String userId, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String caller) {
        ChatRoomService.requireSameUser(caller, userId);
        chatMessageService.requireMessage(messageId, null, caller);
        try {
            System.out.println("🗑️ [ChatController] Delete for me - MessageId: " + messageId + ", UserId: " + userId);
            
            ChatMessage updatedMessage = chatMessageService.deleteMessageForUser(messageId, userId);
            
            if (updatedMessage == null) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "Message not found");
            }
            
            System.out.println("✅ [ChatController] Message deleted for user: " + userId);
            
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Message deleted for you successfully"
            ));
        } catch (org.springframework.web.server.ResponseStatusException status) {
            throw status;
        } catch (Exception e) {
            System.err.println("❌ [ChatController] Error deleting message for user: " + e.getMessage());
            e.printStackTrace();
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "Unable to complete the chat operation");
        }
    }

    @GetMapping("/messages/{chatId}/media")
    public ResponseEntity<List<ChatMessage>> getMediaMessages(@PathVariable String chatId,
            @RequestParam(defaultValue = "IMAGE,VIDEO") String types, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String caller) {
        List<MessageType> filters = Arrays.stream(types.split(",")).map(String::trim).map(MessageType::valueOf).toList();
        return ResponseEntity.ok(chatMessageService.findMediaByChat(chatId, filters, caller));
    }

    @GetMapping("/messages/{chatId}/search")
    public ResponseEntity<List<ChatMessage>> searchMessages(@PathVariable String chatId,
            @RequestParam String keyword, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String caller) {
        return ResponseEntity.ok(chatMessageService.searchMessagesInChat(chatId, keyword, caller));
    }

    @GetMapping("/messages/{chatId}/around/{messageId}")
    public ResponseEntity<List<ChatMessage>> getMessagesAround(@PathVariable String chatId,
            @PathVariable String messageId, @RequestParam(defaultValue = "20") int before,
            @RequestParam(defaultValue = "20") int after, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String caller) {
        return ResponseEntity.ok(chatMessageService.findMessagesAround(chatId, messageId, before, after, caller));
    }

    // =============================================
    // MUTE NOTIFICATIONS API
    // =============================================

    /**
     * Get mute status for a user in a room.
     */
    @GetMapping("/rooms/{roomId}/mute/{userId}")
    public ResponseEntity<Map<String, Object>> getMuteStatus(
            @PathVariable String roomId,
            @PathVariable String userId, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String caller) {
        ChatRoomService.requireSameUser(caller, userId);
        chatRoomService.resolveRoom(roomId, caller);
        try {
            boolean muted = chatRoomService.isMuted(roomId, userId);
            return ResponseEntity.ok(Map.of("muted", muted));
        } catch (Exception e) {
            return ResponseEntity.ok(Map.of("muted", false));
        }
    }

    /**
     * Toggle mute status for a user in a room.
     */
    @PutMapping("/rooms/{roomId}/mute")
    public ResponseEntity<Map<String, Object>> toggleMute(
            @PathVariable String roomId,
            @RequestBody Map<String, String> body, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String caller) {
        ChatRoomService.requireSameUser(caller, body.get("userId"));
        chatRoomService.resolveRoom(roomId, caller);
        try {
            String userId = body.get("userId");
            if (userId == null || userId.isBlank()) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "userId is required");
            }

            boolean newMuteState = chatRoomService.toggleMute(roomId, userId);
            
            System.out.println("🔔 [ChatController] Mute toggled for user " + userId + 
                              " in room " + roomId + ": " + (newMuteState ? "MUTED" : "UNMUTED"));
            
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "muted", newMuteState
            ));
        } catch (Exception e) {
            System.err.println("❌ [ChatController] Error toggling mute: " + e.getMessage());
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "Unable to complete the chat operation");
        }
    }

    // =============================================
    // GROUP MEMBERS API
    // =============================================

    /**
     * Get group members with their user info.
     * @param groupId - The group chatId
     */
    @GetMapping("/rooms/group/{groupId}/members")
    public ResponseEntity<List<Map<String, Object>>> getGroupMembers(@PathVariable String groupId, @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String caller) {
        chatRoomService.requireRoom(groupId, caller);
        try {
            System.out.println("👥 [ChatController] Getting members for group: " + groupId);
            
            List<Map<String, Object>> members = chatRoomService.getGroupMembersWithInfo(groupId);
            
            System.out.println("✅ [ChatController] Found " + members.size() + " group members");
            return ResponseEntity.ok(members);
        } catch (Exception e) {
            System.err.println("❌ [ChatController] Error getting group members: " + e.getMessage());
            e.printStackTrace();
            return ResponseEntity.ok(new java.util.ArrayList<>());
        }
    }

    // =============================================
    // GROUP ROLE MANAGEMENT APIs
    // =============================================

    /**
     * API 1: Promote/Demote Admin
     * PUT /api/rooms/{id}/role
     * Body: { targetUserId: string, action: 'PROMOTE' | 'DEMOTE' }
     * Permission: Only OWNER can perform this.
     */
    @PutMapping("/rooms/{id}/role")
    public ResponseEntity<Map<String, Object>> updateRole(
            @PathVariable("id") String roomId,
            @RequestBody RoleActionRequest request,
            @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String currentUserId) {
        chatRoomService.requireRoom(roomId, currentUserId);
        try {
            if (currentUserId == null || currentUserId.isBlank()) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "User ID is required in X-User-Id header");
            }

            System.out.println("👑 [ChatController] Role update request - Room: " + roomId + 
                             ", User: " + currentUserId + ", Target: " + request.getTargetUserId() + 
                             ", Action: " + request.getAction());

            ChatRoom updatedRoom = chatRoomService.promoteOrDemoteAdmin(
                    roomId, currentUserId, request.getTargetUserId(), request.getAction());

            // Broadcast WebSocket event
            broadcastRoomUpdate(roomId, updatedRoom);

            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Role updated successfully",
                    "room", updatedRoom
            ));
        } catch (org.springframework.web.server.ResponseStatusException e) {
            throw e;
        } catch (RuntimeException e) {
            System.err.println("❌ [ChatController] Error updating role: " + e.getMessage());
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (Exception e) {
            System.err.println("❌ [ChatController] Unexpected error: " + e.getMessage());
            e.printStackTrace();
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "Unable to complete the chat operation");
        }
    }

    /**
     * API 2: Kick Member
     * PUT /api/rooms/{id}/kick
     * Body: { targetUserId: string }
     * Permission: OWNER can kick ADMIN and MEMBER. ADMIN can kick MEMBER only.
     */
    @PutMapping("/rooms/{id}/kick")
    public ResponseEntity<Map<String, Object>> kickMember(
            @PathVariable("id") String roomId,
            @RequestBody KickMemberRequest request,
            @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String currentUserId) {
        chatRoomService.requireRoom(roomId, currentUserId);
        try {
            if (currentUserId == null || currentUserId.isBlank()) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "User ID is required in X-User-Id header");
            }

            System.out.println("👢 [ChatController] Kick request - Room: " + roomId + 
                             ", User: " + currentUserId + ", Target: " + request.getTargetUserId());

            Map<String, Object> kickResult = chatRoomService.kickMember(
                    roomId, currentUserId, request.getTargetUserId());

            ChatRoom updatedRoom = (ChatRoom) kickResult.get("room");
            ChatMessage personalMessage = (ChatMessage) kickResult.get("personalMessage");
            ChatMessage publicMessage = (ChatMessage) kickResult.get("publicMessage");

            // Broadcast WebSocket event
            Map<String, Object> kickEvent = new java.util.HashMap<>();
            kickEvent.put("type", "MEMBER_REMOVED");
            kickEvent.put("roomId", roomId);
            kickEvent.put("kickedUserId", request.getTargetUserId());
            kickEvent.put("room", updatedRoom);

            // [FIX] Send personal message ONLY to the kicked user
            if (personalMessage != null) {
                messagingTemplate.convertAndSend("/topic/" + request.getTargetUserId(), personalMessage);
                System.out.println("📢 [ChatController] Sent personal message to kicked user: " + request.getTargetUserId());
            }

            // [FIX] Send public message to remaining group members
            if (publicMessage != null) {
                // Send to chat topic so it appears in chat window for remaining members
                messagingTemplate.convertAndSend("/topic/chat/" + roomId, publicMessage);
                System.out.println("📢 [ChatController] Sent public message to group chat topic");
            }

            // Broadcast to room topic
            messagingTemplate.convertAndSend("/topic/chat-room/" + roomId + "/updated", kickEvent);

            // Notify all remaining members via their personal topics
            if (updatedRoom.getMemberIds() != null) {
                for (String memberId : updatedRoom.getMemberIds()) {
                    sendRoomEvent("/topic/" + memberId, roomId, kickEvent);
                }
            }

            // Notify the kicked user (even if they're no longer in memberIds)
            messagingTemplate.convertAndSend("/topic/" + request.getTargetUserId(), Map.of(
                    "type", "MEMBER_REMOVED", "roomId", roomId, "kickedUserId", request.getTargetUserId()));

            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Member kicked successfully",
                    "room", updatedRoom,
                    "personalMessage", personalMessage != null ? personalMessage : Map.of(),
                    "publicMessage", publicMessage != null ? publicMessage : Map.of()
            ));
        } catch (org.springframework.web.server.ResponseStatusException e) {
            throw e;
        } catch (RuntimeException e) {
            System.err.println("❌ [ChatController] Error kicking member: " + e.getMessage());
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (Exception e) {
            System.err.println("❌ [ChatController] Unexpected error: " + e.getMessage());
            e.printStackTrace();
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "Unable to complete the chat operation");
        }
    }

    /**
     * API 3: Leave Group
     * PUT /api/rooms/{id}/leave
     * Constraint: OWNER cannot leave. They must delete the group or transfer ownership first.
     */
    @PutMapping("/rooms/{id}/leave")
    public ResponseEntity<Map<String, Object>> leaveGroup(
            @PathVariable("id") String roomId,
            @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String userId) {
        chatRoomService.requireRoom(roomId, userId);
        try {
            if (userId == null || userId.isBlank()) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "User ID is required in X-User-Id header");
            }

            System.out.println("🚪 [ChatController] Leave request - Room: " + roomId + ", User: " + userId);

            @SuppressWarnings("unchecked")
            Map<String, Object> result = chatRoomService.leaveGroup(roomId, userId);
            ChatRoom updatedRoom = (ChatRoom) result.get("room");
            ChatMessage systemMessage = (ChatMessage) result.get("systemMessage");
            String leavingUserId = (String) result.get("leavingUserId");

            // [FIX] Send system message to group chat topic so it appears immediately in chat window
            if (systemMessage != null) {
                messagingTemplate.convertAndSend("/topic/chat/" + roomId, systemMessage);
                System.out.println("📢 [ChatController] Sent system message to group chat topic for leave");
            }

            // Broadcast WebSocket event with member count update
            Map<String, Object> leaveEvent = new java.util.HashMap<>();
            leaveEvent.put("type", "MEMBER_LEFT");
            leaveEvent.put("roomId", roomId);
            leaveEvent.put("room", updatedRoom);
            leaveEvent.put("leavingUserId", leavingUserId);

            // Broadcast to room topic
            messagingTemplate.convertAndSend("/topic/chat-room/" + roomId + "/updated", leaveEvent);

            // Notify remaining members via their personal topics
            if (updatedRoom.getMemberIds() != null) {
                for (String memberId : updatedRoom.getMemberIds()) {
                    sendRoomEvent("/topic/" + memberId, roomId, leaveEvent);
                }
            }

            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Left group successfully",
                    "room", updatedRoom,
                    "systemMessage", systemMessage != null ? systemMessage : Map.of()
            ));
        } catch (org.springframework.web.server.ResponseStatusException e) {
            throw e;
        } catch (RuntimeException e) {
            System.err.println("❌ [ChatController] Error leaving group: " + e.getMessage());
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (Exception e) {
            System.err.println("❌ [ChatController] Unexpected error: " + e.getMessage());
            e.printStackTrace();
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "Unable to complete the chat operation");
        }
    }

    /**
     * API 4: Delete Group
     * DELETE /api/rooms/{id}
     * Permission: Only OWNER can delete.
     */
    @DeleteMapping("/rooms/{id}")
    public ResponseEntity<Map<String, Object>> deleteGroup(
            @PathVariable("id") String roomId,
            @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String userId) {
        chatRoomService.requireRoom(roomId, userId);
        try {
            if (userId == null || userId.isBlank()) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "User ID is required in X-User-Id header");
            }

            System.out.println("🗑️ [ChatController] Delete group request - Room: " + roomId + ", User: " + userId);

            chatRoomService.deleteGroup(roomId, userId);

            // Broadcast WebSocket event to notify all members
            Map<String, Object> deleteEvent = new java.util.HashMap<>();
            deleteEvent.put("eventType", "ROOM_DELETED");
            deleteEvent.put("roomId", roomId);
            
            // Get room members before deletion (we need to do this before deleteGroup)
            Optional<ChatRoom> roomOpt = chatRoomService.findByChatId(roomId);
            if (roomOpt.isPresent()) {
                ChatRoom room = roomOpt.get();
                if (room.getMemberIds() != null) {
                    for (String memberId : room.getMemberIds()) {
                        messagingTemplate.convertAndSend("/topic/" + memberId, deleteEvent);
                    }
                }
            }

            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Group deleted successfully"
            ));
        } catch (org.springframework.web.server.ResponseStatusException e) {
            throw e;
        } catch (RuntimeException e) {
            System.err.println("❌ [ChatController] Error deleting group: " + e.getMessage());
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (Exception e) {
            System.err.println("❌ [ChatController] Unexpected error: " + e.getMessage());
            e.printStackTrace();
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "Unable to complete the chat operation");
        }
    }

    /**
     * API 5: Add Members to Group
     * PUT /api/rooms/{id}/add
     * Body: { userIds: string[] }
     * Permission: Only OWNER or ADMIN can add members.
     */
    @PutMapping("/rooms/{id}/add")
    public ResponseEntity<Map<String, Object>> addMembers(
            @PathVariable("id") String roomId,
            @RequestBody AddMembersRequest request,
            @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String currentUserId) {
        chatRoomService.requireRoom(roomId, currentUserId);
        try {
            if (currentUserId == null || currentUserId.isBlank()) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "User ID is required in X-User-Id header");
            }

            if (request.getUserIds() == null || request.getUserIds().isEmpty()) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "User IDs are required");
            }

            System.out.println("➕ [ChatController] Add members request - Room: " + roomId + 
                             ", User: " + currentUserId + ", New Members: " + request.getUserIds());

            Map<String, Object> result = chatRoomService.addMembers(
                    roomId, currentUserId, request.getUserIds());

            ChatRoom updatedRoom = (ChatRoom) result.get("room");
            ChatMessage systemMessage = (ChatMessage) result.get("systemMessage");
            @SuppressWarnings("unchecked")
            List<String> addedUserIds = (List<String>) result.get("addedUserIds");

            // [FIX] Send system message to group chat topic so it appears immediately in chat window
            if (systemMessage != null) {
                messagingTemplate.convertAndSend("/topic/chat/" + roomId, systemMessage);
                System.out.println("📢 [ChatController] Sent system message to group chat topic");
            }

            // Broadcast WebSocket event
            Map<String, Object> addEvent = new java.util.HashMap<>();
            addEvent.put("type", "MEMBERS_ADDED");
            addEvent.put("roomId", roomId);
            addEvent.put("room", updatedRoom);
            addEvent.put("addedUserIds", addedUserIds);

            // Broadcast to room topic
            messagingTemplate.convertAndSend("/topic/chat-room/" + roomId + "/updated", addEvent);

            // Notify existing members (exclude newly added members to avoid duplicate events)
            if (updatedRoom.getMemberIds() != null) {
                for (String memberId : updatedRoom.getMemberIds()) {
                    if (!addedUserIds.contains(memberId)) {
                        sendRoomEvent("/topic/" + memberId, roomId, addEvent);
                    }
                }
            }
            
            // Also notify new members specifically so the group appears in their sidebar
            for (String newUserId : addedUserIds) {
                Map<String, Object> newMemberEvent = new java.util.HashMap<>();
                newMemberEvent.put("type", "ROOM_ADDED");
                newMemberEvent.put("room", updatedRoom);
                sendRoomEvent("/topic/" + newUserId, roomId, newMemberEvent);
            }

            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Members added successfully",
                    "room", updatedRoom,
                    "systemMessage", systemMessage != null ? systemMessage : Map.of(),
                    "addedUserIds", addedUserIds
            ));
        } catch (org.springframework.web.server.ResponseStatusException e) {
            throw e;
        } catch (RuntimeException e) {
            System.err.println("❌ [ChatController] Error adding members: " + e.getMessage());
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (Exception e) {
            System.err.println("❌ [ChatController] Unexpected error: " + e.getMessage());
            e.printStackTrace();
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "Unable to complete the chat operation");
        }
    }

    /**
     * [NEW] Get message read receipts (who has seen this message)
     * Returns list of user IDs who have marked the message as seen
     * Used for showing avatars like Messenger in group chats
     */
    @GetMapping("/messages/{messageId}/read-receipts")
    public ResponseEntity<?> getMessageReadReceipts(
            @PathVariable String messageId,
            @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestHeader("X-User-Id") String requestUserId) {

        try {
            ChatMessage message = chatMessageService.requireMessage(messageId, null, requestUserId);

            // Get read receipts
            List<String> readBy = message.getReadBy();
            if (readBy == null) {
                readBy = new java.util.ArrayList<>();
            }

            return ResponseEntity.ok(Map.of(
                    "messageId", messageId,
                    "readBy", readBy,
                    "readCount", readBy.size()
            ));
        } catch (org.springframework.web.server.ResponseStatusException denied) {
            throw denied;
        } catch (Exception e) {
            System.err.println("❌ [ChatController] Error getting read receipts: " + e.getMessage());
            e.printStackTrace();
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Internal server error"));
        }
    }

    /**
     * Helper method to broadcast room update via WebSocket
     */
    private void broadcastRoomUpdate(String roomId, ChatRoom room) {
        try {
            // Broadcast to room-specific topic
            messagingTemplate.convertAndSend("/topic/chat-room/" + roomId + "/updated", room);
            
            // Also notify all members via their personal topics
            Map<String, Object> updateEvent = new java.util.HashMap<>();
            updateEvent.put("eventType", "ROOM_UPDATED");
            updateEvent.put("roomId", roomId);
            updateEvent.put("room", room);
            
            if (room.getMemberIds() != null) {
                for (String memberId : room.getMemberIds()) {
                    sendRoomEvent("/topic/" + memberId, roomId, updateEvent);
                }
            }
            
            System.out.println("📢 [ChatController] Broadcasted room update for: " + roomId);
        } catch (Exception e) {
            System.err.println("❌ [ChatController] Failed to broadcast room update: " + e.getMessage());
        }
    }
}
