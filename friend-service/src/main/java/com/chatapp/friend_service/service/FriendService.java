package com.chatapp.friend_service.service;

import com.chatapp.friend_service.client.AuthClient;
import com.chatapp.friend_service.dto.FriendDTO;
import com.chatapp.friend_service.dto.FriendStatusDTO;
import com.chatapp.friend_service.entity.FriendRequest;
import com.chatapp.friend_service.entity.Friendship;
import com.chatapp.friend_service.enums.FriendStatus;
import com.chatapp.friend_service.enums.RequestStatus;
import com.chatapp.friend_service.exception.InvalidFriendActionException;
import com.chatapp.friend_service.repository.BlockedUserRepository;
import com.chatapp.friend_service.repository.FriendRequestRepository;
import com.chatapp.friend_service.repository.FriendshipRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class FriendService {

    private final FriendshipRepository friendshipRepository;
    private final AuthClient authClient;
    private final BlockedUserRepository blockedUserRepository;
    private final FriendRequestRepository friendRequestRepository;

    private String getCurrentUserId() {
        return SecurityContextHolder.getContext().getAuthentication().getPrincipal().toString();
    }

    public List<FriendDTO> getFriends() {
        String userId = getCurrentUserId();
        List<Friendship> friendships = friendshipRepository.findByUserIdAndStatus(userId, FriendStatus.ACCEPTED);

        if (friendships.isEmpty()) return List.of();
        var ids = friendships.stream().map(Friendship::getFriendId).toList();
        var profiles = authClient.getProfiles(ids).stream().collect(Collectors.toMap(
                AuthClient.AuthUserResponse::getId, Function.identity(), (a, b) -> a));
        return friendships.stream().filter(f -> profiles.containsKey(f.getFriendId())).map(friendship -> {
            var profile = profiles.get(friendship.getFriendId());
            return FriendDTO.builder()
                    .id(friendship.getId())
                    .userId(friendship.getUserId())
                    .friendId(friendship.getFriendId())
                    .friendUsername(profile.getUsername())
                    .friendFullName(profile.getFullName())
                    .friendAvatarUrl(profile.getAvatarUrl())
                    .status(friendship.getStatus().name())
                    .createdAt(friendship.getCreatedAt())
                    .build();
        }).toList();
    }

    public FriendStatusDTO getFriendStatus(String targetUserId) {
        String currentUserId = getCurrentUserId();

        if (currentUserId.equals(targetUserId)) {
            return FriendStatusDTO.builder()
                    .userId(targetUserId)
                    .status("SELF")
                    .canSendRequest(false)
                    .build();
        }

        if (blockedUserRepository.existsByBlockerIdAndBlockedId(currentUserId, targetUserId) ||
            blockedUserRepository.existsByBlockerIdAndBlockedId(targetUserId, currentUserId)) {
            return FriendStatusDTO.builder()
                    .userId(targetUserId)
                    .status("BLOCKED")
                    .canSendRequest(false)
                    .build();
        }

        if (friendshipRepository.existsByUserIdAndFriendId(currentUserId, targetUserId) ||
            friendshipRepository.existsByUserIdAndFriendId(targetUserId, currentUserId)) {
            return FriendStatusDTO.builder()
                    .userId(targetUserId)
                    .status("ARE_FRIENDS")
                    .canSendRequest(false)
                    .build();
        }

        List<FriendRequest> pendingRequests = friendRequestRepository != null
                ? friendRequestRepository.findBetweenUsersByStatus(currentUserId, targetUserId, RequestStatus.PENDING)
                : List.of();
        if (pendingRequests != null && !pendingRequests.isEmpty()) {
            FriendRequest pending = pendingRequests.get(0);
            String pendingStatus = currentUserId.equals(pending.getSenderId())
                    ? "PENDING_REQUEST"
                    : "PENDING_RECEIVED";
            return FriendStatusDTO.builder()
                    .userId(targetUserId)
                    .status(pendingStatus)
                    .canSendRequest(false)
                    .requestId(pending.getId())
                    .build();
        }

        return FriendStatusDTO.builder()
                .userId(targetUserId)
                .status("NOT_FRIENDS")
                .canSendRequest(true)
                .build();
    }

    @Transactional
    public void unfriend(String friendId) {
        String currentUserId = getCurrentUserId();

        if (!friendshipRepository.existsByUserIdAndFriendId(currentUserId, friendId) &&
            !friendshipRepository.existsByUserIdAndFriendId(friendId, currentUserId)) {
            throw new InvalidFriendActionException("You are not friends with this user");
        }

        friendshipRepository.deleteByUserIdAndFriendId(currentUserId, friendId);
        friendshipRepository.deleteByUserIdAndFriendId(friendId, currentUserId);
        if (friendRequestRepository != null) {
            friendRequestRepository.deleteAllBetweenUsers(currentUserId, friendId);
        }
    }
}
