package com.ajt.backend.domain.document.api;

import jakarta.validation.constraints.NotNull;

/** @param keepAll 보관 설정과 관계없이 이 자료의 옛 버전을 모두 남길지 */
public record KeepAllVersionsRequest(@NotNull(message = "모든 버전을 보관할지 정해주세요.") Boolean keepAll) {
}
