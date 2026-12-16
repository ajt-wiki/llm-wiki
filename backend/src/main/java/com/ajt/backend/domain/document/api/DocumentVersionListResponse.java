package com.ajt.backend.domain.document.api;

import java.time.Instant;
import java.util.List;

/** 자료의 버전 목록입니다. 지금 버전이 맨 앞에 온다. */
public record DocumentVersionListResponse(List<Item> items) {

    public record Item(
            int versionNo,
            boolean current,
            String originalFileName,
            String mimeType,
            long fileSize,
            DocumentUploaderResponse uploadedBy,
            Instant uploadedAt,
            String downloadUrl
    ) {
    }
}
