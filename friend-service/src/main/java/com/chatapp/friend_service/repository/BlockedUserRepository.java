package com.chatapp.friend_service.repository;

import com.chatapp.friend_service.entity.BlockedUser;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface BlockedUserRepository extends JpaRepository<BlockedUser, String> {

    Optional<BlockedUser> findByBlockerIdAndBlockedId(String blockerId, String blockedId);

    List<BlockedUser> findByBlockerId(String blockerId);

    List<BlockedUser> findByBlockedId(String blockedId);

    void deleteByBlockerIdAndBlockedId(String blockerId, String blockedId);

    boolean existsByBlockerIdAndBlockedId(String blockerId, String blockedId);

    @Query("select count(b) > 0 from BlockedUser b where (b.blockerId = :u1 and b.blockedId = :u2) or (b.blockerId = :u2 and b.blockedId = :u1)")
    boolean existsBlockBetween(@Param("u1") String u1, @Param("u2") String u2);

    @Query("select b from BlockedUser b where b.blockerId = :userId or b.blockedId = :userId")
    List<BlockedUser> findAllInvolvingUser(@Param("userId") String userId);
}
