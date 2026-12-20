package com.ajt.backend.domain.space.dto;

import java.util.List;

/**
 * 공간 찾기의 한 줄입니다. 자료·위키·구성원 명단은 싣지 않는다.
 *
 * @param managers    로그인할 수 있는 관리자. 없으면 빈 목록이고 최고관리자가 요청을 처리한다
 * @param myStatus    {@code member}(들어가 있음)·{@code pending}(요청함)·{@code rejected}(지난 요청이 거절됨)·{@code none}
 * @param myRequest   가장 최근의 내 요청. 요청한 적이 없으면 {@code null}
 * @param canRequest  지금 들어가기를 요청할 수 있는지
 */
public record CompanySpaceResponse(
        String scopeKey,
        String name,
        List<SpaceManagerResponse> managers,
        long memberCount,
        String myStatus,
        SpaceJoinRequestResponse myRequest,
        boolean canRequest
) {
}
