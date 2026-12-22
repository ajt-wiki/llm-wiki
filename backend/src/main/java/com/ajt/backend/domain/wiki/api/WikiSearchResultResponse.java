package com.ajt.backend.domain.wiki.api;

import java.time.Instant;

/**
 * 위키 본문 검색 결과 한 건입니다.
 *
 * <p>{@code section} 은 찾은 부분의 제목 경로(「이월」, 「신청 > 기한」)이고, 위키 맨 앞이거나 제목에만
 * 맞았으면 비어 있다. {@code snippet} 은 찾은 말 둘레의 본문을 마크다운 기호 없이 줄인 것이고, 제목에만
 * 맞았으면 위키 요약이다.
 */
public record WikiSearchResultResponse(
        String wikiId,
        String title,
        String scopeKey,
        String spaceName,
        String section,
        String snippet,
        Instant updatedAt
) {
}
