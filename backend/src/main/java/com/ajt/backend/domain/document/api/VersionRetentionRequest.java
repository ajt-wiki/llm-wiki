package com.ajt.backend.domain.document.api;

/** @param keepCount 자료마다 남길 옛 버전의 개수. {@code null} 이면 모두 보관한다 */
public record VersionRetentionRequest(Integer keepCount) {
}
