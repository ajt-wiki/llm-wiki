package com.ajt.backend.domain.member.dto;

import java.util.List;

/**
 * 가입을 승인하면서 함께 넣을 공간입니다.
 *
 * @param scopeKeys 비우면 전체 공개 공간만 볼 수 있는 상태로 승인합니다
 */
public record SignupApprovalRequest(List<String> scopeKeys) {

    public SignupApprovalRequest {
        scopeKeys = scopeKeys == null ? List.of() : List.copyOf(scopeKeys);
    }
}
