package com.chatapp.auth_service.controller;

import com.chatapp.auth_service.dto.LoginRequest;
import com.chatapp.auth_service.dto.LoginResponse;
import com.chatapp.auth_service.dto.RegisterRequest;
import com.chatapp.auth_service.dto.UserProfileResponse;
import com.chatapp.auth_service.entity.User;
import com.chatapp.auth_service.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.security.Principal;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService svc;

    @Value("${app.frontend-url:http://localhost:3000}")
    private String frontendUrl;

    public AuthController(AuthService svc) {
        this.svc = svc;
    }

    @io.swagger.v3.oas.annotations.security.SecurityRequirements
    @PostMapping("/register")
    public ResponseEntity<?> register(@Valid @RequestBody RegisterRequest req) {
        String userId = svc.register(req);
        return ResponseEntity.ok(Map.of("userId", userId));
    }

    @io.swagger.v3.oas.annotations.security.SecurityRequirements
    @PostMapping("/login")
    public ResponseEntity<LoginResponse> login(@Valid @RequestBody LoginRequest req) {
        LoginResponse res = svc.login(req);
        return ResponseEntity.ok(res);
    }

    @GetMapping("/me")
    public ResponseEntity<?> me() {
        // Returns full user profile for authenticated user
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) return ResponseEntity.status(401).build();
        
        String userId = String.valueOf(auth.getPrincipal());
        User user = svc.getProfile(userId);
        
        // Return full user profile including avatarUrl
        return ResponseEntity.ok(Map.of(
            "userId", user.getId(),
            "username", user.getUsername(),
            "fullName", user.getFullName(),
            "email", user.getEmail(),
            "phone", user.getPhone() != null ? user.getPhone() : "",
            "bio", user.getBio() != null ? user.getBio() : "",
            "avatarUrl", user.getAvatarUrl() != null ? user.getAvatarUrl() : "",
            "isActive", user.getIsActive()
        ));
    }

    // API kiểm tra user tồn tại & trả về ID (Dùng khi tìm kiếm để tạo chat mới)
    @io.swagger.v3.oas.annotations.security.SecurityRequirements
    @GetMapping("/check/{username}")
    public ResponseEntity<?> checkUserExists(@PathVariable String username) {
        // Gọi hàm tìm user (trả về entity User đầy đủ)
        User user = svc.findUserByUsername(username);

        if (user != null) {
            // Trả về JSON: { "exists": true, "userId": "...", "username": "..." }
            return ResponseEntity.ok(Map.of(
                    "exists", true,
                    "userId", user.getId(),       // ID thật (UUID) để dùng cho Topic chat
                    "username", user.getUsername() // Tên chuẩn trong DB
            ));
        } else {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
        }
    }

    // --- MỚI THÊM: API lấy thông tin user theo ID ---
    // API này giúp Frontend đổi UUID (ví dụ: 56f9...) thành tên hiển thị (ví dụ: admin)
    @GetMapping("/users/{userId}")
    public ResponseEntity<UserProfileResponse> getUserById(@PathVariable String userId, Principal caller) {
        User user = svc.findUserById(userId);

        if (user != null) {
            // Use DTO to prevent Jackson circular reference
            UserProfileResponse response = svc.mapToProfileResponse(user, caller.getName());
            return ResponseEntity.ok(response);
        } else {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
        }
    }

    // --- EMAIL VERIFICATION ENDPOINTS ---
    @io.swagger.v3.oas.annotations.security.SecurityRequirements
    @GetMapping("/verify")
    public ResponseEntity<Void> verifyEmail(@RequestParam("token") String token) {
        
        try {
            svc.verifyEmail(token);
            
            // Success: redirect to frontend login page with verified=true
            String redirectUrl = frontendUrl + "/login?verified=true";
            System.out.println("✅ Email verified successfully. Redirecting to: " + redirectUrl);
            
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(URI.create(redirectUrl))
                    .build();
                    
        } catch (com.chatapp.auth_service.exception.AccountProblem problem) {
            throw problem;
        } catch (IllegalArgumentException e) {
            // Failure: redirect to frontend login page with error parameter
            String redirectUrl = frontendUrl + "/login?error=verification_failed";
            System.err.println("❌ Email verification failed: " + e.getMessage());
            System.err.println("   Redirecting to: " + redirectUrl);
            
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(URI.create(redirectUrl))
                    .build();
        } catch (Exception e) {
            // Catch any unexpected errors
            String redirectUrl = frontendUrl + "/login?error=verification_failed";
            System.err.println("❌ Unexpected error during verification: " + e.getMessage());
            e.printStackTrace();
            System.err.println("   Redirecting to: " + redirectUrl);
            
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(URI.create(redirectUrl))
                    .build();
        }
    }

    @io.swagger.v3.oas.annotations.security.SecurityRequirements
    @PostMapping("/resend-verification")
    public ResponseEntity<?> resendVerificationEmail(@RequestBody Map<String, String> request) {
        try {
            String email = request.get("email");
            if (email == null || email.isEmpty()) {
                throw new IllegalArgumentException("Email is required");
            }
            svc.resendVerificationEmail(email);
            return ResponseEntity.ok(Map.of(
                "success", true,
                "message", "Verification email resent successfully"
            ));
        } catch (IllegalArgumentException e) {
            throw e;
        }
    }
}