package com.ajt.backend.domain.wiki.api;

import java.util.List;

/** 위키 본문 검색 결과 한 쪽입니다. 앞 쪽일수록 더 잘 맞는다. */
public record WikiSearchListResponse(
        List<WikiSearchResultResponse> items,
        int page,
        int size,
        long totalCount,
        int totalPages
) {

    public WikiSearchListResponse {
        items = List.copyOf(items);
    }
}
