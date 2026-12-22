package com.ajt.backend.domain.space.dto;

/**
 * 공간 관리 화면의 한 줄입니다.
 *
 * @param myRole    내 역할({@code manager}·{@code member}). 들어가 있지 않으면 {@code null}
 * @param canManage 이 공간의 자료를 고칠 수 있는지. 전체 공개 공간은 최고관리자가 관리한다
 * @param hidden    들어가 있지 않은 직원의 「공간 찾기」에서 숨겼는지
 * @param joinRequestCount 기다리는 들어가기 요청 수. 승인할 수 있는 사람(그 공간 관리자·최고관리자)에게만 센다
 */
public record SpaceResponse(
        String scopeKey,
        String name,
        String myRole,
        boolean canManage,
        long memberCount,
        long managerCount,
        boolean hidden,
        long joinRequestCount
) {
}
