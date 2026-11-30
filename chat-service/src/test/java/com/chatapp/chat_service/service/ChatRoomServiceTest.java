package com.chatapp.chat_service.service;

import com.chatapp.chat_service.client.UserClient;
import com.chatapp.chat_service.dto.UserDTO;
import com.chatapp.chat_service.model.*;
import com.chatapp.chat_service.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ChatRoomServiceTest {
    @Mock ChatRoomRepository rooms;
    @Mock ChatMessageRepository messages;
    @Mock UserClient users;
    @Mock MongoTemplate mongo;
    @InjectMocks ChatRoomService service;

    private ChatRoom group() {
        var room = ChatRoom.builder().chatId("group").isGroup(true).adminId("owner")
                .memberIds(List.of("owner", "admin", "member")).adminIds(List.of("admin")).build();
        when(rooms.findByChatId("group")).thenReturn(Optional.of(room));
        return room;
    }

    private void allowChange(ChatRoom room) {
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(ChatRoom.class))).thenReturn(room);
    }

    @Test void createsPrivateRoomOnlyOnWriteWithStableId() {
        assertThat(service.getChatRoomId("B","A",false)).isEmpty();
        assertThat(service.getChatRoomId("B","A",true)).contains("A_B");
        var captor = ArgumentCaptor.forClass(ChatRoom.class);
        verify(rooms).insert(captor.capture());
        assertThat(captor.getValue().getMemberIds()).containsExactly("B","A");
        assertThatThrownBy(() -> service.getChatRoomId("A_B","C",true)).isInstanceOf(ResponseStatusException.class);
    }

    @Test void createsGroupWithOwnerAndRetainsRequestedParticipants() {
        when(rooms.save(any(ChatRoom.class))).thenAnswer(call -> call.getArgument(0));
        ChatRoom created = service.createGroupChat("A","Friends",List.of("B"));
        assertThat(created.getOwnerId()).isEqualTo("A");
        assertThat(created.getMemberIds()).containsExactly("B","A");
        assertThat(created.getAdminIds()).isEmpty();
    }

    @Test void listsOnlyMemberRoomsAndComputesUnreadCounts() {
        var group = group();
        var direct = ChatRoom.builder().chatId("admin_peer").senderId("admin").recipientId("peer").build();
        when(rooms.findRoomsForUser("admin")).thenReturn(List.of(group,direct,ChatRoom.builder().build()));
        when(rooms.findByChatId("admin_peer")).thenReturn(Optional.of(direct));
        when(messages.countUnreadMessagesInGroup("group","admin")).thenReturn(2L);
        when(messages.countUnreadMessagesForRecipient("admin_peer","admin")).thenReturn(3L);
        assertThat(service.getChatRooms("admin")).extracting(ChatRoom::getUnreadCount).containsExactly(2,3);
        assertThat(service.privateRoomsFor("admin")).containsExactly(direct);
    }

    @Test void muteSupportsLegacyPeerIdAndLimitsTheUpdateToCurrentUser() {
        var direct = ChatRoom.builder().chatId("A_B").memberIds(List.of("A","B")).build();
        when(rooms.findRoomsForUser("A")).thenReturn(List.of(direct));
        assertThat(service.isMuted("B","A")).isFalse();
        assertThat(service.toggleMute("B","A")).isTrue();
        verify(mongo).updateFirst(any(Query.class), argThat((Update u) -> u.getUpdateObject().toJson().contains("muteSettings.A")), eq(ChatRoom.class));
        when(rooms.findByChatId("A_B")).thenReturn(Optional.of(direct));
        direct.setMuteSettings(Map.of("A",true));
        assertThat(service.shouldSuppressNotification("A_B","A")).isTrue();
        assertThat(service.shouldSuppressNotification("A_B","B")).isFalse();
        assertThat(service.isMuted("B","A")).isTrue();
    }

    @Test void memberListKeepsIdsWhenAnAuthLookupFails() {
        group();
        when(users.getUserById("owner")).thenReturn(new UserDTO("owner","Mai","Mai",null));
        when(users.getUserById("admin")).thenReturn(null);
        when(users.getUserById("member")).thenThrow(new IllegalStateException("offline"));
        var members = service.getGroupMembersWithInfo("group");
        assertThat(members).extracting(row -> row.get("username")).containsExactly("Mai","Unknown","User member");
    }

    @ParameterizedTest @ValueSource(strings={"PROMOTE","DEMOTE"})
    void roleChangesRequireOwnerAndCompareCurrentMembership(String action) {
        var room = group();
        allowChange(room);
        assertThatThrownBy(() -> service.promoteOrDemoteAdmin("group","admin","member",action))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(service.promoteOrDemoteAdmin("group","owner","member",action)).isSameAs(room);
        verify(mongo).findAndModify(argThat((Query q) -> q.getQueryObject().containsKey("memberIds")),
                any(Update.class), any(FindAndModifyOptions.class), eq(ChatRoom.class));
    }

    @Test void kickingAMemberCreatesPersonalAndGroupNotices() {
        var room = group();
        allowChange(room);
        when(users.getUserById("member")).thenReturn(new UserDTO("member","Lan","Lan",null));
        when(messages.save(any(ChatMessage.class))).thenAnswer(call -> call.getArgument(0));
        assertThatThrownBy(() -> service.kickMember("group","member","owner")).isInstanceOf(ResponseStatusException.class);
        var result = service.kickMember("group","admin","member");
        assertThat(((ChatMessage)result.get("personalMessage")).getRecipientId()).isEqualTo("member");
        assertThat(((ChatMessage)result.get("publicMessage")).getContent()).contains("Lan");
    }

    @Test void leaveRemovesMembershipAndPreservesOwnership() {
        var room = group();
        allowChange(room);
        when(messages.save(any(ChatMessage.class))).thenAnswer(call -> call.getArgument(0));
        assertThatThrownBy(() -> service.leaveGroup("group","owner")).hasMessageContaining("Owner");
        var result = service.leaveGroup("group","member");
        assertThat(result.get("leavingUserId")).isEqualTo("member");
        assertThat(((ChatMessage)result.get("systemMessage")).getRecipientId()).isEqualTo("group");
    }

    @Test void addingMembersSkipsExistingMembersAndCreatesGroupNotice() {
        var room = group();
        allowChange(room);
        when(messages.save(any(ChatMessage.class))).thenAnswer(call -> call.getArgument(0));
        var result = service.addMembers("group","owner",List.of("member","new"));
        assertThat(result.get("addedUserIds")).isEqualTo(List.of("new"));
        assertThat(((ChatMessage)result.get("systemMessage")).getContent()).contains("new");
    }

    @Test void onlyOwnerCanDeleteGroupHistory() {
        var room = group();
        assertThatThrownBy(() -> service.deleteGroup("group","admin")).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(messages);
        service.deleteGroup("group","owner");
        verify(messages).deleteByChatId("group");
        verify(rooms).delete(room);
    }
}
