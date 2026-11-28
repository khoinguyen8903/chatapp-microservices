package com.chatapp.chat_service.service;

import com.chatapp.chat_service.client.UserClient;
import com.chatapp.chat_service.dto.UserDTO;
import com.chatapp.chat_service.enums.MessageStatus;
import com.chatapp.chat_service.enums.MessageType;
import com.chatapp.chat_service.model.ChatMessage;
import com.chatapp.chat_service.model.ChatRoom;
import com.chatapp.chat_service.repository.ChatMessageRepository;
import com.chatapp.chat_service.repository.ChatRoomRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

@Service
public class ChatRoomService {

    @Autowired private ChatRoomRepository chatRoomRepository;
    @Autowired private ChatMessageRepository chatMessageRepository;
    @Autowired private UserClient userClient;

    @Autowired private MongoTemplate mongo;

    public static void requireSameUser(String caller, String userId) {
        if (caller == null || !caller.equals(userId)) throw forbidden();
    }

    public static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    public static boolean isMember(ChatRoom room, String userId) {
        if (userId == null) return false;
        if (!room.isGroup() && room.getSenderId() != null && room.getRecipientId() != null) {
            return userId.equals(room.getSenderId()) || userId.equals(room.getRecipientId());
        }
        return room.getMemberIds() != null && room.getMemberIds().contains(userId);
    }

    public static ChatRoom requireMember(ChatRoom room, String userId) {
        if (!isMember(room, userId)) throw forbidden();
        return room;
    }

    public ChatRoom requireRoom(String chatId, String caller) {
        return requireMember(findByChatId(chatId).orElseThrow(ChatRoomService::forbidden), caller);
    }

    // Angular supplies either the stored chatId or the other user's ID.
    public ChatRoom resolveRoom(String roomOrPeer, String caller) {
        return findByChatId(roomOrPeer).map(room -> requireMember(room, caller))
                .orElseGet(() -> requireRoom(privateChatId(caller, roomOrPeer), caller));
    }

    public List<ChatRoom> privateRoomsFor(String userId) {
        return chatRoomRepository.findRoomsForUser(userId).stream()
                .filter(room -> !room.isGroup() && isMember(room, userId)).toList();
    }

    static String privateChatId(String first, String second) {
        return first.compareTo(second) <= 0 ? first + "_" + second : second + "_" + first;
    }

    private String requirePrivatePair(ChatRoom room, String first, String second) {
        if (room.isGroup() || !isMember(room, first) || !isMember(room, second)) throw forbidden();
        return room.getChatId();
    }

    public static void requireUserId(String id) {
        if (id == null || !id.matches("[a-zA-Z0-9-]+")) throw forbidden();
    }

    /**
     * 1. Lấy hoặc Tạo ChatId cho chat 1-1
     * Đảm bảo chỉ có DUY NHẤT 1 bản ghi cho mỗi cặp người dùng nhờ logic sắp xếp ID
     */
    public Optional<String> getChatRoomId(String senderId, String recipientId, boolean createIfNotExist) {
        // [QUAN TRỌNG] Sắp xếp ID để chatId luôn nhất quán (Vd: id1 < id2 thì id1_id2)
        requireUserId(senderId);
        requireUserId(recipientId);
        String chatId = privateChatId(senderId, recipientId);

        return chatRoomRepository.findByChatId(chatId)
                .map(room -> requirePrivatePair(room, senderId, recipientId))
                .or(() -> {
                    if (!createIfNotExist) return Optional.empty();

                    ChatRoom newRoom = ChatRoom.builder()
                            .id(chatId)
                            .chatId(chatId)
                            .senderId(senderId)     // Người khởi tạo
                            .recipientId(recipientId) // Người nhận
                            .memberIds(Arrays.asList(senderId, recipientId))
                            .isGroup(false)
                            .build();

                    try {
                        // Lưu duy nhất 1 bản ghi. Unique Index trên DB sẽ bảo vệ nếu có race condition
                        chatRoomRepository.insert(newRoom);
                        System.out.println("✅ [ChatRoomService] Created unique 1-1 room: " + chatId);
                        return Optional.of(chatId);
                    } catch (Exception e) {

                        return Optional.of(requirePrivatePair(requireRoom(chatId, senderId), senderId, recipientId));
                    }
                });
    }

