package com.ajt.backend.domain.space.dto;

import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.dto.UserDepartmentResponse;
import com.ajt.backend.domain.space.SpaceJoinRequest;
import java.time.Instant;

/** 공간 관리자가 볼, 기다리는 들어가기 요청 하나입니다. */
public record PendingJoinRequestResponse(
        String requestId,
        String userId,
        String name,
        String email,
        UserDepartmentResponse department,
        String reason,
        Instant requestedAt
) {
    public static PendingJoinRequestResponse of(SpaceJoinRequest request, Member member) {
        return new PendingJoinRequestResponse(
                String.valueOf(request.id()),
                String.valueOf(member.getId()),
                member.getName(),
                member.getEmail(),
                UserDepartmentResponse.from(member.getDepartment()),
                request.reason(),
                request.createdAt());
    }
}
