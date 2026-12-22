package com.ajt.backend.domain.document.api;

import java.util.List;

/** 만든 AI 작업 한 건입니다. 대기열에 넣은 직후라 status 는 waiting 이다. */
public record AiJobCreatedJob(
        String jobId,
        String scopeKey,
        String status,
        List<String> documentIds
) {
}