    /**
     * 2. Tạo phòng Chat Nhóm
     */
    public ChatRoom createGroupChat(String adminId, String groupName, List<String> memberIds) {
        String chatId = UUID.randomUUID().toString();

        memberIds.forEach(ChatRoomService::requireUserId);
        if (!memberIds.contains(adminId)) {
            memberIds = new ArrayList<>(memberIds);
            memberIds.add(adminId);
        }

        ChatRoom groupRoom = ChatRoom.builder()
                .chatId(chatId)
                .adminId(adminId)
                .ownerId(adminId)
                .groupName(groupName)
                .isGroup(true)
                .memberIds(memberIds)
                .adminIds(new ArrayList<>())  // [NEW] Initialize empty admin list
                .build();

        return chatRoomRepository.save(groupRoom);
    }

    /**
     * 3. Lấy tất cả danh sách phòng của User (Cả 1-1 và Group)
     */
    public List<ChatRoom> getChatRooms(String userId) {
        // Tìm tất cả các phòng mà danh sách memberIds có chứa userId này
        List<ChatRoom> allRooms = new ArrayList<>(chatRoomRepository.findRoomsForUser(userId).stream()
                .filter(room -> isMember(room, userId)).toList());

        // Tính toán số tin nhắn chưa đọc cho từng phòng
        for (ChatRoom room : allRooms) {
            int unread = calculateUnreadCount(room.getChatId(), userId);
            room.setUnreadCount(unread);
        }

        // Sắp xếp theo thời gian tin nhắn mới nhất (nếu có)
        allRooms.sort((a, b) -> {
            if (a.getLastMessageTimestamp() == null || b.getLastMessageTimestamp() == null) return 0;
            return b.getLastMessageTimestamp().compareTo(a.getLastMessageTimestamp());
        });

        return allRooms;
    }

    /**
     * 4. Tính số tin nhắn chưa đọc
     * [FIXED] Use precise queries that only count SENT or DELIVERED messages
     * This prevents counting old messages with null status or other unexpected statuses
     * CRITICAL FIX: For private chats, now ensures senderId != recipientId to avoid counting own messages
     */
    private int calculateUnreadCount(String chatId, String userId) {
        // Check if this is a group chat or 1-1 chat
        Optional<ChatRoom> roomOpt = chatRoomRepository.findByChatId(chatId);
        
        if (roomOpt.isEmpty()) {
            System.out.println("⚠️ [ChatRoomService] calculateUnreadCount - ChatId not found: " + chatId);
            return 0;
        }
        
        ChatRoom room = roomOpt.get();
        long count;
        
        if (room.isGroup()) {
            // For GROUP chat: Count messages NOT sent by userId with status = SENT or DELIVERED
            count = chatMessageRepository.countUnreadMessagesInGroup(chatId, userId);
            System.out.println("📊 [ChatRoomService] GROUP " + chatId + " - User " + userId + 
                               " has " + count + " unread messages (SENT/DELIVERED, NOT from self)");
        } else {
            // For 1-1 chat: Count messages where recipientId == userId AND senderId != userId 
            // with status = SENT or DELIVERED
            count = chatMessageRepository.countUnreadMessagesForRecipient(chatId, userId);
            System.out.println("💬 [ChatRoomService] PRIVATE Chat " + chatId + " - User " + userId + 
                               " has " + count + " unread messages (SENT/DELIVERED, TO user, NOT FROM user)");
        }
        
        return (int) count;
    }

    /**
     * 5. Tìm phòng theo ChatId
     */
    public Optional<ChatRoom> findByChatId(String chatId) {
        // Bây giờ chỉ có 1 bản ghi duy nhất cho mỗi chatId
        return chatRoomRepository.findByChatId(chatId);
    }

