package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.api.AiJobCancelResponse;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AiJobCancelService {

    private final AiJobAccessPolicy accessPolicy;
    private final AiJobRepository aiJobRepository;
    private final DocumentRepository documentRepository;

    public AiJobCancelService(AiJobAccessPolicy accessPolicy,
                              AiJobRepository aiJobRepository,
                              DocumentRepository documentRepository) {
        this.accessPolicy = accessPolicy;
        this.aiJobRepository = aiJobRepository;
        this.documentRepository = documentRepository;
    }

    @Transactional
    public AiJobCancelResponse cancel(long jobId) {
        accessPolicy.requireAnyManager();
        AiJob job = aiJobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new BusinessException(ErrorCode.AI_JOB_NOT_FOUND));
        accessPolicy.requireManageable(job);
        if (job.status() != AiJobStatus.WAITING && job.status() != AiJobStatus.PROCESSING) {
            throw new BusinessException(ErrorCode.RESOURCE_CONFLICT, "이미 끝났거나 멈춘 작업이라 멈출 수 없습니다.");
        }
        if (job.documentIds().size() == 1 && DocumentReplacement.isReplacement(job, job.documentIds().getFirst())) {
            documentRepository.findByIdForUpdate(job.documentIds().getFirst())
                    .ifPresent(document -> document.cancelReplacement());
        } else {
            // 다른 공간으로 옮겨 간 자료는 그 공간의 작업이 맡는다. 여기서 취소하면 그 작업이 깨진다.
            // 옛 공간에서 빼는 일만 멈추므로 빼지 못했다고 적어 둔다. 작업이 옛 본문을 지우기 전에 적어야 한다.
            List<Document> documents = documentRepository.findAllById(job.documentIds()).stream()
                    .filter(document -> !PendingRemovals.recordIfMovedAway(documentRepository, job, document))
                    .toList();
            documents.stream()
                    .filter(document -> document.status() == DocumentStatus.UPLOADED)
                    .forEach(Document::cancel);
            // 작업자가 이미 집은 작업은 지금 빼는 중일 수 있다. 시작하지 않았으면 작업자가 손을 뗄 때 멈춘다.
            if (job.status() == AiJobStatus.WAITING) {
                documents.forEach(Document::stopDeleting);
            }
        }
        job.cancel();
        return new AiJobCancelResponse(String.valueOf(job.id()), "cancelled");
    }
}
