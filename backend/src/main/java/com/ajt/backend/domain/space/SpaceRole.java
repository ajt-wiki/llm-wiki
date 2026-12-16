package com.ajt.backend.domain.space;

import java.util.Locale;

/** 공간 안에서의 역할입니다. 구성원은 보고 묻고, 관리자는 그 공간의 자료와 사람을 관리합니다. */
public enum SpaceRole {
    MANAGER,
    MEMBER;

    public String apiValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static SpaceRole fromApiValue(String value) {
        for (SpaceRole role : values()) {
            if (value != null && role.apiValue().equals(value.trim())) {
                return role;
            }
        }
        throw new IllegalArgumentException("공간 역할은 manager 또는 member만 사용할 수 있습니다.");
    }
}
