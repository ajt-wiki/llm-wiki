package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.model.WikiScopeVisibilityType;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.member.DepartmentScopePolicy;
import com.ajt.backend.domain.member.ScopeAccess;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

/**
 * AI 작업을 누가 보고 멈출 수 있는지 한 곳에서 판정합니다.
 *
 * <p>작업에는 문서 파일명과 바뀐 위키 제목이 들어 있어, 작업을 보는 것은 그 부서 자료를 보는 것과 같다.
 * 최고관리자는 모두, 부서관리자는 담당 부서 작업과 자기가 시작한 전사 작업만 다룬다. 그 밖의 작업은
 * 있는지조차 알리지 않는다.
 */
@Component
public class AiJobAccessPolicy {

    private final CurrentMemberProvider currentMemberProvider;
    private final DepartmentScopePolicy departmentScopePolicy;
    private final AiJobRepository aiJobRepository;
    private final WikiScopeRepository wikiScopeRepository;

    public AiJobAccessPolicy(
            CurrentMemberProvider currentMemberProvider,
            DepartmentScopePolicy departmentScopePolicy,
            AiJobRepository aiJobRepository,
            WikiScopeRepository wikiScopeRepository
    ) {
        this.currentMemberProvider = currentMemberProvider;
        this.departmentScopePolicy = departmentScopePolicy;
        this.aiJobRepository = aiJobRepository;
        this.wikiScopeRepository = wikiScopeRepository;
    }

    /** 현재 사용자가 다룰 수 없는 작업이면 {@code AI_JOB_NOT_FOUND} 로 숨깁니다. */
    public void requireManageable(AiJob job) {
        CurrentMember member = requireAdmin();
        boolean requestedByMember = job.requesterId() == member.memberId();
        if (!departmentScopePolicy.resolve(member.memberId()).canManage(job.scopeKey(), requestedByMember)) {
            throw new BusinessException(ErrorCode.AI_JOB_NOT_FOUND);
        }
    }

    /** 현재 사용자가 다룰 수 있는 작업만 최신순으로 읽습니다. */
    public Page<AiJob> findManageable(Pageable pageable) {
        CurrentMember member = requireAdmin();
        ScopeAccess access = departmentScopePolicy.resolve(member.memberId());
        if (access.isSuperAdmin()) {
            return aiJobRepository.findAllByOrderByCreatedAtDescIdDesc(pageable);
        }
        Set<String> managedScopeKeys = wikiScopeRepository.findByVisibilityType(WikiScopeVisibilityType.DEPARTMENT)
                .stream()
                .map(WikiScope::scopeKey)
                .filter(access::managesScopeKey)
                .collect(Collectors.toSet());
        return aiJobRepository.findAllManagedBy(managedScopeKeys, member.memberId(), pageable);
    }

    CurrentMember requireAdmin() {
        CurrentMember member = currentMemberProvider.currentMember();
        if (!member.isAdmin()) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return member;
    }
}
