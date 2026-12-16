package com.ajt.backend.domain.activity;

import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Page;

public record ActivityLogListResponse(List<Item> items, int page, int size, long totalCount) {

    /** @param action {@link ActivityAction} 의 소문자 값 */
    public record Item(
            String activityId,
            String action,
            String actorName,
            String scopeKey,
            String spaceName,
            String target,
            String detail,
            Instant createdAt
    ) {
    }

    static ActivityLogListResponse from(Page<ActivityLog> logs) {
        return new ActivityLogListResponse(
                logs.map(log -> new Item(
                        String.valueOf(log.id()), log.action().name().toLowerCase(), log.actorName(),
                        log.scopeKey(), log.spaceName(), log.target(), log.detail(), log.createdAt())).getContent(),
                logs.getNumber() + 1, logs.getSize(), logs.getTotalElements());
    }
}
