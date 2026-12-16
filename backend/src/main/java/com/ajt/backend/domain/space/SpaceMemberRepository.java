package com.ajt.backend.domain.space;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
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

    @Modifying
    @Query("delete from SpaceMember m where m.scopeKey = :scopeKey")
    void deleteAllInScope(@Param("scopeKey") String scopeKey);
}
