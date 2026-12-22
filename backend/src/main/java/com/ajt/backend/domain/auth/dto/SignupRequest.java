package com.ajt.backend.domain.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 회원가입 신청에 필요한 입력값입니다.
 * 사번은 사용자가 입력하지 않고, 관리자 승인 시 시스템에서 생성합니다.
 */
public record SignupRequest(
        @NotBlank(message = "이메일은 필수입니다.")
        @Email(message = "이메일 형식이 올바르지 않습니다.")
        // 형식 검사는 320자까지 통과시키지만 저장 칸(member.email)은 255자다. 넘으면 저장할 때 깨지므로 먼저 막는다.
        @Size(max = 255, message = "이메일은 255자 이하로 입력해주세요.")
        String email,

        @NotBlank(message = "비밀번호는 필수입니다.")
        @NewPassword
        String password,

        @NotBlank(message = "이름은 필수입니다.")
        @Size(max = 50, message = "이름은 50자 이하로 입력해주세요.")
        @Pattern(
                regexp = "^[가-힣a-zA-Z]+( [가-힣a-zA-Z]+)*$",
                message = "이름은 한글·영문만 쓸 수 있고, 공백은 단어 사이 한 칸만 허용됩니다."
        )
        String name,

        @NotBlank(message = "부서는 필수입니다.")
        @Pattern(regexp = "\\d+", message = "부서 ID는 숫자 문자열이어야 합니다.")
        String departmentId
) {
}
