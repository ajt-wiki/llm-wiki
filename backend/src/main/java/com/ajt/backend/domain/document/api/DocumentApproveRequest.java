package com.ajt.backend.domain.document.api;

import jakarta.validation.constraints.NotBlank;

/** @param contentHash 확인한 파일의 내용 값. 문서 상세 응답의 {@code contentHash} 를 그대로 보낸다 */
public record DocumentApproveRequest(@NotBlank(message = "contentHash를 입력해주세요.") String contentHash) {
}
