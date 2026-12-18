package com.ajt.backend.domain.member;

import java.util.Locale;

/**
 * 시스템 전체에서의 역할입니다. 자료를 볼 수 있는지는 이 값이 아니라 들어가 있는 공간으로 정합니다.
 *
 * <p>최고관리자는 공간을 만들고 지우고, 가입을 승인하고, 공간 관리자를 지정한다. 여러 명일 수 있다.
 */
public enum Role {
    MEMBER,
    SUPER_ADMIN;

    public String apiValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Role fromApiValue(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("역할은 필수 입력값입니다.");
        }
        try {
            return Role.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("역할은 member 또는 super_admin만 사용할 수 있습니다.");
        }
    }
}
