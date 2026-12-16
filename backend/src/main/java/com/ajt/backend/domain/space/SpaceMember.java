package com.ajt.backend.domain.space;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import java.util.Objects;
import org.springframework.data.domain.Persistable;

/**
 * 공간에 들어와 있는 사람입니다. 자료를 볼 수 있는지는 이 행이 있는지로 정해집니다.
 *
 * <p>전체 공개 공간에는 행을 두지 않는다. 누구나 보고 최고관리자만 관리한다.
 */
@Entity
@Table(name = "space_member")
@IdClass(SpaceMemberId.class)
public class SpaceMember implements Persistable<SpaceMemberId> {

    @Id
    @Column(name = "scope_key", nullable = false, length = 255)
    private String scopeKey;

    @Id
    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private SpaceRole role;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    // 키를 직접 정하는 엔티티라 새 행인지 따로 알려 준다. 그러지 않으면 저장이 조회 뒤 덮어쓰기가 되어
    // 두 사람이 같은 사람을 동시에 넣을 때 나중 요청이 앞 요청의 역할을 조용히 바꾼다.
    @Transient
    private boolean isNew = true;

    protected SpaceMember() {
    }

    private SpaceMember(String scopeKey, long memberId, SpaceRole role) {
        this.scopeKey = Objects.requireNonNull(scopeKey, "공간은 필수입니다.");
        this.memberId = memberId;
        this.role = Objects.requireNonNull(role, "공간 역할은 필수입니다.");
    }

    public static SpaceMember of(String scopeKey, long memberId, SpaceRole role) {
        return new SpaceMember(scopeKey, memberId, role);
    }

    public String scopeKey() {
        return scopeKey;
    }

    public long memberId() {
        return memberId;
    }

    public SpaceRole role() {
        return role;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public boolean isManager() {
        return role == SpaceRole.MANAGER;
    }

    public void changeRole(SpaceRole role) {
        this.role = Objects.requireNonNull(role, "공간 역할은 필수입니다.");
    }

    @Override
    public SpaceMemberId getId() {
        return new SpaceMemberId(scopeKey, memberId);
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }
}
