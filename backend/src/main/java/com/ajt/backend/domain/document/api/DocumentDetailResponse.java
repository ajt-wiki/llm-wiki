package com.ajt.backend.domain.document.api;

import java.time.Instant;
import java.util.List;

/**
 * 원본문서 상세 응답입니다. 목록 필드 + 연관 Wiki + 다운로드 URL을 담는다(schema.js DocumentDetail).
 *
 * <p>참고(S15P11B106-70): 프론트 요구에 맞춘 리치 응답. Postman 계약 갱신은 팀 절차로 별도 반영 예정.
 */
public record DocumentDetailResponse(
        String documentId,
        String originalFileName,
        String mimeType,
        long fileSize,
        int versionNo,
        String documentCategoryId,
        String documentCategoryName,
        String scopeKey,
        String spaceName,
        String status,
        String failureReason,
        String approvalStatus,
        String rejectionReason,
        DocumentUploaderResponse reviewedBy,
        Instant reviewedAt,
        String contentHash,
        DocumentUploaderResponse uploadedBy,
        Instant uploadedAt,
        String downloadUrl,
        List<RelatedWikiResponse> relatedWikis,
        // 옮기기 전 공간의 위키에 이 자료 내용이 아직 남아 있는지. 「다시 시도」로 뺀다.
        boolean removalPending,
        // 그 공간. 보는 사람이 볼 수 없는 공간이면 있는지조차 알리지 않도록 키·이름 모두 null 이다.
        String pendingRemovalScopeKey,
        String pendingRemovalSpaceName
) {

    public record RelatedWikiResponse(
            String wikiId,
            String title
    ) {
    }
}
