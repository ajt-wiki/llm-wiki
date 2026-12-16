package com.ajt.backend.domain.activity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

/**
 * 누가 무엇을 바꿨는지의 기록입니다. 한 번 쓰면 고치지 않는다.
 *
 * <p>사람·공간·자료를 외래 키로 잇지 않고 그때의 이름을 적어 둔다. 지워진 뒤에도 읽을 수 있어야 하고,
 * 기록을 남기느라 사람 행의 잠금을 기다려서는 안 된다.
 */
@Entity
@Immutable
@Table(name = "activity_log")
public class ActivityLog {

    static final int MAX_DETAIL_LENGTH = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "activity_log_id")
    private Long id;

    @Column(name = "actor_id", nullable = false)
    private long actorId;

    @Column(name = "actor_name", nullable = false, length = 50)
    private String actorName;

    @Enumerated(EnumType.STRING)
    @Column(name = "action", nullable = false, length = 40)
    private ActivityAction action;

    @Column(name = "scope_key", length = 255)
    private String scopeKey;

    @Column(name = "space_name", length = 50)
    private String spaceName;

    @Column(name = "target", nullable = false, length = 320)
    private String target;

    @Column(name = "detail", length = MAX_DETAIL_LENGTH)
    private String detail;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ActivityLog() {
    }

    ActivityLog(
            long actorId, String actorName, ActivityAction action,
            String scopeKey, String spaceName, String target, String detail
    ) {
        this.actorId = actorId;
        this.actorName = actorName;
        this.action = action;
        this.scopeKey = scopeKey;
        this.spaceName = spaceName;
        this.target = target;
        this.detail = detail;
        this.createdAt = Instant.now();
    }

    Long id() {
        return id;
    }

    String actorName() {
        return actorName;
    }

    ActivityAction action() {
        return action;
    }

    String scopeKey() {
        return scopeKey;
    }

    String spaceName() {
        return spaceName;
    }

    String target() {
        return target;
    }

    String detail() {
        return detail;
    }

    Instant createdAt() {
        return createdAt;
    }
}
