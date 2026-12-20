package com.ajt.backend.domain.department.dto;

import com.ajt.backend.domain.department.Department;
import java.util.List;
import java.util.Map;

/**
 * 부서 목록 조회 응답입니다.
 * 부서는 많지 않은 기준 데이터라 페이지 없이 items 배열로만 반환합니다.
 */
public record DepartmentListResponse(
        List<DepartmentResponse> items
) {
    /** @param memberCounts 부서 번호별 소속된 사람 수. 없으면 0명이다 */
    public static DepartmentListResponse from(List<Department> departments, Map<Long, Long> memberCounts) {
        return new DepartmentListResponse(departments.stream()
                .map(department -> DepartmentResponse.from(
                        department, memberCounts.getOrDefault(department.getId(), 0L)))
                .toList());
    }
}
