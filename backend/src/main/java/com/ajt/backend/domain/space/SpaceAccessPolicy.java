package com.ajt.backend.domain.space;

import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 지금 DB에 있는 역할과 공간 구성원으로 권한을 읽습니다. 권한을 바꾸면 다음 요청부터 바로 적용된다. */
@Component
public class SpaceAccessPolicy {

    private final MemberRepository memberRepository;
    private final SpaceMemberRepository spaceMemberRepository;

    public SpaceAccessPolicy(MemberRepository memberRepository, SpaceMemberRepository spaceMemberRepository) {
        this.memberRepository = memberRepository;
        this.spaceMemberRepository = spaceMemberRepository;
    }

    @Transactional(readOnly = true)
    public SpaceAccess resolve(long memberId) {
        return resolve(memberRepository.findById(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED)));
    }

    @Transactional(readOnly = true)
    public SpaceAccess resolve(Member member) {
        return SpaceAccess.of(
                member.isSuperAdmin(),
                spaceMemberRepository.findAllByMemberId(member.getId()).stream()
                        .collect(Collectors.toMap(SpaceMember::scopeKey, SpaceMember::role)));
    }
}
