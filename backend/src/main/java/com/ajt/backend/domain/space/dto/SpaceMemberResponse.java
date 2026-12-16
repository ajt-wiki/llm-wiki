package com.ajt.backend.domain.space.dto;

import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.dto.UserDepartmentResponse;
import com.ajt.backend.domain.space.SpaceMember;
import java.time.Instant;

/** 공간에 들어와 있는 사람 한 명입니다. */
public record SpaceMemberResponse(
        String userId,
        String name,
        String email,
        UserDepartmentResponse department,
        String role,
        Instant joinedAt
) {
    public static SpaceMemberResponse of(SpaceMember spaceMember, Member member) {
        return new SpaceMemberResponse(
                String.valueOf(member.getId()),
                member.getName(),
                member.getEmail(),
                UserDepartmentResponse.from(member.getDepartment()),
                spaceMember.role().apiValue(),
                spaceMember.createdAt());
    }
}
