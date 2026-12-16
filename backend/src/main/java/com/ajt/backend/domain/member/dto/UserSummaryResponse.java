package com.ajt.backend.domain.member.dto;

import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.space.dto.SpaceMembershipResponse;
import java.time.Instant;
import java.util.List;

/**
 * 관리자 사용자 목록의 한 줄 정보입니다.
 * 목록 화면에서 빠르게 훑어볼 수 있는 값만 담습니다.
 */
public record UserSummaryResponse(
        String userId,
        String email,
        String name,
        String employeeNo,
        String role,
        UserDepartmentResponse department,
        String signupStatus,
        String accountStatus,
        // 들어가 있는 공간. 최고관리자에게만 채워 준다.
        List<SpaceMembershipResponse> spaces,
        Instant createdAt
) {
    public static UserSummaryResponse from(Member member, List<SpaceMembershipResponse> spaces) {
        return new UserSummaryResponse(
                String.valueOf(member.getId()),
                member.getEmail(),
                member.getName(),
                member.getEmployeeNo(),
                member.getRole().apiValue(),
                UserDepartmentResponse.from(member.getDepartment()),
                member.getSignupStatus().apiValue(),
                member.getAccountStatus().apiValue(),
                spaces,
                member.getCreatedAt()
        );
    }
}
