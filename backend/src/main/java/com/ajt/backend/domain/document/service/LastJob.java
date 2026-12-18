package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.PageRequest;

/**
 * 자료를 마지막으로 다룬 작업을 찾습니다. 다시 시도는 이 작업이 하려던 일을 그대로 다시 하고, 실패한 교체의 후보 파일은
 * 이 작업만 가리킨다.
 *
 * <p>{@code document_ids} 가 JSON 이라 SQL 로 찾지 않고 같은 공간의 최근 작업부터 읽어 애플리케이션에서
 * 펼친다({@code documentIdsInActiveJobs} 와 같은 방식).
 */
final class LastJob {

    private static final int PAGE_SIZE = 50;

    private LastJob() {
    }

    static Optional<AiJob> of(AiJobRepository jobs, String scopeKey, long documentId) {
        for (int page = 0; ; page++) {
            List<AiJob> found = jobs.findByScopeKeyOrderByIdDesc(scopeKey, PageRequest.of(page, PAGE_SIZE));
            Optional<AiJob> match = found.stream().filter(job -> job.documentIds().contains(documentId)).findFirst();
            if (match.isPresent() || found.size() < PAGE_SIZE) {
                return match;
            }
        }
    }
}
