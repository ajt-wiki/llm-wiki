package com.ajt.backend.domain.activity;

import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.Arrays;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ActivityLogService {

    private static final int MAX_SIZE = 100;
    private static final List<ActivityAction> DOCUMENT_ACTIONS =
            Arrays.stream(ActivityAction.values()).filter(ActivityAction::revealsDocument).toList();

    private final ActivityLogRepository logRepository;
    private final MemberRepository memberRepository;
    private final WikiScopeRepository spaceRepository;
    private final SpaceAccessPolicy spaceAccessPolicy;

    public ActivityLogService(
            ActivityLogRepository logRepository,
            MemberRepository memberRepository,
            WikiScopeRepository spaceRepository,
            SpaceAccessPolicy spaceAccessPolicy
    ) {
        this.logRepository = logRepository;
        this.memberRepository = memberRepository;
        this.spaceRepository = spaceRepository;
        this.spaceAccessPolicy = spaceAccessPolicy;
    }

    /**
     * 바꾼 일과 같은 트랜잭션에서 기록합니다. 바꾸기만 하고 기록이 빠지거나, 되돌린 일이 기록에 남지 않는다.
     *
     * @param scopeKey 공간과 관계없는 일이면 {@code null}
     * @param detail   덧붙일 설명. 없으면 {@code null}
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(long actorId, ActivityAction action, String scopeKey, String target, String detail) {
        String actorName = memberRepository.findById(actorId).map(Member::getName).orElse("알 수 없음");
        String spaceName = scopeKey == null
                ? null : spaceRepository.findById(scopeKey).map(WikiScope::name).orElse(null);
        logRepository.save(new ActivityLog(actorId, actorName, action, scopeKey, spaceName, target, detail));
    }

    /** 기록의 대상으로 적을 사람 이름입니다. 동명이인이 있어 이메일을 붙인다. */
    public static String nameOf(Member member) {
        return "%s (%s)".formatted(member.getName(), member.getEmail());
    }

    /** {@link #nameOf(Member)} 와 같되 번호로 찾습니다. 없는 사람이면 「알 수 없음」. */
    @Transactional(propagation = Propagation.MANDATORY)
    public String nameOf(long memberId) {
        return memberRepository.findById(memberId).map(ActivityLogService::nameOf).orElse("알 수 없음");
    }

    /** 관리하는 공간의 기록을 최신순으로 보여 줍니다. 최고관리자에게는 모든 공간의 권한 변경도 보여 준다. */
    @Transactional(readOnly = true)
    public ActivityLogListResponse find(AuthenticatedMember loginMember, int page, int size, String scopeKey) {
        if (loginMember == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        SpaceAccess access = spaceAccessPolicy.resolve(loginMember.memberId());
        if (!access.managesAnySpace()) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (page < 1 || size < 1 || size > MAX_SIZE) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "page는 1 이상, size는 1~100이어야 합니다.");
        }
        Specification<ActivityLog> visible = (root, query, builder) -> {
            var managed = root.get("scopeKey").in(access.managedScopeKeys());
            return access.isSuperAdmin()
                    ? builder.or(managed, builder.not(root.get("action").in(DOCUMENT_ACTIONS)))
                    : managed;
        };
        if (scopeKey != null && !scopeKey.isBlank()) {
            visible = visible.and((root, query, builder) -> builder.equal(root.get("scopeKey"), scopeKey));
        }
        return ActivityLogListResponse.from(logRepository.findAll(
                visible, PageRequest.of(page - 1, size, Sort.by(Sort.Direction.DESC, "id"))));
    }
}
