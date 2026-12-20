package com.ajt.backend.domain.member;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 회원 계정을 조회하는 저장소입니다.
 * 인증, 사용자 관리, 가입 신청 승인/거절 기능에서 같은 회원 데이터를 사용합니다.
 */
public interface MemberRepository extends JpaRepository<Member, Long>, JpaSpecificationExecutor<Member> {

    Optional<Member> findByEmail(String email);

    boolean existsByEmployeeNo(String employeeNo);

    boolean existsByDepartment_Id(Long departmentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Member m where m.id = :id")
    Optional<Member> findByIdForUpdate(@Param("id") long id);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select m from Member m where m.id = :id")
    Optional<Member> findByIdForShare(@Param("id") long id);

    /**
     * 지금 일할 수 있는 최고관리자들과 고칠 사람을 한꺼번에 번호순으로 잠급니다. 두 최고관리자가 동시에 서로를
     * 해제하면 한쪽이 기다렸다가 자기가 이미 해제된 것을 보게 된다.
     *
     * <p>고칠 사람을 따로 나중에 잠그면, 공간 삭제가 관리자들을 번호순으로 잠그는 것과 순서가 엇갈려 서로 멈출 수
     * 있다(고칠 사람보다 번호가 큰 최고관리자가 그 공간의 관리자일 때). 한 번에 번호순으로 잠가 순서를 하나로 맞춘다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select m from Member m
            where m.id = :memberId
               or (m.role = com.ajt.backend.domain.member.Role.SUPER_ADMIN
                   and m.signupStatus = com.ajt.backend.domain.member.SignupStatus.APPROVED
                   and m.accountStatus = com.ajt.backend.domain.member.AccountStatus.ACTIVE)
            order by m.id
            """)
    List<Member> lockActiveSuperAdminsAnd(@Param("memberId") long memberId);

    /** 공간의 관리자들을 번호순으로 잠급니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select m from Member m
            where m.id in (select s.memberId from SpaceMember s
                where s.scopeKey = :scopeKey and s.role = com.ajt.backend.domain.space.SpaceRole.MANAGER)
            order by m.id
            """)
    List<Member> lockManagersOf(@Param("scopeKey") String scopeKey);
}
