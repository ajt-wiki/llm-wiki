package com.ajt.backend.domain.document.api;

import com.ajt.backend.domain.document.model.DocumentCategory;

/**
 * CAT-01~03 응답 DTO입니다.
 * DB의 숫자 ID는 프론트에서 안전하게 쓰기 쉽도록 문자열로 내려줍니다.
 *
 * @param documentCount 이 카테고리의 문서 수. 0이어야 지울 수 있다. 화면이 문서 목록 앞쪽만 세면 틀리므로 서버가 센다
 */
public record DocumentCategoryResponse(
        String categoryId,
        String scopeKey,
        String name,
        String description,
        long documentCount
) {

    public static DocumentCategoryResponse from(DocumentCategory category, long documentCount) {
        return new DocumentCategoryResponse(
                String.valueOf(category.id()),
                category.scopeKey(),
                category.name(),
                category.description(),
                documentCount
        );
    }
}
