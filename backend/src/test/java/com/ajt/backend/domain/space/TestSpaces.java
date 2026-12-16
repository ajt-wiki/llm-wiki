package com.ajt.backend.domain.space;

import com.ajt.backend.domain.document.model.WikiScope;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** 시험에서 쓰는 공간과 권한입니다. 부서마다 공간이 하나씩 있던 자료를 본떠 키를 {@code D1}, {@code D1-D2}로 둔다. */
public final class TestSpaces {

    private TestSpaces() {
    }

    public static WikiScope space(Long... departmentIds) {
        String key = Arrays.stream(departmentIds).distinct().sorted().map(id -> "D" + id)
                .collect(Collectors.joining("-"));
        return WikiScope.of(key, key + " 공간");
    }

    /** 흔히 쓰는 공간에 모두 관리자로 들어가 있는 최고관리자입니다. */
    public static SpaceAccess superAdmin() {
        return SpaceAccess.of(true, roles(SpaceRole.MANAGER, "D1", "D2", "D3", "D5", "D1-D2", "D1-D3", "D2-D3"));
    }

    public static SpaceAccess managerOf(String... scopeKeys) {
        return SpaceAccess.of(false, roles(SpaceRole.MANAGER, scopeKeys));
    }

    public static SpaceAccess memberOf(String... scopeKeys) {
        return SpaceAccess.of(false, roles(SpaceRole.MEMBER, scopeKeys));
    }

    private static Map<String, SpaceRole> roles(SpaceRole role, String... scopeKeys) {
        Map<String, SpaceRole> roles = new HashMap<>();
        for (String scopeKey : scopeKeys) {
            roles.put(scopeKey, role);
        }
        return roles;
    }
}
