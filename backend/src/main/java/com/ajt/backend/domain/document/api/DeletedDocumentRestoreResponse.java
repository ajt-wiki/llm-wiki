package com.ajt.backend.domain.document.api;

/**
 * 지운 자료를 되살린 결과입니다. 되살린 자료는 AI 가 다시 읽어 위키에 넣는다.
 *
 * @param jobId 다시 읽는 AI 작업
 * @param status 그 작업의 상태. 보통 {@code waiting}
 */
public record DeletedDocumentRestoreResponse(
        String documentId,
        String jobId,
        String status
) {
}
