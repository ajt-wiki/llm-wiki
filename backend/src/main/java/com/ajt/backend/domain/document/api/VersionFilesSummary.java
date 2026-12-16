package com.ajt.backend.domain.document.api;

/** 옛 버전 파일의 개수와 용량입니다. 어느 자료의 것인지는 담지 않는다. */
public record VersionFilesSummary(long count, long bytes) {
}
