package com.ajt.backend.domain.wiki.api;

import java.util.List;

/**
 * 공간의 관리자 대화 한 쪽입니다. 1쪽이 가장 최근이고, 한 쪽 안의 {@code items} 는 오래된 것부터 시간순이다.
 * 화면은 1쪽을 그린 뒤 더 오래된 쪽을 위에 붙인다.
 */
public record WikiChatMessageListResponse(
        List<WikiChatMessageResponse> items,
        int page,
        int size,
        long totalCount,
        int totalPages
) {

    public WikiChatMessageListResponse {
        items = List.copyOf(items);
    }
}
