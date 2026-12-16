package com.ajt.backend.domain.space;

import com.ajt.backend.domain.document.model.WikiScope;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 한 사람이 볼 수 있는 공간과 관리하는 공간입니다. 자료·위키·일정·질문이 모두 이 판정만 씁니다.
 *
 * <p>공간에 들어가 있으면 보고, 그 공간의 관리자면 고친다. 최고관리자도 들어가지 않은 공간은 보지 못한다.
 * 전체 공개 공간은 누구나 보고 최고관리자만 관리한다.
 */
public final class SpaceAccess {

    private final boolean superAdmin;
    private final Map<String, SpaceRole> roles;

    private SpaceAccess(boolean superAdmin, Map<String, SpaceRole> roles) {
        this.superAdmin = superAdmin;
        this.roles = Map.copyOf(roles);
    }

    public static SpaceAccess of(boolean superAdmin, Map<String, SpaceRole> roles) {
        return new SpaceAccess(superAdmin, roles);
    }

    public boolean isSuperAdmin() {
        return superAdmin;
    }

    public boolean canRead(String scopeKey) {
        return WikiScope.ALL_KEY.equals(scopeKey) || roles.containsKey(scopeKey);
    }

    public boolean canManage(String scopeKey) {
        return WikiScope.ALL_KEY.equals(scopeKey) ? superAdmin : roles.get(scopeKey) == SpaceRole.MANAGER;
    }

    public boolean canReadAny(Collection<String> scopeKeys) {
        return scopeKeys.stream().anyMatch(this::canRead);
    }

    public boolean canManageAny(Collection<String> scopeKeys) {
        return scopeKeys.stream().anyMatch(this::canManage);
    }

    public boolean canManageAll(Collection<String> scopeKeys) {
        return scopeKeys.stream().allMatch(this::canManage);
    }

    /** 이 공간에서의 내 역할입니다. 들어가 있지 않으면 비어 있다. */
    public Optional<SpaceRole> roleIn(String scopeKey) {
        return Optional.ofNullable(roles.get(scopeKey));
    }

    /** 관리하는 공간이 하나라도 있는지 봅니다. 관리 화면에 들어갈 수 있는지를 가른다. */
    public boolean managesAnySpace() {
        return superAdmin || roles.containsValue(SpaceRole.MANAGER);
    }

    public Set<String> readableScopeKeys() {
        Set<String> scopeKeys = new HashSet<>(roles.keySet());
        scopeKeys.add(WikiScope.ALL_KEY);
        return scopeKeys;
    }

    public List<String> managedScopeKeys() {
        return readableScopeKeys().stream().filter(this::canManage).toList();
    }
}
