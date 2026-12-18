package com.ajt.backend.domain.space.dto;

import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.space.SpaceMember;

/** 사용자가 들어가 있는 공간 하나입니다. */
public record SpaceMembershipResponse(String scopeKey, String name, String role) {

    public static SpaceMembershipResponse of(SpaceMember member, WikiScope space) {
        return new SpaceMembershipResponse(member.scopeKey(), space.name(), member.role().apiValue());
    }
}
