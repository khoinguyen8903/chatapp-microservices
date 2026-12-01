package com.chatapp.friend_service.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BlockedUserDTO {

    private String id;
    private String userId;
    private String blockedUserId;
    private String blockedUsername;
    private String blockedFullName;
    private String blockedAvatarUrl;
    private String reason;
    private LocalDateTime createdAt;
}
