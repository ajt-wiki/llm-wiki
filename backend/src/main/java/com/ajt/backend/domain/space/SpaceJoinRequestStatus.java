package com.ajt.backend.domain.space;

import java.util.Locale;

/** 들어가기 요청의 상태입니다. 취소한 요청은 남기지 않고 지운다. */
public enum SpaceJoinRequestStatus {
    PENDING,
    APPROVED,
    REJECTED;

    public String apiValue() {
        return name().toLowerCase(Locale.ROOT);
    }
}
