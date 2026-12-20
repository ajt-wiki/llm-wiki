package com.ajt.backend.domain.document.api;

import java.time.Instant;
import java.util.List;

/**
 * 원본문서 업로드 응답입니다.
 *
 * <p>공간 관리자가 공간을 정해 올리면 AI 가 바로 읽는다. 그 작업이 {@code jobId} 다. 공간을 정하지 않고 올린
 * 파일과 승인을 기다리는 파일은 작업을 만들지 않는다(S15P11B106-276) — 문서 관리에서 분류를 마친 뒤
 * {@code POST /ai-jobs} 가, 승인 대기 자료는 승인이 작업을 만든다. {@code status}는 업로드된 문서의 상태(uploaded)다.
 *
 * @param approvalStatus 공간 관리자가 올렸으면 {@code approved}, 아니면 {@code pending}
 * @param jobId AI 가 바로 읽는 작업. 작업을 만들지 않았으면 {@code null}
 */
public record DocumentUploadResponse(
        List<String> documentIds,
        String scopeKey,
        String status,
        String approvalStatus,
        Instant createdAt,
        String jobId
) {
}