    /**
     * 6. Cập nhật tin nhắn cuối cùng (Dùng cho cả 1-1 và Group)
     */
    public void updateChatRoomLastMessage(String chatId, String lastMessage, Date timestamp) {
        mongo.updateFirst(Query.query(Criteria.where("chatId").is(chatId)),
                new Update().set("lastMessage", lastMessage).set("lastMessageTimestamp", timestamp), ChatRoom.class);
    }

    // =============================================
    // MUTE NOTIFICATIONS METHODS
    // =============================================

    /**
     * Check if notifications are muted for a user in a room.
     * Works for both group chats (by chatId) and private chats (by partnerId).
     */
    public boolean isMuted(String roomIdOrPartnerId, String userId) {
        // First try to find by exact chatId (works for group chats)
        Optional<ChatRoom> roomOpt = chatRoomRepository.findByChatId(roomIdOrPartnerId);
        
        if (roomOpt.isEmpty()) {
            // For private chats, roomIdOrPartnerId might be the partner's ID
            // Try to find the room by looking for a private chat between these users
            List<ChatRoom> rooms = chatRoomRepository.findRoomsForUser(userId);
            roomOpt = rooms.stream()
                    .filter(r -> !r.isGroup())
                    .filter(r -> r.getMemberIds() != null && r.getMemberIds().contains(roomIdOrPartnerId))
                    .findFirst();
        }
        
        if (roomOpt.isEmpty()) {
            return false;
        }
        
        ChatRoom room = roomOpt.get();
        if (room.getMuteSettings() == null) {
            return false;
        }
        
        return room.getMuteSettings().getOrDefault(userId, false);
    }

    /**
     * Toggle mute status for a user in a room.
     * Returns the new mute state (true = muted, false = unmuted).
     */
    public boolean toggleMute(String roomIdOrPartnerId, String userId) {
        // First try to find by exact chatId (works for group chats)
        Optional<ChatRoom> roomOpt = chatRoomRepository.findByChatId(roomIdOrPartnerId);
        
        if (roomOpt.isEmpty()) {
            // For private chats, roomIdOrPartnerId might be the partner's ID
            List<ChatRoom> rooms = chatRoomRepository.findRoomsForUser(userId);
            roomOpt = rooms.stream()
                    .filter(r -> !r.isGroup())
                    .filter(r -> r.getMemberIds() != null && r.getMemberIds().contains(roomIdOrPartnerId))
                    .findFirst();
        }
        
        if (roomOpt.isEmpty()) {
            throw new RuntimeException("Room not found: " + roomIdOrPartnerId);
        }
        
        ChatRoom room = roomOpt.get();
        
        if (room.getMuteSettings() == null) {
            room.setMuteSettings(new HashMap<>());
        }
        
        // Toggle the current state
        boolean currentState = room.getMuteSettings().getOrDefault(userId, false);
        boolean newState = !currentState;
        
        mongo.updateFirst(Query.query(Criteria.where("chatId").is(room.getChatId())),
                new Update().set("muteSettings." + userId, newState), ChatRoom.class);
        
        System.out.println("🔔 [ChatRoomService] Mute toggled for user " + userId + 
                          " in room " + room.getChatId() + ": " + (newState ? "MUTED" : "UNMUTED"));
        
        return newState;
    }

    /**
     * Check if notifications should be suppressed for a recipient.
     * Used by NotificationService before sending push notifications.
     */
    public boolean shouldSuppressNotification(String chatId, String recipientId) {
        Optional<ChatRoom> roomOpt = chatRoomRepository.findByChatId(chatId);
        
        if (roomOpt.isEmpty()) {
            return false;
        }
        
        ChatRoom room = roomOpt.get();
        if (room.getMuteSettings() == null) {
            return false;
        }
        
        boolean muted = room.getMuteSettings().getOrDefault(recipientId, false);
        
        if (muted) {
            System.out.println("🔕 [ChatRoomService] Suppressing notification for muted user: " + recipientId);
        }
        
        return muted;
    }

    // =============================================
    // GROUP MEMBERS METHODS
    // =============================================

