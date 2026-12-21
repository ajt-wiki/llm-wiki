package com.ajt.backend.domain.space;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;

/**
 * 공간에 들어가게 해 달라는 요청입니다. 사람과 공간마다 한 줄이고, 다시 요청하면 그 줄이 다시 기다린다.
 *
 * <p>승인·거절 결과는 요청한 사람이 「공간 찾기」를 열어 볼 때까지 알린다({@code resultSeenAt}).
 */
@Entity
@Table(name = "space_join_request")
public class SpaceJoinRequest {

    public static final int MAX_REASON_LENGTH = 200;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "space_join_request_id")
    private Long id;

    @Column(name = "scope_key", nullable = false, length = 255, updatable = false)
    private String scopeKey;

    @Column(name = "member_id", nullable = false, updatable = false)
    private Long memberId;

    @Column(length = MAX_REASON_LENGTH)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private SpaceJoinRequestStatus status;

    @Column(name = "decided_by")
    private Long decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "result_seen_at")
    private Instant resultSeenAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected SpaceJoinRequest() {
    }

    private SpaceJoinRequest(String scopeKey, long memberId, String reason) {
        this.scopeKey = Objects.requireNonNull(scopeKey, "공간은 필수입니다.");
        this.memberId = memberId;
        reopen(reason);
    }

    public static SpaceJoinRequest create(String scopeKey, long memberId, String reason) {
        return new SpaceJoinRequest(scopeKey, memberId, reason);
    }

    /** 결정된 요청을 새 이유로 다시 기다리게 합니다. */
    public void reopen(String reason) {
        this.reason = normalizeReason(reason);
        this.status = SpaceJoinRequestStatus.PENDING;
        this.decidedBy = null;
        this.decidedAt = null;
        this.resultSeenAt = null;
        this.createdAt = Instant.now();
    }

    public void approve(long deciderId, Instant now) {
        decide(SpaceJoinRequestStatus.APPROVED, deciderId, now);
    }

    public void reject(long deciderId, Instant now) {
        decide(SpaceJoinRequestStatus.REJECTED, deciderId, now);
    }

    private void decide(SpaceJoinRequestStatus result, long deciderId, Instant now) {
        if (status != SpaceJoinRequestStatus.PENDING) {
            throw new IllegalStateException("이미 처리된 요청입니다.");
        }
        this.status = result;
        this.decidedBy = deciderId;
        this.decidedAt = now;
    }

    /** 한 줄짜리 이유입니다. 비어 있으면 없는 것으로 본다. */
    private static String normalizeReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return null;
        }
        String line = reason.strip().replaceAll("\\s*[\\r\\n]+\\s*", " ");
        if (line.length() > MAX_REASON_LENGTH) {
            throw new IllegalArgumentException("이유는 " + MAX_REASON_LENGTH + "자 이하로 적어 주세요.");
        }
        return line;
    }

    public Long id() {
        return id;
    }

    public String scopeKey() {
        return scopeKey;
    }

    public long memberId() {
        return memberId;
    }

    public String reason() {
        return reason;
    }

    public SpaceJoinRequestStatus status() {
        return status;
    }

    public boolean isPending() {
        return status == SpaceJoinRequestStatus.PENDING;
    }

    public Long decidedBy() {
        return decidedBy;
    }

    public Instant decidedAt() {
        return decidedAt;
    }

    /** 결정이 났는데 요청한 사람이 아직 보지 않았는지 봅니다. */
    public boolean hasUnseenResult() {
        return !isPending() && resultSeenAt == null;
    }

    public Instant createdAt() {
        return createdAt;
    }
}
