package com.ajt.backend.domain.document.api;

import jakarta.validation.constraints.NotNull;

/**
 * 이 자료의 새 버전으로 합칠, 따로 올린 자료입니다.
 *
 * @param contentHash 화면에서 본 파일의 해시. 남이 올린 승인 전 자료를 합칠 때 필요하다.
 */
public record DocumentMergeRequest(
        @NotNull(message = "합칠 자료를 골라주세요.") Long uploadedDocumentId,
        String contentHash
) {
}