    /**
     * Get group members with their user information (username, avatarUrl).
     * Fetches user details from auth-service via Feign client.
     */
    public List<Map<String, Object>> getGroupMembersWithInfo(String groupId) {
        List<Map<String, Object>> members = new ArrayList<>();
        
        Optional<ChatRoom> roomOpt = chatRoomRepository.findByChatId(groupId);
        
        if (roomOpt.isEmpty()) {
            System.out.println("⚠️ [ChatRoomService] Group not found: " + groupId);
            return members;
        }
        
        ChatRoom room = roomOpt.get();
        
        if (!room.isGroup()) {
            System.out.println("⚠️ [ChatRoomService] Room is not a group: " + groupId);
            return members;
        }
        
        List<String> memberIds = room.getMemberIds();
        if (memberIds == null || memberIds.isEmpty()) {
            System.out.println("⚠️ [ChatRoomService] Group has no members: " + groupId);
            return members;
        }
        
        System.out.println("👥 [ChatRoomService] Fetching info for " + memberIds.size() + " members");
        
        for (String memberId : memberIds) {
            try {
                UserDTO user = userClient.getUserById(memberId);
                
                Map<String, Object> memberInfo = new HashMap<>();
                memberInfo.put("id", memberId);
                memberInfo.put("username", user != null ? user.getUsername() : "Unknown");
                memberInfo.put("fullName", user != null ? user.getFullName() : null);
                memberInfo.put("avatarUrl", user != null ? user.getAvatarUrl() : null);
                
                members.add(memberInfo);
                
                System.out.println("  ✅ Loaded member: " + (user != null ? user.getUsername() : memberId));
            } catch (Exception e) {
                // If user service is unavailable, add minimal info
                System.err.println("  ❌ Error fetching user " + memberId + ": " + e.getMessage());
                
                Map<String, Object> memberInfo = new HashMap<>();
                memberInfo.put("id", memberId);
                memberInfo.put("username", "User " + memberId.substring(0, Math.min(8, memberId.length())));
                memberInfo.put("fullName", null);
                memberInfo.put("avatarUrl", null);
                
                members.add(memberInfo);
            }
        }
        
        return members;
    }

    // =============================================
    // ROLE MANAGEMENT METHODS
    // =============================================

    /**
     * Get user's role in a group room.
     * Returns: 'OWNER', 'ADMIN', or 'MEMBER'
     */
    private String getRole(ChatRoom room, String userId) {
        requireMember(room, userId);
        // Check if user is owner
        String ownerId = room.getOwnerId() != null ? room.getOwnerId() : room.getAdminId(); // Fallback to adminId for backward compatibility
        if (ownerId != null && ownerId.equals(userId)) {
            return "OWNER";
        }
        
        // Check if user is admin
        if (room.getAdminIds() != null && room.getAdminIds().contains(userId)) {
            return "ADMIN";
        }
        
        // Default to member
        return "MEMBER";
    }

    /**
     * Promote or demote a user to/from admin role.
     * Only OWNER can perform this action.
     */
    public ChatRoom promoteOrDemoteAdmin(String roomId, String currentUserId, String targetUserId, String action) {
        Optional<ChatRoom> roomOpt = chatRoomRepository.findByChatId(roomId);
        
        if (roomOpt.isEmpty()) {
            throw new RuntimeException("Room not found: " + roomId);
        }
        
        ChatRoom room = roomOpt.get();
        
        if (!room.isGroup()) {
            throw new RuntimeException("Room is not a group: " + roomId);
        }
        
        // Check permission: Only OWNER can promote/demote
        String currentRole = getRole(room, currentUserId);
        if (!"OWNER".equals(currentRole)) {
            throw forbidden();
        }
        
        // Ensure target user is a member
        if (room.getMemberIds() == null || !room.getMemberIds().contains(targetUserId)) {
            throw new RuntimeException("Target user is not a member of this group");
        }
        
        // Cannot promote/demote owner
        String ownerId = room.getOwnerId() != null ? room.getOwnerId() : room.getAdminId();
        if (ownerId != null && ownerId.equals(targetUserId)) {
            throw new RuntimeException("Cannot promote/demote the owner");
        }
        
        if (!"PROMOTE".equals(action) && !"DEMOTE".equals(action)) {
            throw new IllegalArgumentException("Invalid role action");
        }
        Update update = "PROMOTE".equals(action) ? new Update().addToSet("adminIds", targetUserId)
                : new Update().pull("adminIds", targetUserId);
        return changeMembers(room, update);
    }

