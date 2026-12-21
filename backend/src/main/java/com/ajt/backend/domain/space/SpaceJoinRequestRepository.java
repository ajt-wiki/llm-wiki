package com.ajt.backend.domain.space;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SpaceJoinRequestRepository extends JpaRepository<SpaceJoinRequest, Long> {

    /** 잠그기 전에 누구의 어느 공간 요청인지만 읽는다. 엔티티를 읽어 두면 잠근 뒤에도 옛 상태를 본다. */
    @Query("select r.scopeKey as scopeKey, r.memberId as memberId from SpaceJoinRequest r where r.id = :id")
    Optional<Target> findTarget(@Param("id") long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from SpaceJoinRequest r where r.id = :id")
    Optional<SpaceJoinRequest> findByIdForUpdate(@Param("id") long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from SpaceJoinRequest r where r.scopeKey = :scopeKey and r.memberId = :memberId")
    Optional<SpaceJoinRequest> findByScopeKeyAndMemberIdForUpdate(
            @Param("scopeKey") String scopeKey, @Param("memberId") long memberId);

    List<SpaceJoinRequest> findAllByMemberId(Long memberId);

    List<SpaceJoinRequest> findAllByScopeKeyAndStatusOrderByCreatedAtAsc(String scopeKey, SpaceJoinRequestStatus status);

    long countByStatus(SpaceJoinRequestStatus status);

    /** 이 사람이 관리하는 공간에 온, 기다리는 요청 수. */
    @Query("""
            select count(r) from SpaceJoinRequest r
            where r.status = com.ajt.backend.domain.space.SpaceJoinRequestStatus.PENDING
              and r.scopeKey in (select s.scopeKey from SpaceMember s
                  where s.memberId = :memberId and s.role = com.ajt.backend.domain.space.SpaceRole.MANAGER)
            """)
    long countPendingManagedBy(@Param("memberId") long memberId);

    /** 공간마다 기다리는 요청 수. [scopeKey, count] */
    @Query("""
            select r.scopeKey, count(r) from SpaceJoinRequest r
            where r.status = com.ajt.backend.domain.space.SpaceJoinRequestStatus.PENDING and r.scopeKey in :scopeKeys
            group by r.scopeKey
            """)
    List<Object[]> countPendingByScopeKey(@Param("scopeKeys") Collection<String> scopeKeys);

    @Query("""
            select count(r) from SpaceJoinRequest r
            where r.memberId = :memberId
              and r.status <> com.ajt.backend.domain.space.SpaceJoinRequestStatus.PENDING and r.resultSeenAt is null
            """)
    long countUnseenResults(@Param("memberId") long memberId);

    /** 같은 트랜잭션에서 다시 읽어도 본 것으로 보이게 읽어 둔 요청을 비운다. */
    @Modifying(clearAutomatically = true)
    @Query("""
            update SpaceJoinRequest r set r.resultSeenAt = :now
            where r.memberId = :memberId
              and r.status <> com.ajt.backend.domain.space.SpaceJoinRequestStatus.PENDING and r.resultSeenAt is null
            """)
    int markResultsSeen(@Param("memberId") long memberId, @Param("now") Instant now);

    @Modifying
    @Query("delete from SpaceJoinRequest r where r.scopeKey = :scopeKey")
    void deleteAllInScope(@Param("scopeKey") String scopeKey);

    @Modifying
    @Query("""
            delete from SpaceJoinRequest r
            where r.memberId = :memberId and r.status = com.ajt.backend.domain.space.SpaceJoinRequestStatus.PENDING
            """)
    int deletePendingOf(@Param("memberId") long memberId);

    /** 누구의 어느 공간 요청인지. */
    interface Target {
        String getScopeKey();

        Long getMemberId();
    }
}
