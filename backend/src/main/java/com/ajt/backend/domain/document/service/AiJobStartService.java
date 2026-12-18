package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.api.AiJobStartResponse;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 대기 중인 작업을 빨리 처리해 달라는 요청을 받습니다.
 *
 * <p>작업은 만들어지는 순간 대기열에 들어가 작업자가 알아서 집는다. 이 요청은 작업자를 깨우기만 하므로 이미
 * 처리 중인 작업에 여러 번 보내도 안전하다. 끝난 작업만 거절한다.
 */
@Service
public class AiJobStartService {

    private final AiJobAccessPolicy accessPolicy;
    private final AiJobRepository aiJobRepository;
    private final DocumentParseJobLauncher parseJobLauncher;

    public AiJobStartService(
            AiJobAccessPolicy accessPolicy,
            AiJobRepository aiJobRepository,
            DocumentParseJobLauncher parseJobLauncher
    ) {
        this.accessPolicy = accessPolicy;
        this.aiJobRepository = aiJobRepository;
        this.parseJobLauncher = parseJobLauncher;
    }

    @Transactional(readOnly = true)
    public AiJobStartResponse start(long jobId) {
        accessPolicy.requireAnyManager();
        AiJob job = aiJobRepository.findById(jobId)
                .orElseThrow(() -> new BusinessException(ErrorCode.AI_JOB_NOT_FOUND));
        accessPolicy.requireManageable(job);
        if (job.status() != AiJobStatus.WAITING && job.status() != AiJobStatus.PROCESSING) {
            throw new BusinessException(ErrorCode.RESOURCE_CONFLICT);
        }
        parseJobLauncher.launch(job);

        return new AiJobStartResponse(String.valueOf(job.id()), job.status().name().toLowerCase());
    }
}
