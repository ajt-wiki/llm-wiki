package com.ajt.backend.domain.notice;

import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.inquiry.InquiryRepository;
import com.ajt.backend.domain.notice.dto.NoticeResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 직원이 기다리는 결과를 메뉴에서 알린다. 문의에 온 답과 반려된 내 자료다.
 * 관리자에게 기다리는 일(승인할 자료, 답할 문의)을 알리는 것과 짝을 이룬다.
 */
@Service
public class NoticeService {

    private final InquiryRepository inquiryRepository;
    private final DocumentRepository documentRepository;

    public NoticeService(InquiryRepository inquiryRepository, DocumentRepository documentRepository) {
        this.inquiryRepository = inquiryRepository;
        this.documentRepository = documentRepository;
    }

    @Transactional(readOnly = true)
    public NoticeResponse find(AuthenticatedMember loginMember) {
        long memberId = requireLogin(loginMember);
        return new NoticeResponse(
                inquiryRepository.countUnreadAnswers(memberId),
                documentRepository.countUnseenRejections(memberId));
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
