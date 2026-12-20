package com.ajt.backend.domain.space.dto;

import com.ajt.backend.domain.space.SpaceJoinRequest;
import java.time.Instant;

/**
 * 들어가기 요청 하나입니다. 요청한 사람에게 돌려준다.
 *
 * @param status         {@code pending}·{@code approved}·{@code rejected}
 * @param decidedByName  승인·거절한 사람 이름. 기다리는 동안은 {@code null}. 누구에게 물을지 알려 준다
 */
public record SpaceJoinRequestResponse(
        String requestId,
        String scopeKey,
        String status,
        String reason,
        Instant requestedAt,
        Instant decidedAt,
        String decidedByName
) {
    public static SpaceJoinRequestResponse of(SpaceJoinRequest request, String decidedByName) {
        return new SpaceJoinRequestResponse(
                String.valueOf(request.id()),
                request.scopeKey(),
                request.status().apiValue(),
                request.reason(),
                request.createdAt(),
                request.decidedAt(),
                decidedByName);
    }
}