    /**
     * Kick a member from the group.
     * Permission matrix:
     * - OWNER: Can kick ADMIN and MEMBER
     * - ADMIN: Can kick MEMBER only
     * - MEMBER: Cannot kick anyone
     * 
     * Creates a system message before removing the user.
     * Returns a Map with the updated room and system message.
     */
    public Map<String, Object> kickMember(String roomId, String currentUserId, String targetUserId) {
        Optional<ChatRoom> roomOpt = chatRoomRepository.findByChatId(roomId);
        
        if (roomOpt.isEmpty()) {
            throw new RuntimeException("Room not found: " + roomId);
        }
        
        ChatRoom room = roomOpt.get();
        
        if (!room.isGroup()) {
            throw new RuntimeException("Room is not a group: " + roomId);
        }
        
        // Check permission
        String currentRole = getRole(room, currentUserId);
        String targetRole = getRole(room, targetUserId);
        
        if ("MEMBER".equals(currentRole)) {
            throw forbidden();
        }
        
        // Cannot kick owner
        String ownerId = room.getOwnerId() != null ? room.getOwnerId() : room.getAdminId();
        if (ownerId != null && ownerId.equals(targetUserId)) {
            throw forbidden();
        }
        
        // ADMIN can only kick MEMBER
        if ("ADMIN".equals(currentRole) && !"MEMBER".equals(targetRole)) {
            throw forbidden();
        }
        
        // [FIX] Create TWO separate system messages for different audiences:
        // 1. For the kicked user: "Bạn đã bị mời ra khỏi nhóm"
        // 2. For remaining members: "{username} đã bị mời ra khỏi nhóm"
        ChatMessage personalMessageForKickedUser = null;
        ChatMessage publicMessageForGroup = null;
        try {
            // Get the username of the kicked user for the public message
            String kickedUsername = targetUserId; // Fallback to ID if we can't get the username
            try {
                var userDTO = userClient.getUserById(targetUserId);
                if (userDTO != null && userDTO.getUsername() != null) {
                    kickedUsername = userDTO.getUsername();
                }
            } catch (Exception e) {
                System.err.println("⚠️ [ChatRoomService] Failed to fetch username for " + targetUserId + ": " + e.getMessage());
            }

            // Create personalized message for the kicked user
            String personalMessageContent = "Bạn đã bị mời ra khỏi nhóm";
            personalMessageForKickedUser = ChatMessage.builder()
                    .chatId(roomId)
                    .senderId("SYSTEM")
                    .recipientId(targetUserId) // Only for the kicked user
                    .content(personalMessageContent)
                    .type(MessageType.SYSTEM)
                    .status(MessageStatus.SEEN)
                    .timestamp(new Date())
                    .build();
            personalMessageForKickedUser = chatMessageRepository.save(personalMessageForKickedUser);
            System.out.println("📢 [ChatRoomService] Created personal message for kicked user: " + personalMessageContent);

            // Create public message for remaining members
            String publicMessageContent = kickedUsername + " đã bị mời ra khỏi nhóm";
            publicMessageForGroup = ChatMessage.builder()
                    .chatId(roomId)
                    .senderId("SYSTEM")
                    .recipientId(roomId) // For the group
                    .content(publicMessageContent)
                    .type(MessageType.SYSTEM)
                    .status(MessageStatus.SEEN)
                    .timestamp(new Date())
                    .build();
            publicMessageForGroup = chatMessageRepository.save(publicMessageForGroup);
            System.out.println("📢 [ChatRoomService] Created public message for group: " + publicMessageContent);
        } catch (Exception e) {
            System.err.println("⚠️ [ChatRoomService] Failed to create system messages: " + e.getMessage());
            // Continue with kick even if system messages fail
        }
        
        ChatRoom updatedRoom = changeMembers(room, new Update().pull("memberIds", targetUserId).pull("adminIds", targetUserId));
        System.out.println("✅ [ChatRoomService] Kicked user " + targetUserId + " from room " + roomId);

        // Return room and both system messages
        Map<String, Object> result = new HashMap<>();
        result.put("room", updatedRoom);
        result.put("personalMessage", personalMessageForKickedUser);
        result.put("publicMessage", publicMessageForGroup);
        return result;
    }

