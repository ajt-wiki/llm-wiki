package com.ajt.backend.domain.schedule.model;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.hibernate.annotations.BatchSize;

@Entity
@Table(name = "schedule")
public class Schedule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "schedule_id")
    private Long id;

    @Column(name = "author_id", nullable = false)
    private long authorId;

    @Column(name = "source_group_key", length = 100)
    private String sourceGroupKey;

    @Column(name = "source_original_path", length = 500)
    private String sourceOriginalPath;

    /**
     * 업로드 당시의 원본 파일명입니다.
     * 저장 경로는 source.{ext} 형태로 확장자만 유지하므로 경로에서 원래 이름을 복원할 수 없어 따로 보관한다.
     */
    @Column(name = "source_original_file_name", length = 255)
    private String sourceOriginalFileName;

    @Column(name = "source_parsed_path", length = 500)
    private String sourceParsedPath;

    @Column(name = "title", nullable = false, length = 200)
    private String title;

    @Column(name = "content", columnDefinition = "text")
    private String content;

    @Column(name = "target_text", length = 500)
    private String targetText;

    @Column(name = "location", length = 200)
    private String location;

    @Enumerated(EnumType.STRING)
    @Column(name = "visibility_type", nullable = false, length = 30)
    private ScheduleVisibility visibilityType;

    @Column(name = "start_at", nullable = false)
    private Instant startAt;

    @Column(name = "end_at", nullable = false)
    private Instant endAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private ScheduleStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** 공간 공개일 때 이 일정을 보여 줄 공간들입니다. 목록 조회에서 일정마다 따로 읽지 않도록 모아 읽는다. */
    @ElementCollection
    @CollectionTable(name = "schedule_space", joinColumns = @JoinColumn(name = "schedule_id"))
    @Column(name = "scope_key", nullable = false, length = 255)
    @BatchSize(size = 100)
    private Set<String> scopeKeys = new HashSet<>();

    protected Schedule() {
    }

    private Schedule(
            long authorId,
            String title,
            String content,
            String targetText,
            String location,
            ScheduleVisibility visibilityType,
            Instant startAt,
            Instant endAt,
            ScheduleStatus status
    ) {
        validatePeriod(startAt, endAt);
        this.authorId = authorId;
        this.title = title;
        this.content = content;
        this.targetText = targetText;
        this.location = location;
        this.visibilityType = visibilityType;
        this.startAt = startAt;
        this.endAt = endAt;
        this.status = status;
    }

    public static Schedule create(
            long authorId,
            String title,
            String content,
            String targetText,
            String location,
            ScheduleVisibility visibilityType,
            Instant startAt,
            Instant endAt
    ) {
        return new Schedule(
                authorId, title, content, targetText, location,
                visibilityType, startAt, endAt, ScheduleStatus.APPROVED
        );
    }

    public static Schedule draft(
            long authorId,
            String title,
            String content,
            String targetText,
            String location,
            ScheduleVisibility visibilityType,
            Instant startAt,
            Instant endAt
    ) {
        return new Schedule(
                authorId, title, content, targetText, location,
                visibilityType, startAt, endAt, ScheduleStatus.DRAFT
        );
    }

    public void approve() {
        if (status != ScheduleStatus.DRAFT) {
            throw new IllegalStateException("DRAFT 상태의 일정만 승인할 수 있습니다.");
        }
        status = ScheduleStatus.APPROVED;
    }

    // 수정(S15P11B106-87): 동시 수정 시 마지막 쓰기가 이기던 문제를, DB 스키마 변경 없이 updated_at을 동시성
    //   토큰으로 쓰는 애플리케이션 레벨 낙관적 검증으로 막는다(서비스에서 저장 직전 짧은 pessimistic 락으로
    //   updated_at을 비교, 불일치 시 409). 토큰이 응답값==저장값==다음 조회값으로 일치하도록 updatedAt은
    //   밀리초로 절삭해 둔다(JSON 왕복·마이크로초 절삭에 따른 오탐 방지).
    public void update(
            String title,
            String content,
            String targetText,
            String location,
            ScheduleVisibility visibilityType,
            Instant startAt,
            Instant endAt
    ) {
        validatePeriod(startAt, endAt);
        this.title = title;
        this.content = content;
        this.targetText = targetText;
        this.location = location;
        this.visibilityType = visibilityType;
        this.startAt = startAt;
        this.endAt = endAt;
    }

    public void linkSource(
            String sourceGroupKey,
            String sourceOriginalPath,
            String sourceOriginalFileName,
            String sourceParsedPath
    ) {
        this.sourceGroupKey = sourceGroupKey;
        this.sourceOriginalPath = sourceOriginalPath;
        this.sourceOriginalFileName = sourceOriginalFileName;
        this.sourceParsedPath = sourceParsedPath;
    }

    public boolean hasSourceDocument() {
        return sourceOriginalPath != null;
    }

    /** 공개할 공간을 바꿉니다. 그대로인 공간은 지웠다 다시 넣지 않는다. */
    public void publishTo(Collection<String> target) {
        boolean removed = scopeKeys.retainAll(target);
        if (scopeKeys.addAll(target) || removed) {
            // 공간만 바꾸면 일정 행은 그대로라 갱신 시각이 바뀌지 않는다. 동시 수정을 알아채도록 직접 바꾼다.
            touch();
        }
    }

    private static void validatePeriod(Instant startAt, Instant endAt) {
        if (startAt == null || endAt == null || endAt.isBefore(startAt)) {
            throw new IllegalArgumentException("일정 종료 시각은 시작 시각 이후여야 합니다.");
        }
    }

    @PrePersist
    void prePersist() {
        // 수정(S15P11B106-87): 낙관적 동시성 토큰으로 쓰므로 밀리초로 절삭해 응답·저장·재조회 값이 일치하게 한다.
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        touch();
    }

    private void touch() {
        // 수정(S15P11B106-87): updatedAt은 낙관적 동시성 토큰이므로 매 수정마다 반드시 증가해야 한다. 같은
        //   밀리초 안에서 연속 저장되면 절삭값이 이전과 같아 오래된 토큰이 통과할 수 있으므로, 새 값이 기존
        //   값보다 크지 않으면 기존 값 + 1ms로 강제해 단조 증가를 보장한다.
        Instant next = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        if (updatedAt != null && !next.isAfter(updatedAt)) {
            next = updatedAt.plusMillis(1);
        }
        updatedAt = next;
    }

    public Long id() {
        return id;
    }

    public long authorId() {
        return authorId;
    }

    public String sourceGroupKey() {
        return sourceGroupKey;
    }

    public String sourceOriginalPath() {
        return sourceOriginalPath;
    }

    public String sourceOriginalFileName() {
        return sourceOriginalFileName;
    }

    public String sourceParsedPath() {
        return sourceParsedPath;
    }

    public String title() {
        return title;
    }

    public String content() {
        return content;
    }

    public String targetText() {
        return targetText;
    }

    public String location() {
        return location;
    }

    public ScheduleVisibility visibilityType() {
        return visibilityType;
    }

    public Instant startAt() {
        return startAt;
    }

    public Instant endAt() {
        return endAt;
    }

    public ScheduleStatus status() {
        return status;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    public List<String> scopeKeys() {
        return scopeKeys.stream().sorted().toList();
    }
}
