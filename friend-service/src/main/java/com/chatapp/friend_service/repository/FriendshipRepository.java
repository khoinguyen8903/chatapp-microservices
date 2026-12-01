package com.chatapp.friend_service.repository;

import com.chatapp.friend_service.entity.Friendship;
import com.chatapp.friend_service.enums.FriendStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface FriendshipRepository extends JpaRepository<Friendship, String> {

    interface FriendPairProjection {
        String getFriendId();
        String getOwnerId();
    }

    @Query("select distinct f.friendId from Friendship f where f.userId in :owners and f.status = :status")
    List<String> findFriendIdsForOwners(@Param("owners") List<String> owners,
                                        @Param("status") FriendStatus status);

    @Query("select f.friendId as friendId, f.userId as ownerId from Friendship f where f.userId in :owners and f.status = :status")
    List<FriendPairProjection> findFriendPairsForOwners(@Param("owners") List<String> owners,
                                                        @Param("status") FriendStatus status);

    @Query("select f.userId from Friendship f where f.status = :status group by f.userId order by count(f.friendId) desc")
    List<String> findPopularUserIds(@Param("status") FriendStatus status, org.springframework.data.domain.Pageable pageable);

    Optional<Friendship> findByUserIdAndFriendId(String userId, String friendId);

    List<Friendship> findByUserIdAndStatus(String userId, FriendStatus status);

    List<Friendship> findByFriendIdAndStatus(String friendId, FriendStatus status);

    void deleteByUserIdAndFriendId(String userId, String friendId);

    boolean existsByUserIdAndFriendId(String userId, String friendId);
}
