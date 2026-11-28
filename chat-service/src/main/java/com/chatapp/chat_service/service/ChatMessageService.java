package com.chatapp.chat_service.service;

import com.chatapp.chat_service.client.NotificationClient;
import com.chatapp.chat_service.client.UserClient;
import com.chatapp.chat_service.dto.NotificationRequest;
import com.chatapp.chat_service.enums.MessageStatus;
import com.chatapp.chat_service.enums.MessageType;
import com.chatapp.chat_service.model.ChatMessage;
import com.chatapp.chat_service.model.ChatRoom;
import com.chatapp.chat_service.repository.ChatMessageRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

@Service
public class ChatMessageService {

    @Autowired private MongoTemplate mongo;
    @Autowired private ChatMessageRepository repository;
    @Autowired private ChatRoomService chatRoomService;
    @Autowired private NotificationClient notificationClient;
    @Autowired
    private UserClient userClient;

    @Autowired private com.chatapp.chat_service.client.MediaClient mediaClient;
    private static final List<MessageType> ATTACHMENTS = List.of(MessageType.FILE, MessageType.IMAGE,
            MessageType.VIDEO, MessageType.AUDIO);

    public boolean canDownload(String url, String uploader, String caller) {
        return repository.findByContentAndSenderIdAndTypeIn(url, uploader, ATTACHMENTS).stream()
                .filter(msg -> visible(msg, caller) && !"REVOKED".equals(msg.getMessageStatus()))
                .anyMatch(msg -> chatRoomService.findByChatId(msg.getChatId())
                        .filter(room -> ChatRoomService.isMember(room, caller)).isPresent());
    }

    public boolean referencedAttachment(String url) {
        return repository.existsByContentAndTypeIn(url, ATTACHMENTS);
    }

    public ChatMessage save(ChatMessage chatMessage, String senderName) {
        if (ATTACHMENTS.contains(chatMessage.getType())
                && !mediaClient.ownsChatUpload(chatMessage.getContent(), chatMessage.getSenderId())) {
            throw ChatRoomService.forbidden();
        }
        if (chatMessage.getReplyToId() != null) {
            requireMessage(chatMessage.getReplyToId(), chatMessage.getChatId(), chatMessage.getSenderId());
        }

        // 2. Lưu tin nhắn
        ChatMessage savedMessage = repository.save(chatMessage);

        // 3. [NEW] Update ChatRoom with last message preview
        updateChatRoomLastMessage(savedMessage);

        // 4. Gửi thông báo bất đồng bộ (Async)
        CompletableFuture.runAsync(() -> {
            try {
                handleNotification(savedMessage, senderName);
            } catch (Exception e) {
                System.err.println(">> Lỗi gửi thông báo: " + e.getMessage());
                e.printStackTrace();
            }
        });

        return savedMessage;
    }

    // [NEW] Update ChatRoom entry with last message information
    // Now uses the UNIQUE ChatRoom model - single room for both 1-1 and group chats
    private void updateChatRoomLastMessage(ChatMessage message) {
        String lastMessagePreview = generateMessagePreview(message);
        
        // [FIXED] Use new 3-parameter method that works with unique ChatRoom model
        // This works for BOTH 1-1 and group chats since each chatId is unique
        chatRoomService.updateChatRoomLastMessage(
            message.getChatId(), 
            lastMessagePreview, 
            message.getTimestamp()
        );
    }

    // [NEW] Generate message preview based on type
    private String generateMessagePreview(ChatMessage message) {
        // If message is revoked, always show revoked preview
        if ("REVOKED".equals(message.getMessageStatus())) {
            return "🚫 Tin nhắn đã bị thu hồi";
        }

        MessageType type = message.getType();
        
        if (type == MessageType.TEXT) {
            return message.getContent();
        } else if (type == MessageType.IMAGE) {
            return "📷 Image";
        } else if (type == MessageType.VIDEO) {
            return "🎥 Video";
        } else if (type == MessageType.FILE) {
            // Use original filename if available, otherwise just show "File"
            String fileName = message.getFileName();
            return "📎 " + (fileName != null && !fileName.isEmpty() ? fileName : "File");
        }
        
        return message.getContent();
    }

