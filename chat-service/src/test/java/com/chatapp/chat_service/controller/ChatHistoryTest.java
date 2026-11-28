package com.chatapp.chat_service.controller;

import com.chatapp.chat_service.enums.MessageStatus;
import com.chatapp.chat_service.model.ChatMessage;
import com.chatapp.chat_service.model.ChatRoom;
import com.chatapp.chat_service.repository.ChatMessageRepository;
import com.chatapp.chat_service.repository.ChatRoomRepository;
import com.chatapp.chat_service.service.ChatMessageService;
import com.chatapp.chat_service.service.ChatRoomService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class ChatHistoryTest {
    @Mock private ChatRoomRepository rooms;
    @Mock private ChatMessageRepository messages;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        ChatRoomService roomService = new ChatRoomService();
        ReflectionTestUtils.setField(roomService, "chatRoomRepository", rooms);
        ChatMessageService messageService = new ChatMessageService();
        ReflectionTestUtils.setField(messageService, "chatRoomService", roomService);
        ReflectionTestUtils.setField(messageService, "repository", messages);
        ChatController controller = new ChatController();
        ReflectionTestUtils.setField(controller, "chatMessageService", messageService);
        ReflectionTestUtils.setField(controller, "chatRoomService", roomService);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @ParameterizedTest
    @CsvSource({"A,B,A", "A,B,B", "B,A,A", "B,A,B"})
    void bothParticipantsReadTheSamePrivateRoom(String sender, String recipient, String caller) throws Exception {
        when(rooms.findByChatId(recipient)).thenReturn(Optional.empty());
        when(rooms.findByChatId("A_B")).thenReturn(Optional.of(ChatRoom.builder().chatId("A_B").senderId("A").recipientId("B").build()));
        when(messages.findByChatId("A_B")).thenReturn(List.of(message("hello")));

        mvc.perform(get("/messages/{sender}/{recipient}", sender, recipient).header("X-User-Id", caller))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].content").value("hello"));
    }

    @Test
    void memberReadsGroupHistoryWithOwnDeletionsApplied() throws Exception {
        groupWithMembers(List.of("A", "B"));
        ChatMessage hidden = message("hidden from B");
        hidden.setDeletedForUsers(List.of("B"));
        when(messages.findByChatId("group")).thenReturn(List.of(hidden, message("visible")));

        mvc.perform(get("/messages/A/group").header("X-User-Id", "B"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].content").value("visible"));
    }

    @Test
    void outsiderCannotReadPrivateHistory() throws Exception {
        mvc.perform(get("/messages/A/B").header("X-User-Id", "C")).andExpect(status().isForbidden());
        verifyNoInteractions(messages);
    }

    @Test
    void onlyCurrentGroupMembersCanRead() throws Exception {
        groupWithMembers(List.of("A", "B"));
        mvc.perform(get("/messages/C/group").header("X-User-Id", "C")).andExpect(status().isForbidden());
        verifyNoInteractions(messages);
    }

    @Test
    void groupWithoutMembersFailsClosed() throws Exception {
        groupWithMembers(null);
        mvc.perform(get("/messages/A/group").header("X-User-Id", "A")).andExpect(status().isForbidden());
        verifyNoInteractions(messages);
    }

    @Test
    void openingNewPrivateChatReturnsEmptyArrayWithoutCreatingRoom() throws Exception {
        mvc.perform(get("/messages/B/A").header("X-User-Id", "A"))
                .andExpect(status().isOk())
                .andExpect(content().json("[]", true));
        verify(rooms, never()).save(any());
        verifyNoInteractions(messages);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "/messages/group/search?keyword=hello", "/messages/group/media",
            "/messages/group/around/m1", "/rooms/group/group/members"})
    void outsiderDeniedBeforeMessageQuery(String url) throws Exception {
        groupWithMembers(List.of("A", "B"));
        mvc.perform(get(url).header("X-User-Id", "C")).andExpect(status().isForbidden());
        verifyNoInteractions(messages);
    }

    @Test
    void anchorFromAnotherRoomIsDeniedBeforeReadingNeighbors() throws Exception {
        groupWithMembers(List.of("A", "B"));
        when(messages.findById("m1")).thenReturn(Optional.of(ChatMessage.builder().chatId("other").build()));
        mvc.perform(get("/messages/group/around/m1").header("X-User-Id", "A")).andExpect(status().isForbidden());
        verify(messages).findById("m1");
        verifyNoMoreInteractions(messages);
    }

    @Test
    void privatePeerSearchUsesStoredRoom() throws Exception {
        when(rooms.findByChatId("B")).thenReturn(Optional.empty());
        when(rooms.findByChatId("A_B")).thenReturn(Optional.of(
                ChatRoom.builder().chatId("A_B").senderId("B").recipientId("A").build()));
        when(messages.searchByContentInChat(eq("A_B"), anyString(), any())).thenReturn(List.of(message("found")));
        mvc.perform(get("/messages/B/search?keyword=found").header("X-User-Id", "A"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].content").value("found"));
    }

    @Test
    void receiptsCheckTheStoredRoom() throws Exception {
        groupWithMembers(List.of("A", "B"));
        when(messages.findById("m1")).thenReturn(Optional.of(ChatMessage.builder().chatId("group").build()));
        mvc.perform(get("/messages/m1/read-receipts").header("X-User-Id", "C")).andExpect(status().isForbidden());
    }

    private void groupWithMembers(List<String> members) {
        ChatRoom room = ChatRoom.builder().chatId("group").isGroup(true).memberIds(members).build();
        when(rooms.findByChatId("group")).thenReturn(Optional.of(room));
    }

    private ChatMessage message(String content) {
        return ChatMessage.builder().content(content).status(MessageStatus.SENT).build();
    }
}
