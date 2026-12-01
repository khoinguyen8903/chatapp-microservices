package com.chatapp.friend_service.service;

import com.chatapp.friend_service.client.AuthClient;
import com.chatapp.friend_service.dto.BlockedUserDTO;
import com.chatapp.friend_service.entity.BlockedUser;
import com.chatapp.friend_service.exception.InvalidFriendActionException;
import com.chatapp.friend_service.repository.BlockedUserRepository;
import com.chatapp.friend_service.repository.FriendRequestRepository;
import com.chatapp.friend_service.repository.FriendshipRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class BlockedUserService {

    private final BlockedUserRepository blockedUserRepository;
    private final FriendshipRepository friendshipRepository;
    private final FriendRequestRepository friendRequestRepository;
    private final AuthClient authClient;

    private String getCurrentUserId() {
        return SecurityContextHolder.getContext().getAuthentication().getPrincipal().toString();
    }

    @Transactional
    public void blockUser(String blockedUserId, String reason) {
        String blockerId = getCurrentUserId();

        if (blockedUserId == null || blockedUserId.isBlank()) {
            throw new InvalidFriendActionException("Blocked user ID is required");
        }
        if (blockerId.equals(blockedUserId)) {
            throw new InvalidFriendActionException("Cannot block yourself");
        }

        if (blockedUserRepository.existsByBlockerIdAndBlockedId(blockerId, blockedUserId)) {
            throw new InvalidFriendActionException("User is already blocked");
        }

        BlockedUser blockedUser = BlockedUser.builder()
                .blockerId(blockerId)
                .blockedId(blockedUserId)
                .reason(reason)
                .build();

        blockedUserRepository.save(blockedUser);

        // Remove friendship and any pending/historical friend requests in both directions
        friendshipRepository.deleteByUserIdAndFriendId(blockerId, blockedUserId);
        friendshipRepository.deleteByUserIdAndFriendId(blockedUserId, blockerId);
        if (friendRequestRepository != null) {
            friendRequestRepository.deleteAllBetweenUsers(blockerId, blockedUserId);
        }
    }

    @Transactional
    public void unblockUser(String blockedUserId) {
        String blockerId = getCurrentUserId();
        if (blockedUserId == null || blockedUserId.isBlank() || "undefined".equals(blockedUserId)) {
            throw new InvalidFriendActionException("Invalid blocked user ID");
        }
        blockedUserRepository.deleteByBlockerIdAndBlockedId(blockerId, blockedUserId);
    }

    public List<BlockedUser> getBlockedUsers() {
        String userId = getCurrentUserId();
        return blockedUserRepository.findByBlockerId(userId);
    }

    public List<BlockedUserDTO> getBlockedUserDetails() {
        List<BlockedUser> rows = getBlockedUsers();
        if (rows.isEmpty()) {
            return List.of();
        }
        List<String> blockedIds = rows.stream()
                .map(BlockedUser::getBlockedId)
                .distinct()
                .toList();

        Map<String, AuthClient.AuthUserResponse> profiles = Collections.emptyMap();
        if (authClient != null && !blockedIds.isEmpty()) {
            try {
                List<AuthClient.AuthUserResponse> fetched = authClient.getProfiles(blockedIds);
                if (fetched != null) {
                    profiles = fetched.stream()
                            .filter(p -> p != null && p.getId() != null)
                            .collect(Collectors.toMap(AuthClient.AuthUserResponse::getId, Function.identity(), (a, b) -> a));
                }
            } catch (Exception e) {
                log.warn("Failed to batch-fetch profiles for blocked users: {}", e.getMessage());
            }
        }

        final Map<String, AuthClient.AuthUserResponse> profileMap = profiles;
        return rows.stream().map(b -> {
            AuthClient.AuthUserResponse profile = profileMap.get(b.getBlockedId());
            return BlockedUserDTO.builder()
                    .id(b.getId())
                    .userId(b.getBlockerId())
                    .blockedUserId(b.getBlockedId())
                    .blockedUsername(profile != null ? profile.getUsername() : b.getBlockedId())
                    .blockedFullName(profile != null ? profile.getFullName() : null)
                    .blockedAvatarUrl(profile != null ? profile.getAvatarUrl() : null)
                    .reason(b.getReason())
                    .createdAt(b.getBlockedAt())
                    .build();
        }).toList();
    }
}