    /**
     * Leave the group.
     * Constraint: OWNER cannot leave. They must delete the group or transfer ownership first.
     * Creates a system message and returns a Map with updated room and system message.
     */
    public Map<String, Object> leaveGroup(String roomId, String userId) {
        Optional<ChatRoom> roomOpt = chatRoomRepository.findByChatId(roomId);

        if (roomOpt.isEmpty()) {
            throw new RuntimeException("Room not found: " + roomId);
        }

        ChatRoom room = roomOpt.get();

        if (!room.isGroup()) {
            throw new RuntimeException("Room is not a group: " + roomId);
        }

        // Check if user is owner
        String currentRole = getRole(room, userId);
        if ("OWNER".equals(currentRole)) {
            throw new RuntimeException("Owner cannot leave the group. Please delete the group or transfer ownership first.");
        }

        // Get username of the user leaving
        String leavingUsername = userId; // Fallback to ID if we can't get the username
        try {
            UserDTO user = userClient.getUserById(userId);
            if (user != null && user.getUsername() != null) {
                leavingUsername = user.getUsername();
            }
        } catch (Exception e) {
            System.err.println("⚠️ [ChatRoomService] Failed to fetch username for " + userId + ": " + e.getMessage());
        }

        // Create system message for the group
        ChatMessage systemMessage = null;
        try {
            String systemMessageContent = leavingUsername + " đã rời nhóm";

            systemMessage = ChatMessage.builder()
                    .chatId(roomId)
                    .senderId("SYSTEM")
                    .recipientId(roomId)
                    .content(systemMessageContent)
                    .type(MessageType.SYSTEM)
                    .status(MessageStatus.SEEN)
                    .timestamp(new Date())
                    .build();

            systemMessage = chatMessageRepository.save(systemMessage);
            System.out.println("📢 [ChatRoomService] Created system message for leave group: " + systemMessageContent);
        } catch (Exception e) {
            System.err.println("⚠️ [ChatRoomService] Failed to create system message: " + e.getMessage());
            // Continue even if system message fails
        }

        ChatRoom updatedRoom = changeMembers(room, new Update().pull("memberIds", userId).pull("adminIds", userId));
        System.out.println("✅ [ChatRoomService] User " + userId + " left room " + roomId);

        // Return result with system message
        Map<String, Object> result = new HashMap<>();
        result.put("room", updatedRoom);
        result.put("systemMessage", systemMessage);
        result.put("leavingUserId", userId);

        return result;
    }

    /**
     * Delete the group.
     * Only OWNER can delete.
     * This will hard delete the room and all associated messages.
     */
    public void deleteGroup(String roomId, String userId) {
        Optional<ChatRoom> roomOpt = chatRoomRepository.findByChatId(roomId);
        
        if (roomOpt.isEmpty()) {
            throw new RuntimeException("Room not found: " + roomId);
        }
        
        ChatRoom room = roomOpt.get();
        
        if (!room.isGroup()) {
            throw new RuntimeException("Room is not a group: " + roomId);
        }
        
        // Check permission: Only OWNER can delete
        String currentRole = getRole(room, userId);
        if (!"OWNER".equals(currentRole)) {
            throw forbidden();
        }
        
        // Delete all messages in this room
        chatMessageRepository.deleteByChatId(roomId);
        System.out.println("🗑️ [ChatRoomService] Deleted all messages for room " + roomId);
        
        // Delete the room
        chatRoomRepository.delete(room);
        System.out.println("🗑️ [ChatRoomService] Deleted group room " + roomId);
    }

