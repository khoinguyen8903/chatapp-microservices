package com.chatapp.friend_service.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FriendStatusDTO {

    private String userId;
    private String status; // SELF, NOT_FRIENDS, PENDING_REQUEST, PENDING_RECEIVED, ARE_FRIENDS, BLOCKED
    private boolean canSendRequest;
    private String requestId;

    public FriendStatusDTO(String userId, String status, boolean canSendRequest) {
        this.userId = userId;
        this.status = status;
        this.canSendRequest = canSendRequest;
    }
}
