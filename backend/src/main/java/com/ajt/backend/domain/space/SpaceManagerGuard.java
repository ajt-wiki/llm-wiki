package com.ajt.backend.domain.space;

import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.global.error.SpaceNeedingManagerResponse;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 구성원이 올린 자료를 승인할 관리자가 공간에 남는지 봅니다.
 *
 * <p>마지막 활성 관리자가 나가거나, 구성원으로 내려가거나, 빠지거나, 계정이 막히면 승인을 기다리는 자료를 아무도
 * 처리하지 못한다. 최고관리자도 들어가 있지 않은 공간의 자료는 보지 못하므로 관리자로 세지 않는다. 승인을 기다리는
 * 자료가 없으면 막지 않는다 — 관리자가 없다는 안내는 공간 화면이 보여 준다.
 *
 * <p>공간의 관리자 행을 잠근 뒤 본다. 잠그지 않으면 두 관리자가 함께 나가면서 서로 「다른 관리자가 있다」고 본다.
 * 사람 행을 잠근 다음에 부른다(사람 → 구성원 순서).
 */
@Component
public class SpaceManagerGuard {

    private final SpaceMemberRepository spaceMemberRepository;
    private final MemberRepository memberRepository;
    private final DocumentRepository documentRepository;
    private final WikiScopeRepository spaceRepository;

    public SpaceManagerGuard(
            SpaceMemberRepository spaceMemberRepository,
            MemberRepository memberRepository,
            DocumentRepository documentRepository,
            WikiScopeRepository spaceRepository
    ) {
        this.spaceMemberRepository = spaceMemberRepository;
        this.memberRepository = memberRepository;
        this.documentRepository = documentRepository;
        this.spaceRepository = spaceRepository;
    }

    /**
     * 이 사람이 승인할 수 없게 되면 승인할 관리자가 남지 않는, 승인을 기다리는 자료가 있는 공간입니다. 바꾸기 전에 부른다.
     *
     * @param scopeKeys 이 사람이 활성 관리자로 있는 공간 가운데 이번 일로 승인할 수 없게 되는 곳
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<SpaceNeedingManagerResponse> strandedWithout(long memberId, Collection<String> scopeKeys) {
        if (scopeKeys.isEmpty()) {
            return List.of();
        }
        List<SpaceMember> managers = spaceMemberRepository.lockManagersIn(scopeKeys);
        Set<Long> activeOthers = memberRepository.findAllById(managers.stream()
                        .map(SpaceMember::memberId).filter(id -> id != memberId).distinct().toList()).stream()
                .filter(Member::isLoginAllowed)
                .map(Member::getId)
                .collect(Collectors.toSet());
        Set<String> stillManaged = managers.stream()
                .filter(manager -> activeOthers.contains(manager.memberId()))
                .map(SpaceMember::scopeKey)
                .collect(Collectors.toSet());
        Map<String, WikiScope> spaces = spaceRepository.findAllById(scopeKeys).stream()
                .collect(Collectors.toMap(WikiScope::scopeKey, Function.identity()));
        List<SpaceNeedingManagerResponse> stranded = new ArrayList<>();
        for (String scopeKey : scopeKeys.stream().distinct().sorted().toList()) {
            if (stillManaged.contains(scopeKey) || !spaces.containsKey(scopeKey)) {
                continue;
            }
            long pending = documentRepository.countAwaitingApproval(scopeKey);
            if (pending > 0) {
                stranded.add(new SpaceNeedingManagerResponse(scopeKey, spaces.get(scopeKey).name(), pending));
            }
        }
        return stranded;
    }

    /** 계정을 막기 전에 부릅니다. 이 사람이 관리자로 있는 공간을 모두 본다. 이미 막힌 계정이면 줄어들 관리자가 없다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<SpaceNeedingManagerResponse> strandedIfBlocked(Member member) {
        if (!member.isLoginAllowed()) {
            return List.of();
        }
        return strandedWithout(member.getId(), spaceMemberRepository.findAllByMemberId(member.getId()).stream()
                .filter(SpaceMember::isManager)
                .map(SpaceMember::scopeKey)
                .toList());
    }

    /** {@link #strandedWithout} 가 찾은 공간이 있으면 막습니다. 다른 까닭(맡은 문의)을 먼저 알린 뒤에 부른다. */
    public static void requireNone(List<SpaceNeedingManagerResponse> stranded) {
        if (!stranded.isEmpty()) {
            throw new SpaceManagerRequiredException(stranded);
        }
    }
}