    /**
     * Add members to a group.
     * Only OWNER or ADMIN can add members.
     * Creates a system message and returns the updated room with system message info.
     */
    public Map<String, Object> addMembers(String roomId, String currentUserId, List<String> newUserIds) {
        Optional<ChatRoom> roomOpt = chatRoomRepository.findByChatId(roomId);
        
        if (roomOpt.isEmpty()) {
            throw new RuntimeException("Room not found: " + roomId);
        }
        
        ChatRoom room = roomOpt.get();
        
        if (!room.isGroup()) {
            throw new RuntimeException("Room is not a group: " + roomId);
        }
        
        // Check permission: Only OWNER or ADMIN can add members
        String currentRole = getRole(room, currentUserId);
        if (!"OWNER".equals(currentRole) && !"ADMIN".equals(currentRole)) {
            throw forbidden();
        }
        
        // Filter out users who are already members
        List<String> existingMemberIds = room.getMemberIds() != null ? room.getMemberIds() : new ArrayList<>();
        newUserIds.forEach(ChatRoomService::requireUserId);
        List<String> usersToAdd = new ArrayList<>();
        for (String userId : newUserIds) {
            if (!existingMemberIds.contains(userId)) {
                usersToAdd.add(userId);
            }
        }
        
        if (usersToAdd.isEmpty()) {
            throw new RuntimeException("All users are already members of this group");
        }
        
        // Save updated room
        ChatRoom updatedRoom = changeMembers(room, new Update().addToSet("memberIds").each(usersToAdd.toArray()));
        
        // [NEW] Create system message
        ChatMessage systemMessage = null;
        try {
            // Get current user name
            String currentUserName = "Admin";
            try {
                UserDTO currentUser = userClient.getUserById(currentUserId);
                if (currentUser != null && currentUser.getUsername() != null) {
                    currentUserName = currentUser.getUsername();
                }
            } catch (Exception e) {
                System.err.println("⚠️ [ChatRoomService] Could not fetch current user name: " + e.getMessage());
            }
            
            // Get new member names
            List<String> newMemberNames = new ArrayList<>();
            for (String userId : usersToAdd) {
                try {
                    UserDTO user = userClient.getUserById(userId);
                    if (user != null && user.getUsername() != null) {
                        newMemberNames.add(user.getUsername());
                    } else {
                        newMemberNames.add("User " + userId.substring(0, Math.min(8, userId.length())));
                    }
                } catch (Exception e) {
                    newMemberNames.add("User " + userId.substring(0, Math.min(8, userId.length())));
                }
            }
            
            String membersList = String.join(", ", newMemberNames);
            String systemMessageContent = currentUserName + " đã thêm " + membersList + " vào nhóm";
            
            systemMessage = ChatMessage.builder()
                    .chatId(roomId)
                    .senderId("SYSTEM")
                    .recipientId(roomId)
                    .content(systemMessageContent)
                    .type(MessageType.SYSTEM)
                    .status(MessageStatus.SEEN)
                    .timestamp(new Date())
                    .build();
            
            systemMessage = chatMessageRepository.save(systemMessage);
            System.out.println("📢 [ChatRoomService] Created system message for add members: " + systemMessageContent);
        } catch (Exception e) {
            System.err.println("⚠️ [ChatRoomService] Failed to create system message: " + e.getMessage());
            // Continue even if system message fails
        }
        
        // Return result with system message
        Map<String, Object> result = new HashMap<>();
        result.put("room", updatedRoom);
        result.put("systemMessage", systemMessage);
        result.put("addedUserIds", usersToAdd);
        
        return result;
    }
    private ChatRoom changeMembers(ChatRoom room, Update update) {
        ChatRoom changed = mongo.findAndModify(Query.query(Criteria.where("chatId").is(room.getChatId())
                        .and("memberIds").is(room.getMemberIds()).and("adminIds").is(room.getAdminIds())), update,
                org.springframework.data.mongodb.core.FindAndModifyOptions.options().returnNew(true), ChatRoom.class);
        if (changed == null) throw forbidden();
        return changed;
    }
}