    private void handleNotification(ChatMessage message, String senderName) {
        // A. [UPDATED] Use actual senderName from Gateway header (passed from controller)
        // Only fallback to "Người lạ" (Stranger) if senderName is null or empty
        if (senderName == null || senderName.trim().isEmpty()) {
            System.out.println("⚠️ [ChatMessageService] senderName is null/empty, using fallback 'Người lạ'");
            senderName = "Người lạ";
        } else {
            System.out.println("✅ [ChatMessageService] Using senderName from Gateway: " + senderName);
        }

        // B. [FIX URL] Xử lý nội dung thông báo gọn gàng
        String notificationBody = "Bạn có tin nhắn mới";
        MessageType type = message.getType();

        if (type == MessageType.TEXT) {
            notificationBody = message.getContent();
            if (notificationBody != null && notificationBody.length() > 50) {
                notificationBody = notificationBody.substring(0, 47) + "...";
            }
        } else if (type == MessageType.IMAGE) {
            notificationBody = "📷 Đã gửi một ảnh";
        } else if (type == MessageType.VIDEO) {
            notificationBody = "🎥 Đã gửi một video";
        } else if (type == MessageType.FILE) {
            notificationBody = "📎 Đã gửi một tập tin";
        }

        // C. Gửi thông báo
        Optional<ChatRoom> chatRoomOpt = chatRoomService.findByChatId(message.getRecipientId());

        if (chatRoomOpt.isPresent() && chatRoomOpt.get().isGroup()) {
            // Chat Nhóm
            ChatRoom group = chatRoomOpt.get();
            for (String memberId : group.getMemberIds()) {
                if (!memberId.equals(message.getSenderId())) {
                    // [MUTE CHECK] Check if user has muted this chat
                    if (chatRoomService.shouldSuppressNotification(message.getChatId(), memberId)) {
                        System.out.println("🔕 [ChatMessageService] Skipping notification for muted user: " + memberId);
                        continue;
                    }
                    
                    NotificationRequest notiReq = new NotificationRequest(
                            memberId,
                            senderName, // Username người gửi
                            notificationBody,
                            message.getChatId()
                    );
                    System.out.println("📤 [ChatMessageService] Sending notification to group member " + memberId + " with senderName: " + senderName);
                    notificationClient.sendNotification(notiReq);
                }
            }
        } else {
            // Chat 1-1
            // [MUTE CHECK] Check if recipient has muted this chat
            if (chatRoomService.shouldSuppressNotification(message.getChatId(), message.getRecipientId())) {
                System.out.println("🔕 [ChatMessageService] Skipping notification for muted user: " + message.getRecipientId());
                return;
            }
            
            NotificationRequest notiReq = new NotificationRequest(
                    message.getRecipientId(),
                    senderName, // Username người gửi
                    notificationBody,
                    message.getChatId()
            );
            System.out.println("📤 [ChatMessageService] Sending 1-1 notification to " + message.getRecipientId() + " with senderName: " + senderName);
            notificationClient.sendNotification(notiReq);
        }
    }

    // --- CÁC HÀM KHÁC GIỮ NGUYÊN ---

