package com.ajt.backend.domain.department.dto;

import com.ajt.backend.domain.department.Department;

/**
 * 부서 관리 화면에서 사용하는 부서 한 건의 응답입니다.
 *
 * @param memberCount 소속된 사람 수. 0이어야 지울 수 있다. 화면이 직원 목록 앞쪽만 세면 틀리므로 서버가 센다
 */
public record DepartmentResponse(
        String departmentId,
        String name,
        long memberCount
) {
    public static DepartmentResponse from(Department department, long memberCount) {
        return new DepartmentResponse(
                String.valueOf(department.getId()),
                department.getName(),
                memberCount
        );
    }
}
