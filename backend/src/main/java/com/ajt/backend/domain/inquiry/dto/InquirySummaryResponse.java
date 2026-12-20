package com.ajt.backend.domain.inquiry.dto;

import com.ajt.backend.domain.inquiry.Inquiry;
import java.time.Instant;

/**
 * 문의 목록의 한 줄 정보입니다.
 * 목록 화면에서 필요한 요약 값만 담고 본문·첨부·답변은 상세 조회에서 제공합니다.
 * unreadAnswer 는 보는 사람이 쓴 문의에 온 답을 아직 열어 보지 않았을 때만 true 다.
 */
public record InquirySummaryResponse(
        String inquiryId,
        String title,
        InquiryAuthorResponse author,
        InquiryAssigneeResponse assignee,
        String priority,
        String status,
        Instant createdAt,
        boolean unreadAnswer
) {
    public static InquirySummaryResponse from(Inquiry inquiry, boolean viewerIsAuthor) {
        return new InquirySummaryResponse(
                String.valueOf(inquiry.getId()),
                inquiry.getTitle(),
                InquiryAuthorResponse.from(inquiry.getAuthor()),
                InquiryAssigneeResponse.from(inquiry.getAssignee()),
                inquiry.getPriority().apiValue(),
                inquiry.getStatus().apiValue(),
                inquiry.getCreatedAt(),
                viewerIsAuthor && inquiry.hasUnreadAnswer()
        );
    }
}
