package com.ajt.backend.domain.document.api;

import java.time.Instant;
import java.util.List;

/** 같은 자료로 보이는 후보입니다. */
public record SimilarDocumentListResponse(List<Item> items) {

    /** @param match {@code same_file}(내용이 같음), {@code same_name}(버전 표시만 다름), {@code similar_name} */
    public record Item(
            String documentId,
            String originalFileName,
            String match,
            int versionNo,
            String status,
            Instant updatedAt
    ) {
    }
}
