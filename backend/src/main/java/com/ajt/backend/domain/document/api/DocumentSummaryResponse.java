package com.ajt.backend.domain.document.api;

import com.ajt.backend.domain.document.model.Document;
import java.time.Instant;
import java.util.List;

/**
 * 원본문서 목록의 한 줄 정보입니다. (관리자 문서 관리 목록 화면용)
 * 프론트 계약(schema.js DocumentListItem)에 맞춰 카테고리·공간·업로더를 평탄한 필드로 내려준다.
 *
 * <p>참고(S15P11B106-70): 이 리치 응답 모양은 프론트 요구에 맞춘 것으로, 현재 Postman 계약의
 * 목록 응답 서술(문서ID·파일명·scopeKey·카테고리·상태·업로드자·시각)보다 넓다.
 * 계약(docs/api) 갱신은 팀 계약 변경 절차로 별도 반영 예정. (코드 선반영)
 */
public record DocumentSummaryResponse(
        String documentId,
        String originalFileName,
        String mimeType,
        long fileSize,
        String documentCategoryId,
        String documentCategoryName,
        String scopeKey,
        String spaceName,
        String status,
        String failureReason,
        String approvalStatus,
        String rejectionReason,
        // 파일 내용의 SHA-256. 자료 승인 화면이 목록에서 고른 여러 자료를 승인할 때 그대로 되돌려 보내,
        // 목록을 본 뒤 올린 사람이 파일을 바꿨으면 서버가 그 자료만 거절하게 한다.
        String contentHash,
        // 이 문서를 근거로 삼고 있는 Wiki 수입니다(S15P11B106-306).
        // 「지금 Wiki 의 근거인가」를 목록이 판단하는 값이다 — 삭제·교체가 실패한 문서는 status 가
        // FAILED 여도 근거로는 그대로 남아 있어서, 상태만으로는 감출지 보일지 정할 수 없다.
        int wikiCount,
        // 이 문서로 만든 Wiki 의 이름. 목록에서 바로 열어 볼 수 있게 한다. 지워진 Wiki 는 빠진다.
        List<DocumentDetailResponse.RelatedWikiResponse> relatedWikis,
        int versionNo,
        DocumentUploaderResponse uploadedBy,
        Instant uploadedAt,
        Instant updatedAt,
        // 옮기기 전 공간의 위키에 이 자료 내용이 아직 남아 있는지
        boolean removalPending,
        // 그 공간. 보는 사람이 볼 수 없는 공간이면 키·이름 모두 null 이다.
        String pendingRemovalScopeKey,
        String pendingRemovalSpaceName
) {

    /**
     * 카테고리명·공간 이름·관련 Wiki·업로더는 호출부에서 페이지 단위로 한 번에 조회해 넘겨준다(N+1 방지).
     */
    public static DocumentSummaryResponse from(
            Document document,
            String documentCategoryName,
            String spaceName,
            List<DocumentDetailResponse.RelatedWikiResponse> relatedWikis,
            DocumentUploaderResponse uploadedBy
    ) {
        return from(document, documentCategoryName, spaceName, relatedWikis, uploadedBy, false, null, null);
    }

    /** @param pendingRemovalScopeKey 옮기기 전 공간. 보는 사람이 볼 수 없으면 {@code null} 로 넘긴다 */
    public static DocumentSummaryResponse from(
            Document document,
            String documentCategoryName,
            String spaceName,
            List<DocumentDetailResponse.RelatedWikiResponse> relatedWikis,
            DocumentUploaderResponse uploadedBy,
            boolean removalPending,
            String pendingRemovalScopeKey,
            String pendingRemovalSpaceName
    ) {
        return new DocumentSummaryResponse(
                String.valueOf(document.id()),
                document.originalFileName(),
                document.mimeType(),
                document.fileSize(),
                // 확정 전 업로드는 카테고리가 없다. String.valueOf(null)은 문자열 "null"을 만들어
                // 프론트가 값이 있는 것으로 읽는다 — 그러면 분류가 끝난 문서로 보인다.
                toStringOrNull(document.documentCategoryId()),
                documentCategoryName,
                document.scopeKey(),
                spaceName,
                document.status().name().toLowerCase(),
                document.failureReason(),
                document.approval().name().toLowerCase(),
                document.rejectionReason(),
                document.contentHash(),
                relatedWikis.size(),
                relatedWikis,
                document.versionNo(),
                uploadedBy,
                document.createdAt(),
                document.updatedAt(),
                removalPending,
                pendingRemovalScopeKey,
                pendingRemovalSpaceName
        );
    }

    private static String toStringOrNull(Long value) {
        return value == null ? null : String.valueOf(value);
    }
}