    public List<ChatMessage> findChatMessages(String senderId, String recipientId, String callerId) {
        var groupRoom = chatRoomService.findByChatId(recipientId);
        List<ChatMessage> messages;

        if (groupRoom.isPresent() && groupRoom.get().isGroup()) {
            ChatRoomService.requireMember(groupRoom.get(), callerId);
            messages = repository.findByChatId(recipientId);
            // [NEW] Enrich group messages with sender names
            enrichMessagesWithSenderNames(messages);
        } else {
            if (!senderId.equals(callerId) && !recipientId.equals(callerId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
            var chatId = chatRoomService.getChatRoomId(senderId, recipientId, false);
            messages = chatId.map(repository::findByChatId).orElse(new ArrayList<>());
        }

        if (messages.stream().anyMatch(message -> message.getStatus() == null)) {
            String room = messages.get(0).getChatId();
            mongo.updateMulti(Query.query(Criteria.where("chatId").is(room).and("status").is(null)),
                    new Update().set("status", MessageStatus.SEEN), ChatMessage.class);
            messages.stream().filter(message -> message.getStatus() == null)
                    .forEach(message -> message.setStatus(MessageStatus.SEEN));
        }
        return messages.stream().filter(message -> visible(message, callerId)).toList();
    }

    /**
     * [NEW] Enrich messages with sender names by fetching from UserClient
     * This ensures all messages have correct senderName, not just those sent via WebSocket
     */
    private void enrichMessagesWithSenderNames(List<ChatMessage> messages) {
        for (ChatMessage msg : messages) {
            if (msg.getSenderId() != null && msg.getSenderName() == null) {
                try {
                    var userDTO = userClient.getUserById(msg.getSenderId());
                    if (userDTO != null && userDTO.getUsername() != null) {
                        msg.setSenderName(userDTO.getUsername());
                    } else {
                        // Fallback if user service unavailable
                        msg.setSenderName("Member");
                    }
                } catch (Exception e) {
                    System.err.println("⚠️ [ChatMessageService] Failed to fetch sender name for " + msg.getSenderId() + ": " + e.getMessage());
                    msg.setSenderName("Member");
                }
            }
        }
    }

    private boolean visible(ChatMessage message, String caller) {
        if (message.getType() == MessageType.SYSTEM && message.getRecipientId() != null
                && !message.getRecipientId().equals(message.getChatId()) && !message.getRecipientId().equals(caller)) return false;
        return message.getDeletedForUsers() == null || !message.getDeletedForUsers().contains(caller);
    }

    public ChatMessage requireMessage(String id, String expectedRoom, String caller) {
        ChatMessage message = repository.findById(id).orElseThrow(ChatRoomService::forbidden);
        if ((expectedRoom != null && !expectedRoom.equals(message.getChatId())) || !visible(message, caller)) {
            throw ChatRoomService.forbidden();
        }
        chatRoomService.requireRoom(message.getChatId(), caller);
        return message;
    }

    public ChatMessage revokeMessage(String messageId) {
        ChatMessage saved = mongo.findAndModify(Query.query(Criteria.where("id").is(messageId)),
                new Update().set("messageStatus", "REVOKED"), FindAndModifyOptions.options().returnNew(true), ChatMessage.class);
        if (saved == null) return null;

        // Update sidebar preview only if this message is the latest for this chat
        try {
            chatRoomService.findByChatId(saved.getChatId()).ifPresent(room -> {
                Date lastTs = room.getLastMessageTimestamp();
                Date msgTs = saved.getTimestamp();
                if (lastTs != null && msgTs != null && lastTs.after(msgTs)) {
                    // A newer message exists; don't overwrite last preview
                    return;
                }
                updateChatRoomLastMessage(saved);
            });
        } catch (Exception e) {
            System.err.println("❌ [ChatMessageService] Failed to update lastMessage on revoke: " + e.getMessage());
        }

        return saved;
    }

    /**
     * [NEW] Delete a message for a specific user only (local delete).
     * Adds userId to the deletedForUsers list. Other users can still see the message.
     */
    public ChatMessage deleteMessageForUser(String messageId, String userId) {
        Query query = Query.query(Criteria.where("id").is(messageId));
        // Some older documents predate this array or store it as null.
        mongo.updateFirst(Query.query(Criteria.where("id").is(messageId).and("deletedForUsers").is(null)),
                new Update().set("deletedForUsers", List.of()), ChatMessage.class);
        return mongo.findAndModify(query, new Update().addToSet("deletedForUsers", userId),
                FindAndModifyOptions.options().returnNew(true), ChatMessage.class);
    }

    /**
     * [NEW] Toggle / update a user's reaction for a message.
     * Rules:
     * - If user reacted with same emoji again -> remove reaction (toggle off)
     * - If user reacted with different emoji -> update to new emoji
     * - If user never reacted -> add new reaction
     */
    public ChatMessage reactToMessage(String messageId, String userId, String type) {
        ChatMessage message = repository.findById(messageId).orElseThrow(ChatRoomService::forbidden);
        Query observed = Query.query(Criteria.where("id").is(messageId));
        var prior = message.getReactions();
        if (prior != null && !prior.isEmpty()) {
            observed.addCriteria(Criteria.where("reactions").is(prior.stream()
                    .map(r -> new ChatMessage.Reaction(r.getUserId(), r.getType())).toList()));
        } else {
            observed.addCriteria(new Criteria().orOperator(Criteria.where("reactions").is(null), Criteria.where("reactions").size(0)));
        }

        if (message.getReactions() == null) {
            message.setReactions(new ArrayList<>());
        }

        Optional<ChatMessage.Reaction> existingOpt = message.getReactions().stream()
                .filter(r -> r != null && userId != null && userId.equals(r.getUserId()))
                .findFirst();

        if (existingOpt.isPresent()) {
            ChatMessage.Reaction existing = existingOpt.get();

            // Toggle off if same reaction
            if (existing.getType() != null && existing.getType().equals(type)) {
                message.getReactions().remove(existing);
            } else {
                // Update to new emoji
                existing.setType(type);
            }
        } else {
            message.getReactions().add(new ChatMessage.Reaction(userId, type));
        }

        ChatMessage changed = mongo.findAndModify(observed, new Update().set("reactions", message.getReactions()),
                FindAndModifyOptions.options().returnNew(true), ChatMessage.class);
        if (changed == null) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return changed;
    }

    public long updateStatuses(String senderId, String recipientId, MessageStatus status, String caller) {
        System.out.println("📝 [ChatMessageService] updateStatuses called - Sender: " + senderId + 
                           ", Recipient: " + recipientId + ", Status: " + status);
        
        // Check if recipientId is a group chatId
        Optional<ChatRoom> groupRoom = chatRoomService.findByChatId(recipientId);
        
        String chatId;
        boolean isGroup = false;
        
        if (groupRoom.isPresent() && groupRoom.get().isGroup()) {
            // For GROUP chat: recipientId is the chatId
            ChatRoomService.requireSameUser(caller, senderId);
            ChatRoomService.requireMember(groupRoom.get(), caller);
            chatId = recipientId;
            isGroup = true;
            System.out.println("📊 [ChatMessageService] GROUP chat detected - ChatId: " + chatId);
        } else {
            // For 1-1 chat: get chatId from senderId and recipientId
            ChatRoomService.requireSameUser(caller, recipientId);
            var chatIdOpt = chatRoomService.getChatRoomId(senderId, recipientId, false);
            if (chatIdOpt.isEmpty()) {
                System.out.println("⚠️ [ChatMessageService] ChatId not found for Sender: " + senderId + 
                                   ", Recipient: " + recipientId);
                return 0;
            }
            chatId = chatIdOpt.get();
            System.out.println("👤 [ChatMessageService] 1-1 chat detected - ChatId: " + chatId);
        }

        var criteria = Criteria.where("chatId").is(chatId);
        if (isGroup) criteria.and("senderId").ne(caller);
        else criteria.and("senderId").is(senderId).and("recipientId").is(caller);
        var update = new Update().set("status", status);
        if (status == MessageStatus.SEEN) {
            mongo.updateMulti(Query.query(new Criteria().andOperator(criteria, Criteria.where("readBy").is(null))),
                    new Update().set("readBy", List.of()), ChatMessage.class);
            update.addToSet("readBy", caller);
        } else if (status == MessageStatus.DELIVERED) {
            criteria.and("status").is(MessageStatus.SENT);
        } else {
            throw ChatRoomService.forbidden();
        }
        return mongo.updateMulti(Query.query(criteria), update,
                ChatMessage.class).getModifiedCount();
    }

    // =============================================
    // MEDIA & FILES METHODS
    // =============================================

    /**
     * Find media messages (images, videos, files) in a chat.
     * Works for both group chats (chatId) and private chats (partnerId).
     */
    public List<ChatMessage> findMediaByChat(String roomOrPeer, List<MessageType> types, String caller) {
        String room = chatRoomService.resolveRoom(roomOrPeer, caller).getChatId();
        return repository.findByChatIdAndTypeIn(room, types, Sort.by(Sort.Direction.DESC, "timestamp"))
                .stream().filter(message -> visible(message, caller) && !"REVOKED".equals(message.getMessageStatus())).toList();
    }

    public List<ChatMessage> searchMessagesInChat(String roomOrPeer, String keyword, String caller) {
        String room = chatRoomService.resolveRoom(roomOrPeer, caller).getChatId();
        if (keyword.isBlank()) return List.of();
        return repository.searchByContentInChat(room, java.util.regex.Pattern.quote(keyword),
                        Sort.by(Sort.Direction.DESC, "timestamp")).stream()
                .filter(message -> visible(message, caller)).limit(50).toList();
    }

    /**
     * Find messages around a specific message for search navigation.
     * Returns messages before and after the target message.
     */
    public List<ChatMessage> findMessagesAround(String roomOrPeer, String messageId, int before, int after, String caller) {
        String chatId = chatRoomService.resolveRoom(roomOrPeer, caller).getChatId();
        ChatMessage target = requireMessage(messageId, chatId, caller);
        Date targetTimestamp = target.getTimestamp();

        // Find messages before target (older messages)
        List<ChatMessage> beforeMessages = repository.findByChatIdAndTimestampBeforeOrderByTimestampDesc(
            chatId, targetTimestamp
        );

        // Filter out the target message from before list and limit
        beforeMessages = beforeMessages.stream()
            .filter(m -> visible(m, caller))
            .limit(Math.max(0, before))
            .collect(Collectors.toList());

        // Find messages after target (newer messages)
        List<ChatMessage> afterMessages = repository.findByChatIdAndTimestampAfterOrderByTimestampAsc(
            chatId, targetTimestamp
        );

        // Filter out the target message from after list and limit
        afterMessages = afterMessages.stream()
            .filter(m -> visible(m, caller))
            .limit(Math.max(0, after))
            .collect(Collectors.toList());

        // Combine: messages before (in reverse chronological) + target + messages after
        List<ChatMessage> result = new ArrayList<>();

        // Add messages before (need to reverse to get chronological order)
        for (int i = beforeMessages.size() - 1; i >= 0; i--) {
            result.add(beforeMessages.get(i));
        }

        // Add target message
        result.add(target);

        // Add messages after
        result.addAll(afterMessages);

        // Enrich group messages with sender names
        Optional<ChatRoom> roomOpt = chatRoomService.findByChatId(chatId);
        if (roomOpt.isPresent() && roomOpt.get().isGroup()) {
            enrichMessagesWithSenderNames(result);
        }

        System.out.println("✅ [ChatMessageService] Found " + result.size() + " messages around target");
        return result;
    }
}
