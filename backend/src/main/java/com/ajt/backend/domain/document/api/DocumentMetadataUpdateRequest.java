package com.ajt.backend.domain.document.api;

/** 원본문서의 카테고리와 공간을 바꾸는 요청입니다. 둘 다 필수입니다. */
public record DocumentMetadataUpdateRequest(
        Long documentCategoryId,
        String scopeKey
) {
}
