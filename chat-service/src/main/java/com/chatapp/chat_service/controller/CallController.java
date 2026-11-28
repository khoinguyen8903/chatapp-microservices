package com.chatapp.chat_service.controller;

import com.chatapp.chat_service.model.CallMessage;
import com.chatapp.chat_service.model.ChatRoom;
import com.chatapp.chat_service.service.ChatRoomService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;

import com.chatapp.chat_service.config.ChatPrincipal;
import java.security.Principal;

@Controller
public class CallController {

    @Autowired private SimpMessagingTemplate messagingTemplate;
    @Autowired private ChatRoomService chatRoomService;

    // Frontend sẽ gửi tín hiệu vào: /app/call
    @MessageMapping("/call")
    public void handleCallSignal(@Payload CallMessage message, Principal user) {
        message.setSenderId(user.getName());
        message.setSenderName(((ChatPrincipal) user).displayName());
        ChatRoomService.requireUserId(message.getRecipientId());

        // --- LOGIC GỌI NHÓM (GROUP CALL) ---
        var group = chatRoomService.findByChatId(message.getRecipientId()).filter(ChatRoom::isGroup);
        if (group.isPresent()) {
            ChatRoom room = ChatRoomService.requireMember(group.get(), user.getName());
            message.setGroup(true);
            for (String memberId : room.getMemberIds()) {
                if (!memberId.equals(user.getName())) {
                    messagingTemplate.convertAndSend("/topic/call/" + memberId, message,
                            outbound -> org.springframework.messaging.support.MessageBuilder.fromMessage(outbound)
                                    .setHeader("chatRoomId", room.getChatId()).build());
                }
            }
        }

        // --- LOGIC GỌI 1-1 (P2P) ---
        else {
            if (message.isGroup()) throw ChatRoomService.forbidden();
            // Chuyển tiếp thẳng tín hiệu đến người nhận
            // Người nhận lắng nghe tại: /topic/call/{userId}
            messagingTemplate.convertAndSend(
                    "/topic/call/" + message.getRecipientId(),
                    message
            );
        }
    }
}