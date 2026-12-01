package com.chatapp.friend_service.service;

import com.chatapp.friend_service.client.AuthClient;
import com.chatapp.friend_service.dto.FriendStatusDTO;
import com.chatapp.friend_service.dto.RecommendationDTO;
import com.chatapp.friend_service.dto.UserDTO;
import com.chatapp.friend_service.entity.BlockedUser;
import com.chatapp.friend_service.entity.FriendRequest;
import com.chatapp.friend_service.entity.Friendship;
import com.chatapp.friend_service.enums.FriendStatus;
import com.chatapp.friend_service.enums.RequestStatus;
import com.chatapp.friend_service.repository.BlockedUserRepository;
import com.chatapp.friend_service.repository.FriendRequestRepository;
import com.chatapp.friend_service.repository.FriendshipRepository;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class RecommendationService {

    private final FriendshipRepository friendshipRepository;
    private final FriendRequestRepository friendRequestRepository;
    private final BlockedUserRepository blockedUserRepository;
    private final AuthClient authClient;

    private String getCurrentUserId() {
        return SecurityContextHolder.getContext().getAuthentication().getPrincipal().toString();
    }

    private String getCurrentBearerHeader() {
        var attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes servletAttrs) {
            HttpServletRequest request = servletAttrs.getRequest();
            return request.getHeader(HttpHeaders.AUTHORIZATION);
        }
        return null;
    }

    public List<RecommendationDTO> getRecommendations() {
        String currentUserId = getCurrentUserId();

        // Query 1: Current user's accepted friendships
        var friendships = friendshipRepository.findByUserIdAndStatus(currentUserId, FriendStatus.ACCEPTED);

        Set<String> excludedUserIds = new HashSet<>();
        excludedUserIds.add(currentUserId);
        friendships.forEach(f -> excludedUserIds.add(f.getFriendId()));

        // Query 2: All pending requests involving currentUserId (both sent & received)
        List<FriendRequest> pendingRequests = friendRequestRepository.findAllInvolvingUserByStatus(
                currentUserId, RequestStatus.PENDING
        );
        if (pendingRequests != null) {
            for (FriendRequest r : pendingRequests) {
                if (r.getSenderId() != null) excludedUserIds.add(r.getSenderId());
                if (r.getReceiverId() != null) excludedUserIds.add(r.getReceiverId());
            }
        }

        // Query 3: All block relationships involving currentUserId (both blocker & blocked)
        List<BlockedUser> blocks = blockedUserRepository.findAllInvolvingUser(currentUserId);
        if (blocks != null) {
            for (BlockedUser b : blocks) {
                if (b.getBlockerId() != null) excludedUserIds.add(b.getBlockerId());
                if (b.getBlockedId() != null) excludedUserIds.add(b.getBlockedId());
            }
        }

        List<String> owners = friendships.stream().map(Friendship::getFriendId).toList();
        if (!owners.isEmpty()) {
            // Query 4: Friends-of-friends pairs to count actual mutual friends
            List<FriendshipRepository.FriendPairProjection> pairs =
                    friendshipRepository.findFriendPairsForOwners(owners, FriendStatus.ACCEPTED);

            Map<String, LinkedHashSet<String>> mutualByCandidate = new HashMap<>();
            if (pairs != null) {
                for (FriendshipRepository.FriendPairProjection pair : pairs) {
                    String candidateId = pair.getFriendId();
                    if (candidateId != null && !excludedUserIds.contains(candidateId)) {
                        mutualByCandidate.computeIfAbsent(candidateId, k -> new LinkedHashSet<>())
                                .add(pair.getOwnerId());
                    }
                }
            }

            if (!mutualByCandidate.isEmpty()) {
                List<String> rankedCandidateIds = mutualByCandidate.entrySet().stream()
                        .sorted(Comparator.<Map.Entry<String, LinkedHashSet<String>>>comparingInt(e -> e.getValue().size())
                                .reversed()
                                .thenComparing(Map.Entry::getKey))
                        .limit(10)
                        .map(Map.Entry::getKey)
                        .toList();

                Map<String, AuthClient.AuthUserResponse> profiles = authClient.getProfiles(rankedCandidateIds)
                        .stream()
                        .filter(p -> p != null && p.getId() != null)
                        .collect(Collectors.toMap(AuthClient.AuthUserResponse::getId, Function.identity(), (a, b) -> a));

                List<RecommendationDTO> fofRecommendations = rankedCandidateIds.stream()
                        .filter(profiles::containsKey)
                        .map(id -> {
                            List<String> mutualIds = new ArrayList<>(mutualByCandidate.get(id));
                            UserDTO userDto = profiles.get(id).toUserDTO();
                            userDto.setMutualFriends(mutualIds.size());
                            return RecommendationDTO.builder()
                                    .user(userDto)
                                    .mutualFriends(mutualIds)
                                    .reason("Bạn chung")
                                    .build();
                        })
                        .toList();

                if (!fofRecommendations.isEmpty()) {
                    return fofRecommendations;
                }
            }
        }

        // Cold-start fallback when user has 0 friends or 0 friends-of-friends candidates
        if (owners.isEmpty()) {
            List<String> popularIds = friendshipRepository.findPopularUserIds(
                    FriendStatus.ACCEPTED, org.springframework.data.domain.PageRequest.of(0, 20));
            if (popularIds != null && !popularIds.isEmpty()) {
                List<String> candidateIds = popularIds.stream()
                        .filter(id -> id != null && !excludedUserIds.contains(id))
                        .limit(10)
                        .toList();
                if (!candidateIds.isEmpty()) {
                    Map<String, AuthClient.AuthUserResponse> profiles = authClient.getProfiles(candidateIds)
                            .stream()
                            .filter(p -> p != null && p.getId() != null)
                            .collect(Collectors.toMap(AuthClient.AuthUserResponse::getId, Function.identity(), (a, b) -> a));
                    List<RecommendationDTO> popularRecs = candidateIds.stream()
                            .filter(profiles::containsKey)
                            .map(id -> RecommendationDTO.builder()
                                    .user(profiles.get(id).toUserDTO())
                                    .mutualFriends(List.of())
                                    .reason("Gợi ý kết bạn")
                                    .build())
                            .toList();
                    if (!popularRecs.isEmpty()) {
                        return popularRecs;
                    }
                }
            }
        }

        String bearer = getCurrentBearerHeader();
        if (bearer == null || bearer.isBlank()) {
            return List.of();
        }
        try {
            Map<String, AuthClient.AuthUserResponse> collected = new java.util.LinkedHashMap<>();
            for (String probe : List.of("a", "e", "i", "o", "u")) {
                List<AuthClient.AuthUserResponse> discovered = authClient.searchUsers(bearer, probe);
                if (discovered != null) {
                    for (AuthClient.AuthUserResponse u : discovered) {
                        if (u != null && u.getId() != null && !excludedUserIds.contains(u.getId())) {
                            collected.putIfAbsent(u.getId(), u);
                            if (collected.size() >= 10) break;
                        }
                    }
                }
                if (collected.size() >= 10) break;
            }
            return collected.values().stream()
                    .limit(10)
                    .map(u -> RecommendationDTO.builder()
                            .user(u.toUserDTO())
                            .mutualFriends(List.of())
                            .reason("Gợi ý kết bạn")
                            .build())
                    .toList();
        } catch (Exception e) {
            log.warn("Cold-start discovery fallback failed: {}", e.getMessage());
            return List.of();
        }
    }

    public List<UserDTO> searchUsers(String keyword) {
        if (keyword == null || keyword.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String currentUserId = getCurrentUserId();
        String bearer = getCurrentBearerHeader();
        if (bearer == null || bearer.isBlank()) {
            return Collections.emptyList();
        }

        try {
            List<AuthClient.AuthUserResponse> found = authClient.searchUsers(bearer, keyword.trim());
            if (found == null || found.isEmpty()) {
                return Collections.emptyList();
            }

            Set<String> friendIds = friendshipRepository.findByUserIdAndStatus(currentUserId, FriendStatus.ACCEPTED)
                    .stream()
                    .map(Friendship::getFriendId)
                    .collect(Collectors.toSet());

            Map<String, FriendRequest> pendingByPeer = new HashMap<>();
            List<FriendRequest> pendingList = friendRequestRepository.findAllInvolvingUserByStatus(
                    currentUserId, RequestStatus.PENDING
            );
            if (pendingList != null) {
                for (FriendRequest r : pendingList) {
                    String peerId = currentUserId.equals(r.getSenderId()) ? r.getReceiverId() : r.getSenderId();
                    if (peerId != null) {
                        pendingByPeer.put(peerId, r);
                    }
                }
            }

            Set<String> blockedByMe = new HashSet<>();
            Set<String> blockedMe = new HashSet<>();
            List<BlockedUser> blocks = blockedUserRepository.findAllInvolvingUser(currentUserId);
            if (blocks != null) {
                for (BlockedUser b : blocks) {
                    if (currentUserId.equals(b.getBlockerId())) {
                        blockedByMe.add(b.getBlockedId());
                    } else if (currentUserId.equals(b.getBlockedId())) {
                        blockedMe.add(b.getBlockerId());
                    }
                }
            }

            return found.stream()
                    .filter(Objects::nonNull)
                    .filter(u -> u.getId() != null && !currentUserId.equals(u.getId()))
                    .filter(u -> !blockedMe.contains(u.getId())) // Hide users who blocked current user
                    .map(u -> {
                        UserDTO dto = u.toUserDTO();
                        dto.setStatus(resolveStatus(u.getId(), currentUserId, friendIds, pendingByPeer, blockedByMe));
                        return dto;
                    })
                    .toList();
        } catch (Exception e) {
            log.error("Error searching users", e);
            return Collections.emptyList();
        }
    }

    private FriendStatusDTO resolveStatus(String targetId,
                                          String currentUserId,
                                          Set<String> friendIds,
                                          Map<String, FriendRequest> pendingByPeer,
                                          Set<String> blockedByMe) {
        if (blockedByMe.contains(targetId)) {
            return FriendStatusDTO.builder()
                    .userId(targetId)
                    .status("BLOCKED")
                    .canSendRequest(false)
                    .build();
        }
        if (friendIds.contains(targetId)) {
            return FriendStatusDTO.builder()
                    .userId(targetId)
                    .status("ARE_FRIENDS")
                    .canSendRequest(false)
                    .build();
        }
        FriendRequest pending = pendingByPeer.get(targetId);
        if (pending != null) {
            String status = currentUserId.equals(pending.getSenderId()) ? "PENDING_REQUEST" : "PENDING_RECEIVED";
            return FriendStatusDTO.builder()
                    .userId(targetId)
                    .status(status)
                    .canSendRequest(false)
                    .requestId(pending.getId())
                    .build();
        }
        return FriendStatusDTO.builder()
                .userId(targetId)
                .status("NOT_FRIENDS")
                .canSendRequest(true)
                .build();
    }
}
