package com.chatapp.chat_service.service;

import com.chatapp.chat_service.client.*;
import com.chatapp.chat_service.enums.*;
import com.chatapp.chat_service.model.*;
import com.chatapp.chat_service.repository.ChatMessageRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.*;
import org.springframework.data.mongodb.core.query.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MessageLifecycleTest {
    @Mock MongoTemplate mongo;
    @Mock ChatMessageRepository messages;
    @Mock ChatRoomService rooms;
    @Mock ChatEventPublisher chatEventPublisher;
    @Mock UserClient users;
    @Mock MediaClient media;
    @InjectMocks ChatMessageService service;

    private ChatMessage message(MessageType type) {
        return ChatMessage.builder().id("first").chatId("group").senderId("A").recipientId("group")
                .type(type).content("example").fileName("demo.txt").timestamp(new Date()).build();
    }
    private ChatRoom group() {
        return ChatRoom.builder().chatId("group").memberIds(List.of("A","B","C")).isGroup(true).build();
    }

    @ParameterizedTest @EnumSource(value=MessageType.class,names={"TEXT","FILE","IMAGE","VIDEO"})
    void savedMessagesUpdatePreviewAndNotifyOnlyUnmutedMembers(MessageType type) {
        var msg = message(type);
        if (type != MessageType.TEXT) when(media.ownsChatUpload("example","A")).thenReturn(true);
        when(messages.save(msg)).thenReturn(msg);
        when(rooms.findByChatId("group")).thenReturn(Optional.of(group()));
        when(rooms.shouldSuppressNotification("group","B")).thenReturn(false);
        when(rooms.shouldSuppressNotification("group","C")).thenReturn(true);
        assertThat(service.save(msg,"Mai")).isSameAs(msg);
        verify(rooms).updateChatRoomLastMessage(eq("group"),anyString(),eq(msg.getTimestamp()));
        verify(chatEventPublisher,timeout(2000)).publishMessageNotification(
                eq("B"), eq("A"), eq("Mai"), anyString(), eq("group"), eq("first"), eq(type.name()));
        verify(chatEventPublisher, never()).publishMessageNotification(
                eq("C"), any(), any(), any(), any(), any(), any());
    }

    @Test void attachmentRequiresOwnershipAndCurrentRoomMembership() {
        var file = message(MessageType.FILE);
        assertThatThrownBy(() -> service.save(file,"A")).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(messages);
        when(messages.findByContentAndSenderIdAndTypeIn(eq("example"),eq("A"),anyList())).thenReturn(List.of(file));
        when(rooms.findByChatId("group")).thenReturn(Optional.of(group()));
        assertThat(service.canDownload("example","A","B")).isTrue();
        assertThat(service.canDownload("example","A","outsider")).isFalse();
        file.setMessageStatus("REVOKED");
        assertThat(service.canDownload("example","A","A")).isFalse();
    }

    @Test void aroundMessageReturnsVisibleNeighborsInChronologicalOrder() {
        var anchor = message(MessageType.TEXT);
        var older = message(MessageType.TEXT); older.setId("old");
        var hidden = message(MessageType.TEXT); hidden.setDeletedForUsers(List.of("B"));
        var newer = message(MessageType.TEXT); newer.setId("new");
        when(rooms.resolveRoom("group","B")).thenReturn(group());
        when(messages.findById("first")).thenReturn(Optional.of(anchor));
        when(messages.findByChatIdAndTimestampBeforeOrderByTimestampDesc("group",anchor.getTimestamp())).thenReturn(List.of(hidden,older));
        when(messages.findByChatIdAndTimestampAfterOrderByTimestampAsc("group",anchor.getTimestamp())).thenReturn(List.of(newer));
        assertThat(service.findMessagesAround("group","first",1,1,"B")).containsExactly(older,anchor,newer);
    }

    @Test void reactionReplacesTogglesAndDetectsConcurrentChanges() {
        var msg = message(MessageType.TEXT);
        when(messages.findById("first")).thenReturn(Optional.of(msg));
        when(mongo.findAndModify(any(Query.class),any(Update.class),any(FindAndModifyOptions.class),eq(ChatMessage.class)))
                .thenReturn(msg,msg,msg,null);
        service.reactToMessage("first","A","like");
        assertThat(msg.getReactions()).extracting(ChatMessage.Reaction::getType).containsExactly("like");
        service.reactToMessage("first","A","love");
        assertThat(msg.getReactions()).extracting(ChatMessage.Reaction::getType).containsExactly("love");
        service.reactToMessage("first","A","love");
        assertThat(msg.getReactions()).isEmpty();
        assertThatThrownBy(() -> service.reactToMessage("first","A","like"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
    }

    @Test void revokeRefreshesTheLatestPreviewAndPersonalDeleteUsesCurrentId() {
        var msg = message(MessageType.TEXT); msg.setMessageStatus("REVOKED");
        when(mongo.findAndModify(any(Query.class),any(Update.class),any(FindAndModifyOptions.class),eq(ChatMessage.class))).thenReturn(msg);
        when(rooms.findByChatId("group")).thenReturn(Optional.of(group()));
        assertThat(service.revokeMessage("first")).isSameAs(msg);
        verify(rooms).updateChatRoomLastMessage(eq("group"),contains("thu hồi"),any());
        assertThat(service.deleteMessageForUser("first","B")).isSameAs(msg);
        verify(mongo).updateFirst(any(Query.class),any(Update.class),eq(ChatMessage.class));
    }

    @Test void groupReadReceiptsCountOnlyMessagesChanged() {
        when(rooms.findByChatId("group")).thenReturn(Optional.of(group()));
        when(mongo.updateMulti(any(Query.class),any(Update.class),eq(ChatMessage.class)))
                .thenReturn(com.mongodb.client.result.UpdateResult.acknowledged(3,2L,null));
        assertThat(service.updateStatuses("B","group",MessageStatus.SEEN,"B")).isEqualTo(2);
        verify(mongo,times(2)).updateMulti(any(Query.class),any(Update.class),eq(ChatMessage.class));
        assertThatThrownBy(() -> service.updateStatuses("B","group",MessageStatus.SEEN,"C")).isInstanceOf(ResponseStatusException.class);
    }
}
