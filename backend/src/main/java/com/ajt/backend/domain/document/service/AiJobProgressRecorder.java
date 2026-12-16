package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 작업자가 바꾸는 작업 상태를 행 잠금 안에서 기록합니다.
 *
 * <p>작업자는 문서 하나에 몇 분씩 걸리므로 들고 있는 {@link AiJob} 은 금방 낡는다. 그 객체를 그대로
 * 저장하면 그 사이 관리자가 누른 취소를 덮어쓴다. 그래서 바꿀 때마다 행을 잠그고 지금 상태를 다시
 * 읽는다. 취소({@link AiJobCancelService})도 같은 행을 먼저 잠그므로 둘 중 하나만 먼저 끝난다.
 */
@Component
public class AiJobProgressRecorder {

    private final AiJobRepository aiJobRepository;
    private final DocumentRepository documentRepository;

    public AiJobProgressRecorder(AiJobRepository aiJobRepository, DocumentRepository documentRepository) {
        this.aiJobRepository = aiJobRepository;
        this.documentRepository = documentRepository;
    }

    /**
     * 작업을 시작합니다. 요청 트랜잭션에서 이미 시작한 작업은 그대로 이어간다.
     *
     * @return 처리해도 되면 {@code true}. 시작 전에 취소됐거나 이미 끝난 작업이면 {@code false}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean start(AiJob job) {
        AiJob current = lock(job);
        if (current.status() == AiJobStatus.WAITING) {
            current.start();
        }
        return current.status() == AiJobStatus.PROCESSING;
    }

    /** 문서를 다음으로 넘겨도 되는지 봅니다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public boolean isRunning(AiJob job) {
        return aiJobRepository.findById(job.id()).orElse(job).status() == AiJobStatus.PROCESSING;
    }

    /**
     * 문서 한 건의 파싱을 시작 상태로 바꿉니다.
     *
     * @return 그 사이 작업이 취소돼 시작하면 안 되면 {@code false}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean startParsing(AiJob job, Document document) {
        if (lock(job).status() != AiJobStatus.PROCESSING) {
            return false;
        }
        document.startParsing();
        documentRepository.save(document);
        return true;
    }

    /** 문서 한 건의 결과를 남깁니다. 취소된 작업도 이미 시작한 문서의 결과는 남긴다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(AiJob job, AiJob.DocumentParseResult result) {
        AiJob current = lock(job);
        if (current.status() == AiJobStatus.PROCESSING || current.status() == AiJobStatus.CANCELLED) {
            current.recordResult(result);
        }
    }

    /** 모든 문서를 처리한 작업을 마감합니다. 그 사이 취소됐으면 취소로 둔다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finish(AiJob job, List<AiJob.DocumentParseResult> results) {
        AiJob current = lock(job);
        if (current.status() == AiJobStatus.PROCESSING) {
            current.finish(results);
        }
    }

    /** 문서를 처리하기 전에 작업 자체가 실패한 경우입니다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void fail(AiJob job, String reason) {
        AiJob current = lock(job);
        if (current.status() == AiJobStatus.PROCESSING) {
            current.fail(reason);
        }
    }

    private AiJob lock(AiJob job) {
        return aiJobRepository.findByIdForUpdate(job.id())
                .orElseThrow(() -> new IllegalStateException("AI 작업을 찾을 수 없습니다: " + job.id()));
    }
}
