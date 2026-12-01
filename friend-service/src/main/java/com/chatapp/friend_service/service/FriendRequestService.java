package com.chatapp.friend_service.service;

import com.chatapp.friend_service.client.AuthClient;
import com.chatapp.friend_service.client.NotificationClient;
import com.chatapp.friend_service.dto.FriendRequestDTO;
import com.chatapp.friend_service.dto.FriendResponseDTO;
import com.chatapp.friend_service.entity.FriendRequest;
import com.chatapp.friend_service.entity.Friendship;
import com.chatapp.friend_service.enums.FriendStatus;
import com.chatapp.friend_service.enums.RequestStatus;
import com.chatapp.friend_service.exception.AlreadyFriendsException;
import com.chatapp.friend_service.exception.FriendRequestNotFoundException;
import com.chatapp.friend_service.exception.InvalidFriendActionException;
import com.chatapp.friend_service.exception.RequestAlreadyExistsException;
import com.chatapp.friend_service.exception.UnauthorizedFriendActionException;
import com.chatapp.friend_service.exception.UserBlockedException;
import com.chatapp.friend_service.exception.UserNotFoundException;
import com.chatapp.friend_service.repository.BlockedUserRepository;
import com.chatapp.friend_service.repository.FriendRequestRepository;
import com.chatapp.friend_service.repository.FriendshipRepository;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class FriendRequestService {

    private final FriendRequestRepository friendRequestRepository;
    private final FriendshipRepository friendshipRepository;
    private final BlockedUserRepository blockedUserRepository;
    private final AuthClient authClient;
    private final NotificationClient notificationClient;

    private String getCurrentUserId() {
        return SecurityContextHolder.getContext().getAuthentication().getPrincipal().toString();
    }

    private String getCurrentUserDisplayName() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getCredentials() instanceof String name && !name.isBlank()) {
            return name;
        }
        return null;
    }

    @Transactional
    public FriendResponseDTO sendFriendRequest(FriendRequestDTO requestDTO) {
        String senderId = getCurrentUserId();
        String receiverId = requestDTO.getReceiverId() != null ? requestDTO.getReceiverId().trim() : "";

        if (receiverId.isEmpty()) {
            throw new InvalidFriendActionException("Receiver ID is required");
        }
        if (senderId.equals(receiverId)) {
            throw new InvalidFriendActionException("Cannot send friend request to yourself");
        }

        log.info("Sending friend request from {} to {}", senderId, receiverId);

        AuthClient.AuthUserResponse receiverProfile;
        try {
            receiverProfile = authClient.getUserById(receiverId);
        } catch (FeignException.NotFound e) {
            throw new UserNotFoundException("Receiver user not found");
        } catch (Exception e) {
            throw new UserNotFoundException("Receiver user not found");
        }

        if (blockedUserRepository.existsByBlockerIdAndBlockedId(senderId, receiverId) ||
            blockedUserRepository.existsByBlockerIdAndBlockedId(receiverId, senderId)) {
            throw new UserBlockedException("Cannot send friend request - user is blocked");
        }

        if (friendshipRepository.existsByUserIdAndFriendId(senderId, receiverId) ||
            friendshipRepository.existsByUserIdAndFriendId(receiverId, senderId)) {
            throw new AlreadyFriendsException("You are already friends with this user");
        }

        if (!friendRequestRepository.findBetweenUsersByStatus(senderId, receiverId, RequestStatus.PENDING).isEmpty()) {
            throw new RequestAlreadyExistsException("Friend request already exists");
        }

        // Clean up any historical ACCEPTED / REJECTED rows so re-friending works cleanly
        friendRequestRepository.deleteBetweenUsersWhereStatusNot(senderId, receiverId, RequestStatus.PENDING);

        FriendRequest friendRequest = FriendRequest.builder()
                .senderId(senderId)
                .receiverId(receiverId)
                .status(RequestStatus.PENDING)
                .message(requestDTO.getMessage())
                .build();

        friendRequest = friendRequestRepository.save(friendRequest);

        String senderDisplay = getCurrentUserDisplayName();
        String requestId = friendRequest.getId();
        Map<String, Object> notification = new HashMap<>();
        notification.put("userId", receiverId);
        notification.put("type", "FRIEND_REQUEST");
        notification.put("senderName", senderDisplay != null ? senderDisplay : "Lời mời kết bạn");
        notification.put("title", "Lời mời kết bạn mới");
        notification.put("body", "Đã gửi cho bạn một lời mời kết bạn");
        notification.put("message", "You have received a new friend request");
        notification.put("data", Map.of(
                "requestId", requestId != null ? requestId : "",
                "senderId", senderId
        ));

        dispatchAfterCommit(() -> {
            try {
                notificationClient.sendNotification(notification);
            } catch (Exception e) {
                log.warn("Failed to send notification: {}", e.getMessage());
            }
        });

        Map<String, AuthClient.AuthUserResponse> profileMap = new HashMap<>();
        if (receiverProfile != null && receiverProfile.getId() != null) {
            profileMap.put(receiverProfile.getId(), receiverProfile);
        }
        return mapToResponseDTO(friendRequest, profileMap);
    }

    public List<FriendResponseDTO> getReceivedRequests() {
        String userId = getCurrentUserId();
        List<FriendRequest> requests = friendRequestRepository
                .findByReceiverIdAndStatus(userId, RequestStatus.PENDING);
        return enrichRequests(requests);
    }

    public List<FriendResponseDTO> getSentRequests() {
        String userId = getCurrentUserId();
        List<FriendRequest> requests = friendRequestRepository
                .findBySenderIdAndStatus(userId, RequestStatus.PENDING);
        return enrichRequests(requests);
    }

    @Transactional
    public void acceptRequest(String requestId) {
        String userId = getCurrentUserId();

        FriendRequest request = friendRequestRepository.findById(requestId)
                .orElseThrow(() -> new FriendRequestNotFoundException("Friend request not found"));

        if (!request.getReceiverId().equals(userId)) {
            throw new UnauthorizedFriendActionException("You are not authorized to accept this request");
        }

        if (request.getStatus() != RequestStatus.PENDING) {
            throw new RequestAlreadyExistsException("Friend request is no longer pending");
        }

        if (blockedUserRepository.existsByBlockerIdAndBlockedId(request.getSenderId(), request.getReceiverId()) ||
            blockedUserRepository.existsByBlockerIdAndBlockedId(request.getReceiverId(), request.getSenderId())) {
            throw new UserBlockedException("Cannot accept friend request - user is blocked");
        }

        request.setStatus(RequestStatus.ACCEPTED);
        friendRequestRepository.save(request);

        if (!friendshipRepository.existsByUserIdAndFriendId(request.getSenderId(), request.getReceiverId())) {
            Friendship friendship1 = Friendship.builder()
                    .userId(request.getSenderId())
                    .friendId(request.getReceiverId())
                    .status(FriendStatus.ACCEPTED)
                    .build();
            friendshipRepository.save(friendship1);
        }

        if (!friendshipRepository.existsByUserIdAndFriendId(request.getReceiverId(), request.getSenderId())) {
            Friendship friendship2 = Friendship.builder()
                    .userId(request.getReceiverId())
                    .friendId(request.getSenderId())
                    .status(FriendStatus.ACCEPTED)
                    .build();
            friendshipRepository.save(friendship2);
        }

        String receiverDisplay = getCurrentUserDisplayName();
        Map<String, Object> notification = new HashMap<>();
        notification.put("userId", request.getSenderId());
        notification.put("type", "FRIEND_ACCEPTED");
        notification.put("senderName", receiverDisplay != null ? receiverDisplay : "Kết bạn thành công");
        notification.put("title", "Đã chấp nhận kết bạn");
        notification.put("body", "Đã chấp nhận lời mời kết bạn của bạn");
        notification.put("message", "Your friend request has been accepted");
        notification.put("data", Map.of("friendId", request.getReceiverId()));

        dispatchAfterCommit(() -> {
            try {
                notificationClient.sendNotification(notification);
            } catch (Exception e) {
                log.warn("Failed to send notification: {}", e.getMessage());
            }
        });
    }

    @Transactional
    public void rejectRequest(String requestId) {
        String userId = getCurrentUserId();

        FriendRequest request = friendRequestRepository.findById(requestId)
                .orElseThrow(() -> new FriendRequestNotFoundException("Friend request not found"));

        if (!request.getReceiverId().equals(userId)) {
            throw new UnauthorizedFriendActionException("You are not authorized to reject this request");
        }

        if (request.getStatus() != RequestStatus.PENDING) {
            throw new RequestAlreadyExistsException("Friend request is no longer pending");
        }

        request.setStatus(RequestStatus.REJECTED);
        friendRequestRepository.save(request);
    }

    @Transactional
    public void cancelRequest(String requestId) {
        String userId = getCurrentUserId();

        FriendRequest request = friendRequestRepository.findById(requestId)
                .orElseThrow(() -> new FriendRequestNotFoundException("Friend request not found"));

        if (!request.getSenderId().equals(userId)) {
            throw new UnauthorizedFriendActionException("You are not authorized to cancel this request");
        }

        if (request.getStatus() != RequestStatus.PENDING) {
            throw new RequestAlreadyExistsException("Friend request is no longer pending");
        }

        friendRequestRepository.deleteById(requestId);
    }

    private List<FriendResponseDTO> enrichRequests(List<FriendRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        Set<String> userIds = new LinkedHashSet<>();
        for (FriendRequest req : requests) {
            if (req.getSenderId() != null) userIds.add(req.getSenderId());
            if (req.getReceiverId() != null) userIds.add(req.getReceiverId());
        }
        Map<String, AuthClient.AuthUserResponse> profiles = fetchProfileMap(new ArrayList<>(userIds));
        return requests.stream()
                .map(req -> mapToResponseDTO(req, profiles))
                .toList();
    }

    private Map<String, AuthClient.AuthUserResponse> fetchProfileMap(List<String> ids) {
        if (ids.isEmpty()) return Collections.emptyMap();
        try {
            List<AuthClient.AuthUserResponse> list = authClient.getProfiles(ids);
            if (list == null) return Collections.emptyMap();
            return list.stream()
                    .filter(p -> p != null && p.getId() != null)
                    .collect(Collectors.toMap(AuthClient.AuthUserResponse::getId, Function.identity(), (a, b) -> a));
        } catch (Exception e) {
            log.warn("Failed to batch-fetch user profiles for friend requests: {}", e.getMessage());
            return Collections.emptyMap();
        }
    }

    private FriendResponseDTO mapToResponseDTO(FriendRequest request,
                                               Map<String, AuthClient.AuthUserResponse> profiles) {
        AuthClient.AuthUserResponse sender = profiles.get(request.getSenderId());
        AuthClient.AuthUserResponse receiver = profiles.get(request.getReceiverId());

        return FriendResponseDTO.builder()
                .id(request.getId())
                .senderId(request.getSenderId())
                .senderUsername(sender != null ? sender.getUsername() : null)
                .senderFullName(sender != null ? sender.getFullName() : null)
                .senderAvatarUrl(sender != null ? sender.getAvatarUrl() : null)
                .receiverId(request.getReceiverId())
                .receiverUsername(receiver != null ? receiver.getUsername() : null)
                .receiverFullName(receiver != null ? receiver.getFullName() : null)
                .receiverAvatarUrl(receiver != null ? receiver.getAvatarUrl() : null)
                .status(request.getStatus())
                .message(request.getMessage())
                .createdAt(request.getCreatedAt())
                .build();
    }

    private void dispatchAfterCommit(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }
}
