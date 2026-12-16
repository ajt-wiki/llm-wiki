package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

/**
 * AI 작업을 누가 보고 멈출 수 있는지 한 곳에서 판정합니다.
 *
 * <p>작업에는 문서 파일명과 바뀐 위키 제목이 들어 있어, 작업을 보는 것은 그 공간 자료를 보는 것과 같다.
 * 공간 관리자만 그 공간의 작업을 다루고, 그 밖의 작업은 있는지조차 알리지 않는다.
 */
@Component
public class AiJobAccessPolicy {

    private final CurrentMemberProvider currentMemberProvider;
    private final SpaceAccessPolicy spaceAccessPolicy;
    private final AiJobRepository aiJobRepository;

    public AiJobAccessPolicy(
            CurrentMemberProvider currentMemberProvider,
            SpaceAccessPolicy spaceAccessPolicy,
            AiJobRepository aiJobRepository
    ) {
        this.currentMemberProvider = currentMemberProvider;
        this.spaceAccessPolicy = spaceAccessPolicy;
        this.aiJobRepository = aiJobRepository;
    }

    /** 현재 사용자가 다룰 수 없는 작업이면 {@code AI_JOB_NOT_FOUND} 로 숨깁니다. */
    public void requireManageable(AiJob job) {
        if (!requireAnyManager().canManage(job.scopeKey())) {
            throw new BusinessException(ErrorCode.AI_JOB_NOT_FOUND);
        }
    }

    /** 현재 사용자가 관리하는 공간의 작업만 최신순으로 읽습니다. */
    public Page<AiJob> findManageable(Pageable pageable) {
        return aiJobRepository.findAllByScopeKeyInOrderByCreatedAtDescIdDesc(
                requireAnyManager().managedScopeKeys(), pageable);
    }

    SpaceAccess requireAnyManager() {
        SpaceAccess access = spaceAccessPolicy.resolve(currentMemberProvider.currentMember().memberId());
        if (!access.managesAnySpace()) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return access;
    }
}
