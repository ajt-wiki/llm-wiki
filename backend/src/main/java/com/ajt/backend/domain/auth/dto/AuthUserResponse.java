package com.ajt.backend.domain.auth.dto;

import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.space.dto.SpaceMembershipResponse;
import java.util.List;

/**
 * 인증 API 응답에서 공통으로 사용하는 회원 요약 정보입니다.
 */
public record AuthUserResponse(
        String userId,
        String email,
        String name,
        String employeeNo,
        String role,
        AuthDepartmentResponse department,
        String signupStatus,
        String accountStatus,
        // 들어가 있는 공간과 그 안의 역할. 로그인 직후 화면이 /me 를 다시 부르지 않고 메뉴를 정한다.
        List<SpaceMembershipResponse> spaces
) {

    public static AuthUserResponse from(Member member, List<SpaceMembershipResponse> spaces) {
        return new AuthUserResponse(
                String.valueOf(member.getId()),
                member.getEmail(),
                member.getName(),
                member.getEmployeeNo(),
                member.getRole().apiValue(),
                AuthDepartmentResponse.from(member.getDepartment()),
                member.getSignupStatus().apiValue(),
                member.getAccountStatus().apiValue(),
                spaces
        );
    }
}
