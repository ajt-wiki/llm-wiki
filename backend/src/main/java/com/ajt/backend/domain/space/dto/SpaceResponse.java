package com.ajt.backend.domain.space.dto;

/**
 * 공간 관리 화면의 한 줄입니다.
 *
 * @param myRole    내 역할({@code manager}·{@code member}). 들어가 있지 않으면 {@code null}
 * @param canManage 이 공간의 자료를 고칠 수 있는지. 전체 공개 공간은 최고관리자가 관리한다
 */
public record SpaceResponse(
        String scopeKey,
        String name,
        String myRole,
        boolean canManage,
        long memberCount,
        long managerCount
) {
}
