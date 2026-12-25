package com.ajt.backend.domain.inquiry;

import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.space.SpaceMemberRepository;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.error.PendingAssigneeResponse;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 문의를 맡을 수 있는 사람인지 봅니다. 최고관리자이거나 어느 공간이든 관리자여야 합니다.
 *
 * <p>맡기는 쪽과 자격을 빼는 쪽이 서로를 못 보고 지나치면 답할 사람이 없는 문의가 남는다. 그래서 양쪽 모두
 * 담당자의 회원 행을 먼저 잠근다.
 */
@Component
public class InquiryAssigneePolicy {

    private final MemberRepository memberRepository;
    private final SpaceMemberRepository spaceMemberRepository;
    private final InquiryRepository inquiryRepository;

    public InquiryAssigneePolicy(
            MemberRepository memberRepository,
            SpaceMemberRepository spaceMemberRepository,
            InquiryRepository inquiryRepository
    ) {
        this.memberRepository = memberRepository;
        this.spaceMemberRepository = spaceMemberRepository;
        this.inquiryRepository = inquiryRepository;
    }

    /** 문의를 맡길 사람을 잠가서 읽습니다. 등록이 끝날 때까지 자격이 그대로다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Member requireEligible(long memberId) {
        return memberRepository.findByIdForShare(memberId)
                .filter(this::isEligible)
                .orElseThrow(() -> new BusinessException(ErrorCode.INQUIRY_ASSIGNEE_NOT_ELIGIBLE));
    }

    /**
     * 자격을 바꾼 뒤에 부릅니다. 더는 맡을 수 없는데 답하지 않은 문의가 남았으면 되돌립니다(구판 DR-027).
     * 막을 때는 누구의 문의가 몇 건 남았는지와, 넘긴 뒤 다시 하면 된다는 것을 함께 알린다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireNoOrphanedInquiry(Member member) {
        requireNoOrphanedInquiry(List.of(member));
    }

    /**
     * 여러 사람의 자격이 한꺼번에 바뀔 때(공간 삭제) 부릅니다. 막히는 사람을 첫 사람에서 멈추지 않고 모두 알린다.
     * 자격은 사람마다 정해지므로, 맡을 수 없게 된 사람의 답하지 않은 문의는 어느 공간에서 온 것이든 모두 남는다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireNoOrphanedInquiry(List<Member> members) {
        List<PendingAssigneeResponse> blocked = new ArrayList<>();
        for (Member member : members) {
            if (isEligible(member)) {
                continue;
            }
            long pending = inquiryRepository.countByAssignee_IdAndStatus(member.getId(), InquiryStatus.PENDING);
            if (pending > 0) {
                blocked.add(PendingAssigneeResponse.of(member.getId(), member.getName(), pending));
            }
        }
        if (!blocked.isEmpty()) {
            throw new InquiryAssigneeHasPendingException(blocked);
        }
    }

    private boolean isEligible(Member member) {
        return member.isLoginAllowed() && (member.isSuperAdmin()
                || spaceMemberRepository.existsByMemberIdAndRole(member.getId(), SpaceRole.MANAGER));
    }
}
