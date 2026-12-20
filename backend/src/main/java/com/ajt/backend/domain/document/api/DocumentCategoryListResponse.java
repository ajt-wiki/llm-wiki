package com.ajt.backend.domain.document.api;

import com.ajt.backend.domain.document.model.DocumentCategory;
import java.util.List;
import java.util.Map;

/**
 * CAT-01 문서 카테고리 목록 응답입니다.
 * items 안에 조회된 카테고리들을 담아 프론트로 전달합니다.
 */
public record DocumentCategoryListResponse(
        List<DocumentCategoryResponse> items
) {

    /** @param documentCounts 카테고리 번호별 문서 수. 없으면 0개다 */
    public static DocumentCategoryListResponse from(List<DocumentCategory> categories, Map<Long, Long> documentCounts) {
        return new DocumentCategoryListResponse(
                categories.stream()
                        .map(category -> DocumentCategoryResponse.from(
                                category, documentCounts.getOrDefault(category.id(), 0L)))
                        .toList()
        );
    }
}
