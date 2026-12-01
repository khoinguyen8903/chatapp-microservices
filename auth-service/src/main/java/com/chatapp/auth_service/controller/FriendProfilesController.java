package com.chatapp.auth_service.controller;

import com.chatapp.auth_service.dto.UserResponse;
import com.chatapp.auth_service.repository.UserRepository;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
public class FriendProfilesController {
    private final UserRepository users;

    public FriendProfilesController(UserRepository users) { this.users = users; }

    @PostMapping("/internal/friend-profiles")
    public List<UserResponse> profiles(@RequestBody List<String> ids) {
        return users.findAllById(ids).stream()
                .map(user -> new UserResponse(user.getId(), user.getUsername(), user.getFullName(), user.getAvatarUrl()))
                .toList();
    }
}
