package com.ajt.backend.domain.document.api;

import java.time.Instant;
import java.util.List;

/**
 * 「지운 자료」 목록입니다. 관리하는 공간에서 지운 자료만 보인다. 최근에 지운 것이 먼저다.
 *
 * <p>지운 자료는 {@code purgeAt} 까지 되살릴 수 있고, 그 뒤에는 지난 버전까지 파일째 지워진다.
 */
public record DeletedDocumentListResponse(List<Item> items) {

    public record Item(
            String documentId,
            String originalFileName,
            String mimeType,
            long fileSize,
            int versionNo,
            String documentCategoryName,
            String scopeKey,
            String spaceName,
            DocumentUploaderResponse deletedBy,
            Instant deletedAt,
            Instant purgeAt
    ) {
    }
}
