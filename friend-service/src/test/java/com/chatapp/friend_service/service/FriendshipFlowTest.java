package com.chatapp.friend_service.service;

import com.chatapp.friend_service.client.*;
import com.chatapp.friend_service.dto.*;
import com.chatapp.friend_service.entity.*;
import com.chatapp.friend_service.enums.*;
import com.chatapp.friend_service.exception.*;
import com.chatapp.friend_service.outbox.FriendEventPublisher;
import com.chatapp.friend_service.repository.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FriendshipFlowTest {
    @Mock FriendshipRepository links;
    @Mock FriendRequestRepository invites;
    @Mock BlockedUserRepository blocks;
    @Mock AuthClient profiles;
    @Mock FriendEventPublisher friendEventPublisher;
    @InjectMocks FriendRequestService requests;
    @InjectMocks FriendService friends;
    @InjectMocks BlockedUserService blocking;
    @InjectMocks RecommendationService recommendations;

    @BeforeEach void login() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("A", "Alice"));
    }

    @AfterEach void logout() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private Friendship link(String owner, String peer) {
        return Friendship.builder().userId(owner).friendId(peer).status(FriendStatus.ACCEPTED).build();
    }

    private FriendRequest invitation(String sender, String receiver) {
        return FriendRequest.builder()
                .id("invitation")
                .senderId(sender)
                .receiverId(receiver)
                .status(RequestStatus.PENDING)
                .createdAt(LocalDateTime.now())
                .build();
    }

    private FriendshipRepository.FriendPairProjection pair(String friendId, String ownerId) {
        return new FriendshipRepository.FriendPairProjection() {
            @Override public String getFriendId() { return friendId; }
            @Override public String getOwnerId() { return ownerId; }
        };
    }

    @Test void sendingReturnsTheIdAssignedByPersistenceAndRejectsSelfOrNonPendingDuplicatesOnly() {
        assertThatThrownBy(() -> requests.sendFriendRequest(new FriendRequestDTO("A", "self")))
                .isInstanceOf(InvalidFriendActionException.class);

        var input = new FriendRequestDTO("B", "Hi");
        when(profiles.getUserById("B")).thenReturn(new AuthClient.AuthUserResponse("B", "binh", "Binh", null));
        when(invites.findBetweenUsersByStatus("A", "B", RequestStatus.PENDING)).thenReturn(List.of());
        when(invites.save(any())).thenAnswer(call -> {
            FriendRequest request = call.getArgument(0);
            assertThat(request.getId()).isNull();
            request.setId("persisted-id");
            return request;
        });

        var result = requests.sendFriendRequest(input);
        assertThat(result.getId()).isEqualTo("persisted-id");
        assertThat(result.getSenderId()).isEqualTo("A");
        assertThat(result.getReceiverUsername()).isEqualTo("binh");
        verify(invites).deleteBetweenUsersWhereStatusNot("A", "B", RequestStatus.PENDING);
        verify(friendEventPublisher).publishFriendRequestSent("persisted-id", "A", "B", "Alice");
    }

    @Test void acceptingAddsReciprocalLinksOnlyForPendingRecipientAndPreventsReplay() {
        var request = invitation("B", "A");
        when(invites.findById("invitation")).thenReturn(Optional.of(request));
        requests.acceptRequest("invitation");
        assertThat(request.getStatus()).isEqualTo(RequestStatus.ACCEPTED);

        var captor = ArgumentCaptor.forClass(Friendship.class);
        verify(links, times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(Friendship::getUserId, Friendship::getFriendId)
                .containsExactlyInAnyOrder(tuple("A", "B"), tuple("B", "A"));
        verify(friendEventPublisher).publishFriendRequestAccepted("invitation", "B", "A", "Alice");

        // Replay on already ACCEPTED request must fail with 409 RequestAlreadyExistsException
        assertThatThrownBy(() -> requests.acceptRequest("invitation"))
                .isInstanceOf(RequestAlreadyExistsException.class);

        var wrongRecipient = invitation("B", "C");
        when(invites.findById("wrong")).thenReturn(Optional.of(wrongRecipient));
        assertThatThrownBy(() -> requests.acceptRequest("wrong"))
                .isInstanceOf(UnauthorizedFriendActionException.class);
    }

    @Test void receivedSentRejectAndCancelEnrichProfilesAndCheckStatus() {
        var incoming = invitation("B", "A");
        var outgoing = invitation("A", "C");
        when(invites.findByReceiverIdAndStatus("A", RequestStatus.PENDING)).thenReturn(List.of(incoming));
        when(invites.findBySenderIdAndStatus("A", RequestStatus.PENDING)).thenReturn(List.of(outgoing));
        when(profiles.getProfiles(anyList())).thenReturn(List.of(
                new AuthClient.AuthUserResponse("A", "alice", "Alice", null),
                new AuthClient.AuthUserResponse("B", "binh", "Binh", "b.png"),
                new AuthClient.AuthUserResponse("C", "chi", "Chi", "c.png")
        ));

        assertThat(requests.getReceivedRequests()).singleElement().satisfies(dto -> {
            assertThat(dto.getSenderId()).isEqualTo("B");
            assertThat(dto.getSenderUsername()).isEqualTo("binh");
            assertThat(dto.getSenderFullName()).isEqualTo("Binh");
        });
        assertThat(requests.getSentRequests()).singleElement().satisfies(dto -> {
            assertThat(dto.getReceiverId()).isEqualTo("C");
            assertThat(dto.getReceiverUsername()).isEqualTo("chi");
        });

        when(invites.findById("in")).thenReturn(Optional.of(incoming));
        requests.rejectRequest("in");
        assertThat(incoming.getStatus()).isEqualTo(RequestStatus.REJECTED);

        // Cannot accept after rejection
        assertThatThrownBy(() -> requests.acceptRequest("in"))
                .isInstanceOf(RequestAlreadyExistsException.class);

        assertThatThrownBy(() -> requests.cancelRequest("in"))
                .isInstanceOf(UnauthorizedFriendActionException.class);
        when(invites.findById("out")).thenReturn(Optional.of(outgoing));
        requests.cancelRequest("out");
        verify(invites).deleteById("out");
    }

    @Test void friendsAreEnrichedInOneRequestAndRetainOrder() {
        when(links.findByUserIdAndStatus("A", FriendStatus.ACCEPTED)).thenReturn(List.of(link("A", "B"), link("A", "C")));
        when(profiles.getProfiles(List.of("B", "C"))).thenReturn(List.of(
                new AuthClient.AuthUserResponse("C", "chi", "Chi", null),
                new AuthClient.AuthUserResponse("B", "binh", "Binh", null)));
        assertThat(friends.getFriends()).extracting(FriendDTO::getFriendUsername).containsExactly("binh", "chi");
        verify(profiles, times(1)).getProfiles(anyList());
        verify(profiles, never()).getUserById(anyString());
    }

    @Test void blockUnfriendAndFriendStatusCoverAllStatesAndCleanRequests() {
        assertThat(friends.getFriendStatus("A").getStatus()).isEqualTo("SELF");
        assertThatThrownBy(() -> blocking.blockUser("A", "self"))
                .isInstanceOf(InvalidFriendActionException.class);

        when(links.existsByUserIdAndFriendId("A", "B")).thenReturn(true);
        assertThat(friends.getFriendStatus("B").getStatus()).isEqualTo("ARE_FRIENDS");

        friends.unfriend("B");
        blocking.blockUser("B", "spam");
        verify(links, times(2)).deleteByUserIdAndFriendId("A", "B");
        verify(links, times(2)).deleteByUserIdAndFriendId("B", "A");
        verify(invites, times(2)).deleteAllBetweenUsers("A", "B");

        var blocked = BlockedUser.builder()
                .id("blk-1")
                .blockerId("A")
                .blockedId("B")
                .reason("spam")
                .blockedAt(LocalDateTime.now())
                .build();
        when(blocks.findByBlockerId("A")).thenReturn(List.of(blocked));
        when(profiles.getProfiles(List.of("B"))).thenReturn(List.of(
                new AuthClient.AuthUserResponse("B", "binh", "Binh", "b.png")));
        assertThat(blocking.getBlockedUserDetails()).singleElement().satisfies(dto -> {
            assertThat(dto.getBlockedUserId()).isEqualTo("B");
            assertThat(dto.getBlockedUsername()).isEqualTo("binh");
            assertThat(dto.getCreatedAt()).isNotNull();
        });

        when(blocks.existsByBlockerIdAndBlockedId("A", "B")).thenReturn(true);
        assertThat(friends.getFriendStatus("B").getStatus()).isEqualTo("BLOCKED");
        blocking.unblockUser("B");
        verify(blocks).deleteByBlockerIdAndBlockedId("A", "B");

        // Pending status check
        when(invites.findBetweenUsersByStatus("A", "D", RequestStatus.PENDING))
                .thenReturn(List.of(invitation("A", "D")));
        assertThat(friends.getFriendStatus("D").getStatus()).isEqualTo("PENDING_REQUEST");
    }

    @Test void recommendationsExcludeTwoWayBlocksRequestsAndRankByMutualCountWithColdStartFallback() {
        when(links.findByUserIdAndStatus("A", FriendStatus.ACCEPTED)).thenReturn(List.of(link("A", "B1"), link("A", "B2")));
        when(invites.findAllInvolvingUserByStatus("A", RequestStatus.PENDING))
                .thenReturn(List.of(invitation("C", "A"), invitation("A", "D")));
        when(blocks.findAllInvolvingUser("A")).thenReturn(List.of(
                BlockedUser.builder().blockerId("A").blockedId("E1").build(),
                BlockedUser.builder().blockerId("E2").blockedId("A").build() // Reverse block!
        ));
        when(links.findFriendPairsForOwners(List.of("B1", "B2"), FriendStatus.ACCEPTED)).thenReturn(List.of(
                pair("A", "B1"), pair("B2", "B1"), pair("C", "B1"), pair("D", "B1"),
                pair("E1", "B1"), pair("E2", "B2"),
                pair("F", "B1"),
                pair("G", "B1"), pair("G", "B2") // G has 2 mutual friends, F has 1
        ));
        when(profiles.getProfiles(List.of("G", "F"))).thenReturn(List.of(
                new AuthClient.AuthUserResponse("F", "f", "F", null),
                new AuthClient.AuthUserResponse("G", "g", "G", null)
        ));

        var recs = recommendations.getRecommendations();
        assertThat(recs).hasSize(2);
        assertThat(recs.get(0).getUser().getId()).isEqualTo("G");
        assertThat(recs.get(0).getMutualFriends()).containsExactly("B1", "B2");
        assertThat(recs.get(1).getUser().getId()).isEqualTo("F");
        assertThat(recs.get(1).getMutualFriends()).containsExactly("B1");
    }

    @Test void searchAndColdStartDiscoveryUseBearerTokenAndAttachStatuses() {
        var req = new MockHttpServletRequest();
        req.addHeader("Authorization", "Bearer test-jwt");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));

        when(links.findByUserIdAndStatus("A", FriendStatus.ACCEPTED)).thenReturn(List.of());
        when(invites.findAllInvolvingUserByStatus("A", RequestStatus.PENDING)).thenReturn(List.of(invitation("A", "P")));
        when(blocks.findAllInvolvingUser("A")).thenReturn(List.of(
                BlockedUser.builder().blockerId("BLK_ME").blockedId("A").build()
        ));
        when(profiles.searchUsers("Bearer test-jwt", "demo")).thenReturn(List.of(
                new AuthClient.AuthUserResponse("A", "demoA", "Alice", null),
                new AuthClient.AuthUserResponse("BLK_ME", "demoBlk", "Blocker", null),
                new AuthClient.AuthUserResponse("P", "demoP", "Pending", null),
                new AuthClient.AuthUserResponse("N", "demoN", "NewUser", null)
        ));

        var found = recommendations.searchUsers("demo");
        assertThat(found).extracting(UserDTO::getId).containsExactly("P", "N");
        assertThat(found.get(0).getStatus().getStatus()).isEqualTo("PENDING_REQUEST");
        assertThat(found.get(1).getStatus().getStatus()).isEqualTo("NOT_FRIENDS");
    }
}
