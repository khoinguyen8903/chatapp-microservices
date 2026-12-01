package com.chatapp.friend_service.repository;

import com.chatapp.friend_service.entity.FriendRequest;
import com.chatapp.friend_service.enums.RequestStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface FriendRequestRepository extends JpaRepository<FriendRequest, String> {

    Optional<FriendRequest> findBySenderIdAndReceiverId(String senderId, String receiverId);

    List<FriendRequest> findByReceiverIdAndStatus(String receiverId, RequestStatus status);

    List<FriendRequest> findBySenderIdAndStatus(String senderId, RequestStatus status);

    void deleteById(String requestId);

    boolean existsBySenderIdAndReceiverId(String senderId, String receiverId);

    @Query("select r from FriendRequest r where ((r.senderId = :u1 and r.receiverId = :u2) or (r.senderId = :u2 and r.receiverId = :u1)) and r.status = :status")
    List<FriendRequest> findBetweenUsersByStatus(@Param("u1") String u1,
                                                 @Param("u2") String u2,
                                                 @Param("status") RequestStatus status);

    @Query("select r from FriendRequest r where (r.senderId = :userId or r.receiverId = :userId) and r.status = :status")
    List<FriendRequest> findAllInvolvingUserByStatus(@Param("userId") String userId,
                                                     @Param("status") RequestStatus status);

    @Modifying
    @Query("delete from FriendRequest r where (r.senderId = :u1 and r.receiverId = :u2) or (r.senderId = :u2 and r.receiverId = :u1)")
    void deleteAllBetweenUsers(@Param("u1") String u1, @Param("u2") String u2);

    @Modifying
    @Query("delete from FriendRequest r where ((r.senderId = :u1 and r.receiverId = :u2) or (r.senderId = :u2 and r.receiverId = :u1)) and r.status <> :status")
    void deleteBetweenUsersWhereStatusNot(@Param("u1") String u1,
                                          @Param("u2") String u2,
                                          @Param("status") RequestStatus status);
}
