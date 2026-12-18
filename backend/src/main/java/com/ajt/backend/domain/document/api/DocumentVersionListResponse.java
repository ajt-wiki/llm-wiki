package com.ajt.backend.domain.document.api;

import java.time.Instant;
import java.util.List;

/**
 * 자료의 버전 목록입니다. 지금 버전이 맨 앞에 온다.
 *
 * @param keepAllVersions 보관 설정과 관계없이 옛 버전의 파일을 모두 남기는 자료인지
 * @param keepCount       회사 보관 설정에서 정한 남길 개수. {@code null} 이면 모두 보관한다
 */
public record DocumentVersionListResponse(boolean keepAllVersions, Integer keepCount, List<Item> items) {

    public record Item(
            int versionNo,
            boolean current,
            String originalFileName,
            String mimeType,
            long fileSize,
            DocumentUploaderResponse uploadedBy,
            Instant uploadedAt,
            boolean fileRemoved,
            String downloadUrl
    ) {
    }
}
