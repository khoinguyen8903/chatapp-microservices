package com.chatapp.auth_service.repository;

import com.chatapp.auth_service.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, String> {
    Optional<User> findByUsername(String username);
    boolean existsByUsername(String username);
    Optional<User> findByEmail(String email);
    boolean existsByEmail(String email);
    Optional<User> findByVerificationToken(String token);
    
    default List<User> searchUsers(String query) {
        return findByIsActiveTrueAndUsernameContainingIgnoreCaseOrderByUsernameAsc(query, Pageable.ofSize(20));
    }

    List<User> findByIsActiveTrueAndUsernameContainingIgnoreCaseOrderByUsernameAsc(String query, Pageable page);
}
