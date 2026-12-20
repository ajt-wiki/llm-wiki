package com.ajt.backend.domain.inquiry.dto;

import java.util.List;

/**
 * 문의 담당자 후보 목록 응답입니다.
 * 후보 수가 많지 않아 페이지네이션 없이 items 배열로 반환합니다.
 */
public record InquiryAssigneeListResponse(
        List<InquiryAssigneeCandidateResponse> items
) {
}
