package com.ajt.backend.domain.document.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

/**
 * 자료와 위키를 담는 공간입니다. 같은 공간의 문서로만 위키를 만들고, 볼 수 있는 사람도 공간 단위로 정합니다.
 *
 * <p>{@code scope_key} 는 파일 경로와 AI 서버 요청에 쓰이므로 한 번 정하면 바꾸지 않는다. 사람에게는
 * 바꿀 수 있는 이름을 보여 준다.
 */
@Entity
@Table(name = "wiki_scope")
public class WikiScope {

    /** 모두에게 공개하는 공간입니다. 하나뿐이고 구성원을 따로 두지 않습니다. */
    public static final String ALL_KEY = "ALL";
    public static final String ALL_NAME = "전체 공개";
    public static final int MAX_NAME_LENGTH = 50;

    @Id
    @Column(name = "scope_key", nullable = false, length = 255)
    private String scopeKey;

    @Column(nullable = false, unique = true, length = MAX_NAME_LENGTH)
    private String name;

    @Column(name = "index_path", nullable = false, length = 500)
    private String indexPath;

    @Column(name = "scope_version", nullable = false)
    private long scopeVersion;

    /** 켜면 들어가 있지 않은 직원의 「공간 찾기」에 나오지 않고 들어가기 요청도 받지 않는다. */
    @Column(nullable = false)
    private boolean hidden;

    protected WikiScope() {
    }

    private WikiScope(String scopeKey, String name) {
        this.scopeKey = scopeKey;
        this.name = requireName(name);
        this.indexPath = "wiki/" + scopeKey + "/index.md";
    }

    public static WikiScope all() {
        return new WikiScope(ALL_KEY, ALL_NAME);
    }

    /** 새 공간을 만듭니다. 이름을 바꿔도 파일을 옮기지 않도록 키는 이름과 무관한 값으로 정한다. */
    public static WikiScope create(String name) {
        return of("S" + UUID.randomUUID().toString().replace("-", "").substring(0, 12), name);
    }

    public static WikiScope of(String scopeKey, String name) {
        return new WikiScope(scopeKey, name);
    }

    public String scopeKey() {
        return scopeKey;
    }

    public String name() {
        return name;
    }

    public boolean isAll() {
        return ALL_KEY.equals(scopeKey);
    }

    public boolean isHidden() {
        return hidden;
    }

    /** @return 바뀌었으면 {@code true} */
    public boolean changeHidden(boolean hidden) {
        boolean changed = this.hidden != hidden;
        this.hidden = hidden;
        return changed;
    }

    public void rename(String name) {
        this.name = requireName(name);
    }

    /** 공간 이름으로 쓸 수 있는지 보고 앞뒤 공백을 뗀 이름을 돌려줍니다. */
    public static String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("공간 이름을 입력해주세요.");
        }
        String trimmed = name.trim();
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("공간 이름은 " + MAX_NAME_LENGTH + "자 이하로 입력해주세요.");
        }
        return trimmed;
    }

    public String indexPath() {
        return indexPath;
    }

    public boolean hasVersionedIndex() {
        return !indexPath.equals("wiki/" + scopeKey + "/index.md");
    }

    public void changeIndexPath(String indexPath) {
        this.indexPath = indexPath;
    }

    public long scopeVersion() {
        return scopeVersion;
    }

    public void incrementScopeVersion() {
        scopeVersion++;
    }
}
