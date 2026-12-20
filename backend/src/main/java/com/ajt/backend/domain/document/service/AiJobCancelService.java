package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.api.AiJobCancelResponse;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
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
            documentRepository.findAllById(job.documentIds()).stream()
                    .filter(document -> document.status() == DocumentStatus.UPLOADED)
                    .forEach(document -> document.cancel());
        }
        job.cancel();
        return new AiJobCancelResponse(String.valueOf(job.id()), "cancelled");
    }
}
