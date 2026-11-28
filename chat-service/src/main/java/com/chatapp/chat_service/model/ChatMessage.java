package com.chatapp.chat_service.model;

import com.chatapp.chat_service.enums.MessageType;
import com.chatapp.chat_service.enums.MessageStatus; // Import Enum mới
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
@Document(collection = "chat_messages")
public class ChatMessage {
    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class Reaction {
        private String userId;
        private String type; // emoji char, e.g. "❤️"
    }

    @Id
    private String id;
    private String chatId;
    private String senderId;
    private String recipientId;
    private String content;
    private String fileName; // Original filename for file attachments
    public String getContent() {
        return "REVOKED".equals(messageStatus) ? null : content;
    }

    public String getFileName() {
        return "REVOKED".equals(messageStatus) ? null : fileName;
    }

    private String senderName; // [NEW] Store sender's username for display
    private Date timestamp;

    @Builder.Default
    private MessageType type = MessageType.TEXT;

    // --- [THÊM MỚI TRẠNG THÁI] ---
    @Builder.Default
    private MessageStatus status = MessageStatus.SENT;

    // --- [NEW] Message reactions ---
    @Builder.Default
    private List<Reaction> reactions = new ArrayList<>();

    // --- [NEW] Reply feature ---
    private String replyToId; // ID of the message being replied to

    // --- [NEW] Delete for me feature ---
    @Builder.Default
    private List<String> deletedForUsers = new ArrayList<>(); // User IDs who deleted this message locally

    // --- [NEW] Message revoke status ---
    // Can be: "SENT", "REVOKED" (null means SENT for backwards compatibility)
    private String messageStatus; // Using String instead of enum to avoid conflict with existing 'status' field

    // --- [NEW] Read receipts for group chats ---
    // Track which users have seen this message (for group chat read receipts display)
    @Builder.Default
    private List<String> readBy = new ArrayList<>(); // User IDs who have seen this message
}