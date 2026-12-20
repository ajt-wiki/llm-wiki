package com.ajt.backend.domain.inquiry.dto;

import jakarta.validation.constraints.NotBlank;

/** 문의를 넘겨받을 담당자입니다. ID 는 다른 API 처럼 문자열로 받는다. */
public record InquiryAssigneeChangeRequest(
        @NotBlank(message = "넘겨받을 담당자를 골라 주세요.")
        String assigneeId
) {
}
