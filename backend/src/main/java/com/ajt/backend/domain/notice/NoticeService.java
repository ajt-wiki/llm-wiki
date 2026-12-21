package com.ajt.backend.domain.notice;

import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.inquiry.InquiryRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.notice.dto.NoticeResponse;
import com.ajt.backend.domain.space.SpaceJoinRequestRepository;
import com.ajt.backend.domain.space.SpaceJoinRequestStatus;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 직원이 기다리는 결과를 메뉴에서 알린다. 문의에 온 답, 반려된 내 자료, 들어가기 요청의 결과다.
 * 관리자에게 기다리는 일(승인할 자료, 답할 문의)을 알리는 것과 짝을 이룬다. 들어가기 요청은 다른 목록이 없어
 * 공간 관리자가 승인할 요청 수도 여기서 센다.
 */
@Service
public class NoticeService {

    private final InquiryRepository inquiryRepository;
    private final DocumentRepository documentRepository;
    private final SpaceJoinRequestRepository joinRequestRepository;
    private final MemberRepository memberRepository;

    public NoticeService(
            InquiryRepository inquiryRepository,
            DocumentRepository documentRepository,
            SpaceJoinRequestRepository joinRequestRepository,
            MemberRepository memberRepository
    ) {
        this.inquiryRepository = inquiryRepository;
        this.documentRepository = documentRepository;
        this.joinRequestRepository = joinRequestRepository;
        this.memberRepository = memberRepository;
    }

    @Transactional(readOnly = true)
    public NoticeResponse find(AuthenticatedMember loginMember) {
        long memberId = requireLogin(loginMember);
        boolean superAdmin = memberRepository.findById(memberId).map(Member::isSuperAdmin).orElse(false);
        return new NoticeResponse(
                inquiryRepository.countUnreadAnswers(memberId),
                documentRepository.countUnseenRejections(memberId),
                superAdmin
                        ? joinRequestRepository.countByStatus(SpaceJoinRequestStatus.PENDING)
                        : joinRequestRepository.countPendingManagedBy(memberId),
                joinRequestRepository.countUnseenResults(memberId));
    }

    /** 「공간 찾기」를 열었으니 지금까지 결정된 내 들어가기 요청을 본 것으로 적는다. */
    @Transactional
    public void markJoinRequestResultsSeen(AuthenticatedMember loginMember) {
        joinRequestRepository.markResultsSeen(requireLogin(loginMember), Instant.now());
    }

    /** 「내 자료」를 열었으니 지금까지 반려된 자료를 본 것으로 적는다. */
    @Transactional
    public void markRejectionsSeen(AuthenticatedMember loginMember) {
        documentRepository.markRejectionsSeen(requireLogin(loginMember), Instant.now());
    }

    private static long requireLogin(AuthenticatedMember loginMember) {
        if (loginMember == null || loginMember.memberId() == null) {
            throw new BusinessException(ErrorCode.INVALID_ACCESS_TOKEN);
        }
        return loginMember.memberId();
    }
}
