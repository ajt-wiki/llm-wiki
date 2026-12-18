package com.ajt.backend.domain.document.api;

import java.time.Instant;

/**
 * 옛 버전 보관 설정입니다.
 *
 * @param keepCount      자료마다 남길 옛 버전의 개수. {@code null} 이면 모두 보관한다
 * @param minimumAgeDays 개수를 넘어도 바뀐 지 이만큼 지나지 않은 파일은 남긴다
 * @param stored         지금 쌓여 있는 옛 파일
 */
public record VersionRetentionResponse(
        Integer keepCount,
        int minimumAgeDays,
        VersionFilesSummary stored,
        String updatedByName,
        Instant updatedAt
) {
}
