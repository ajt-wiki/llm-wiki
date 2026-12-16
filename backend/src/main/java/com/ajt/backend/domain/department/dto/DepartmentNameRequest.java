package com.ajt.backend.domain.department.dto;

import jakarta.validation.constraints.Size;

/** 부서를 만들거나 이름을 바꾸는 요청입니다. 부서는 소속을 나타낼 뿐 자료를 볼 권한과는 무관합니다. */
public record DepartmentNameRequest(
        @Size(max = 50, message = "부서명은 50자 이하여야 합니다.")
        String name
) {
}
