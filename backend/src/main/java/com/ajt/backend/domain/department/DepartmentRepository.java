package com.ajt.backend.domain.department;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 부서 데이터를 조회하는 저장소입니다.
 * 회원가입용 부서 목록과 관리자 부서 관리 API가 같은 부서 테이블을 사용합니다.
 */
public interface DepartmentRepository extends JpaRepository<Department, Long> {

    List<Department> findAllByOrderByNameAsc();

    boolean existsByName(String name);

    boolean existsByNameAndIdNot(String name, Long id);

    /**
     * 부서마다 소속된 사람 수입니다. 지울 수 있는지({@code MemberRepository#existsByDepartment_Id})와
     * 같은 기준이라 가입 신청 중인 사람과 쉬는 계정도 센다. 사람이 없는 부서는 결과에 없다.
     */
    @Query("select m.department.id as departmentId, count(m) as memberCount from Member m group by m.department.id")
    List<MemberCount> countMembersByDepartment();

    /** 한 부서에 소속된 사람 수입니다. {@link #countMembersByDepartment()}와 같은 기준이다. */
    @Query("select count(m) from Member m where m.department.id = :departmentId")
    long countMembers(@Param("departmentId") Long departmentId);

    interface MemberCount {
        Long getDepartmentId();

        long getMemberCount();
    }
}
