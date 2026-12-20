package com.ajt.backend.domain.inquiry.dto;

import com.ajt.backend.domain.document.model.WikiScope;

/** 담당자 후보가 관리하는 공간 하나입니다. 무엇을 맡는 사람인지 고를 때 보여 준다. */
public record InquiryManagedSpaceResponse(String scopeKey, String name) {

    public static InquiryManagedSpaceResponse from(WikiScope space) {
        return new InquiryManagedSpaceResponse(space.scopeKey(), space.name());
    }
}
