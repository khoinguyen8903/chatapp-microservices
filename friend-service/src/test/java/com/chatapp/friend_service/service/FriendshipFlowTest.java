package com.chatapp.friend_service.service;

import com.chatapp.friend_service.client.*;
import com.chatapp.friend_service.dto.*;
import com.chatapp.friend_service.entity.*;
import com.chatapp.friend_service.enums.*;
import com.chatapp.friend_service.repository.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FriendshipFlowTest {
    @Mock FriendshipRepository links;
    @Mock FriendRequestRepository invites;
    @Mock BlockedUserRepository blocks;
    @Mock AuthClient profiles;
    @Mock NotificationClient notifications;
    @InjectMocks FriendRequestService requests;
    @InjectMocks FriendService friends;
    @InjectMocks BlockedUserService blocking;
    @InjectMocks RecommendationService recommendations;

    @BeforeEach void login() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("A", null));
    }
    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    private Friendship link(String owner, String peer) {
        return Friendship.builder().userId(owner).friendId(peer).status(FriendStatus.ACCEPTED).build();
    }
    private FriendRequest invitation(String sender, String receiver) {
        return FriendRequest.builder().id("invitation").senderId(sender).receiverId(receiver).status(RequestStatus.PENDING).build();
    }

    @Test void sendingReturnsTheIdAssignedByPersistence() {
        var input = new FriendRequestDTO();
        input.setReceiverId("B");
        when(invites.save(any())).thenAnswer(call -> {
            FriendRequest request = call.getArgument(0);
            assertThat(request.getId()).isNull();
            request.setId("persisted-id");
            return request;
        });
        var result = requests.sendFriendRequest(input);
        assertThat(result.getId()).isEqualTo("persisted-id");
        assertThat(result.getSenderId()).isEqualTo("A");
        verify(notifications).sendNotification(argThat(payload -> payload.get("userId").equals("B")));
    }

    @Test void acceptingAddsReciprocalLinksOnlyForTheRecipient() {
        var request = invitation("B","A");
        when(invites.findById("invitation")).thenReturn(Optional.of(request));
        requests.acceptRequest("invitation");
        assertThat(request.getStatus()).isEqualTo(RequestStatus.ACCEPTED);
        var captor = ArgumentCaptor.forClass(Friendship.class);
        verify(links,times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(Friendship::getUserId, Friendship::getFriendId)
                .containsExactlyInAnyOrder(tuple("A","B"),tuple("B","A"));
        request.setReceiverId("C");
        assertThatThrownBy(() -> requests.acceptRequest("invitation")).hasMessageContaining("authorized");
    }

    @Test void receivedSentRejectAndCancelUseTheirRespectiveOwners() {
        var incoming = invitation("B","A");
        var outgoing = invitation("A","C");
        when(invites.findByReceiverIdAndStatus("A",RequestStatus.PENDING)).thenReturn(List.of(incoming));
        when(invites.findBySenderIdAndStatus("A",RequestStatus.PENDING)).thenReturn(List.of(outgoing));
        assertThat(requests.getReceivedRequests()).extracting(FriendResponseDTO::getSenderId).containsExactly("B");
        assertThat(requests.getSentRequests()).extracting(FriendResponseDTO::getReceiverId).containsExactly("C");
        when(invites.findById("in")).thenReturn(Optional.of(incoming));
        requests.rejectRequest("in");
        assertThat(incoming.getStatus()).isEqualTo(RequestStatus.REJECTED);
        assertThatThrownBy(() -> requests.cancelRequest("in")).hasMessageContaining("authorized");
        when(invites.findById("out")).thenReturn(Optional.of(outgoing));
        requests.cancelRequest("out");
        verify(invites).deleteById("out");
    }

    @Test void friendsAreEnrichedInOneRequestAndRetainOrder() {
        when(links.findByUserIdAndStatus("A",FriendStatus.ACCEPTED)).thenReturn(List.of(link("A","B"),link("A","C")));
        when(profiles.getProfiles(List.of("B","C"))).thenReturn(List.of(
                new AuthClient.AuthUserResponse("C","chi","Chi",null),new AuthClient.AuthUserResponse("B","binh","Binh",null)));
        assertThat(friends.getFriends()).extracting(FriendDTO::getFriendUsername).containsExactly("binh","chi");
        verify(profiles,times(1)).getProfiles(anyList());
        verify(profiles,never()).getUserById(anyString());
    }

    @Test void blockAndUnfriendRemoveBothDirections() {
        when(links.existsByUserIdAndFriendId("A","B")).thenReturn(true);
        assertThat(friends.getFriendStatus("B").getStatus()).isEqualTo("ARE_FRIENDS");
        friends.unfriend("B");
        blocking.blockUser("B","spam");
        verify(links,times(2)).deleteByUserIdAndFriendId("A","B");
        verify(links,times(2)).deleteByUserIdAndFriendId("B","A");
        var blocked = BlockedUser.builder().blockerId("A").blockedId("B").build();
        when(blocks.findByBlockerId("A")).thenReturn(List.of(blocked));
        assertThat(blocking.getBlockedUsers()).containsExactly(blocked);
        when(blocks.existsByBlockerIdAndBlockedId("A","B")).thenReturn(true);
        assertThat(friends.getFriendStatus("B").getStatus()).isEqualTo("BLOCKED");
        blocking.unblockUser("B");
        verify(blocks).deleteByBlockerIdAndBlockedId("A","B");
    }

    @Test void recommendationsExcludeExistingRequestsBlocksAndSelfBeforeFetchingProfiles() {
        when(links.findByUserIdAndStatus("A",FriendStatus.ACCEPTED)).thenReturn(List.of(link("A","B")));
        when(invites.findByReceiverIdAndStatus("A",RequestStatus.PENDING)).thenReturn(List.of(invitation("C","A")));
        when(invites.findBySenderIdAndStatus("A",RequestStatus.PENDING)).thenReturn(List.of(invitation("A","D")));
        when(blocks.findByBlockerId("A")).thenReturn(List.of(BlockedUser.builder().blockedId("E").build()));
        when(links.findFriendIdsForOwners(List.of("B"),FriendStatus.ACCEPTED)).thenReturn(List.of("A","B","C","D","E","F"));
        when(profiles.getProfiles(List.of("F"))).thenReturn(List.of(new AuthClient.AuthUserResponse("F","f","F",null)));
        assertThat(recommendations.getRecommendations()).singleElement().satisfies(r -> assertThat(r.getUser().getId()).isEqualTo("F"));
    }
}
