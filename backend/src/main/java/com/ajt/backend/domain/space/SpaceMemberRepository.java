package com.ajt.backend.domain.space;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SpaceMemberRepository extends JpaRepository<SpaceMember, SpaceMemberId> {

    List<SpaceMember> findAllByMemberId(Long memberId);

    List<SpaceMember> findAllByMemberIdIn(Collection<Long> memberIds);

    List<SpaceMember> findAllByScopeKey(String scopeKey);

    List<SpaceMember> findAllByScopeKeyIn(Collection<String> scopeKeys);

    Optional<SpaceMember> findByScopeKeyAndMemberId(String scopeKey, Long memberId);

    boolean existsByMemberIdAndRole(Long memberId, SpaceRole role);

    /** 공간들의 관리자 행을 공간·사람 순으로 잠급니다. 둘이 함께 마지막 관리자를 빼지 못하게 한다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select m from SpaceMember m
            where m.scopeKey in :scopeKeys and m.role = com.ajt.backend.domain.space.SpaceRole.MANAGER
            order by m.scopeKey, m.memberId
            """)
    List<SpaceMember> lockManagersIn(@Param("scopeKeys") Collection<String> scopeKeys);

    @Modifying
    @Query("delete from SpaceMember m where m.scopeKey = :scopeKey")
    void deleteAllInScope(@Param("scopeKey") String scopeKey);
}
