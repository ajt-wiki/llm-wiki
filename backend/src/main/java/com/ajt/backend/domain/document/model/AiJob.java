package com.ajt.backend.domain.document.model;

import com.ajt.backend.global.text.TextLimit;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "ai_job")
public class AiJob {

    /** AI 오류 본문이 길어도 실패로 남도록 이 길이에 맞춘다. */
    private static final int FAILURE_REASON_MAX_LENGTH = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "job_id")
    private Long id;

    @Column(name = "requester_id", nullable = false)
    private long requesterId;

    @Column(name = "scope_key", nullable = false, length = 255)
    private String scopeKey;

    @Column(name = "workspace_path", nullable = false, length = 500)
    private String workspacePath;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private AiJobStatus status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "document_ids", nullable = false)
    private List<Long> documentIds = List.of();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "document_results")
    private List<DocumentParseResult> documentResults;

    /**
     * 이 작업이 문서별로 무엇을 하려던 것인지입니다(S15P11B106-304). {@code {"12": "document_removed"}}.
     *
     * <p>없거나 문서가 빠져 있으면 {@code document_added} 로 본다 — 업로드·일반 재처리가 그렇다.
     * 작업자가 실행할 때도, 실패한 뒤 재처리할 때도 이 값으로 무엇을 하려던 작업인지 안다.
     *
     * <p>값은 문자열로 둔다 — 이 모델이 {@code global.ai.client} 의 열거형을 알 필요가 없다.
     * 뜻을 아는 쪽(서비스)이 변환한다.
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "document_change_types")
    private Map<String, String> documentChangeTypes;

    /**
     * 걷어낼 옛 본문입니다. 서버가 꺼졌다 켜져도 이어서 걷어낼 수 있게 작업과 함께 저장하고, 작업이 끝나면
     * 비운다. 문서를 지운 뒤에 본문이 남아 있으면 안 되기 때문이다.
     */
    @Column(name = "removed_markdown", columnDefinition = "text")
    private String removedMarkdown;

    /** 작업자가 집어 간 횟수입니다. 집을 때마다 늘어나므로 지금 주인이 누구인지 구별하는 값으로도 쓴다. */
    @Column(name = "attempt", nullable = false)
    private int attempt;

    /** 서버가 꺼지기 전에 대기로 돌려놓은 횟수입니다. 시도 횟수에서 빼고 센다. */
    @Column(name = "restart_count", nullable = false)
    private int restartCount;

    /** 이 시각까지 작업자가 갱신하지 않으면 멈춘 것으로 보고 다른 작업자가 이어받습니다. */
    @Column(name = "lease_expires_at")
    private Instant leaseExpiresAt;

    @Column(name = "failure_reason", length = FAILURE_REASON_MAX_LENGTH)
    private String failureReason;

    // 시각은 Instant로 다룬다(S15P11B106-276). LocalDateTime은 시간대가 없어 서버 JVM의 기본
    // 시간대에 따라 값이 달라졌다 — 배포 컨테이너(UTC)가 만든 값을 브라우저가 KST로 읽어
    // 9시간 과거로 표시됐다. Document도 Instant를 쓴다.
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    protected AiJob() {
    }

    private AiJob(long requesterId, String scopeKey, String workspacePath, List<Long> documentIds) {
        this.requesterId = requesterId;
        this.scopeKey = scopeKey;
        this.workspacePath = workspacePath;
        this.documentIds = List.copyOf(documentIds);
        this.status = AiJobStatus.WAITING;
    }

    public static AiJob waiting(long requesterId, String scopeKey, String workspacePath, List<Long> documentIds) {
        return new AiJob(requesterId, scopeKey, workspacePath, documentIds);
    }

    /**
     * 이 작업이 문서별로 무엇을 하려는지와 걷어낼 옛 본문을 기록합니다.
     *
     * <p>비어 있으면 아무것도 남기지 않는다 — 전부 {@code document_added} 라는 뜻이고, 그것이 기본값이다.
     */
    public void recordPlan(Map<String, String> changeTypes, String removedMarkdown) {
        this.documentChangeTypes = changeTypes == null || changeTypes.isEmpty()
                ? null
                : Map.copyOf(changeTypes);
        this.removedMarkdown = removedMarkdown;
    }

    public Map<String, String> documentChangeTypes() {
        return documentChangeTypes == null ? Map.of() : Map.copyOf(documentChangeTypes);
    }

    public String removedMarkdown() {
        return removedMarkdown;
    }

    /** 이 작업이 그 문서에 하려던 일입니다. 기록이 없으면 비어 있습니다(= document_added). */
    public Optional<String> changeTypeOf(long documentId) {
        if (documentChangeTypes == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(documentChangeTypes.get(String.valueOf(documentId)));
    }

    /** 작업자가 이 작업을 집어 처리를 시작합니다. */
    public void claim(Instant leaseExpiresAt) {
        if (status != AiJobStatus.WAITING) {
            throw new IllegalStateException("WAITING 상태의 작업만 시작할 수 있습니다.");
        }
        status = AiJobStatus.PROCESSING;
        attempt++;
        this.leaseExpiresAt = leaseExpiresAt;
        if (startedAt == null) {
            startedAt = Instant.now();
        }
    }

    /** 작업자가 사라진 작업을 다시 대기로 돌립니다. 이미 끝낸 문서의 결과는 남겨 두 번 처리하지 않는다. */
    public void requeue() {
        requireProcessing();
        status = AiJobStatus.WAITING;
        leaseExpiresAt = null;
    }

    /** 서버가 꺼지기 전에 다시 대기로 돌려놓습니다. 작업이 서버를 죽인 것이 아니라 시도로 세지 않는다. */
    public void handBack() {
        requeue();
        restartCount++;
    }

    /** 작업자가 사라져 이어받은 횟수입니다. 서버를 정상적으로 다시 켠 것은 세지 않는다. */
    public int abandonedAttempts() {
        return attempt - restartCount;
    }

    /**
     * 집어 갈 때 받은 사본과 주인이 같은지 봅니다. 다른 작업자가 이어받았으면 시도 번호가 달라진다.
     *
     * <p>취소된 작업도 이미 시작한 문서까지는 같은 작업자가 마무리하므로 주인으로 본다. 단 임대가 비워지지 않았을 때만이다.
     * 마무리하던 작업자가 사라진 것으로 보고 정리하면 시도 번호는 그대로 두고 임대만 비우므로, 시도 번호만으로는 늦게
     * 깨어난 작업자를 가려낼 수 없다. 임대 갱신({@code AiJobRepository#renewLease})도 같은 기준으로 주인을 가린다.
     */
    public boolean isHeldBy(AiJob claimed) {
        return attempt == claimed.attempt
                && leaseExpiresAt != null
                && (status == AiJobStatus.PROCESSING || status == AiJobStatus.CANCELLED);
    }

    /** 더 처리할 것이 없어 작업자가 손을 뗍니다. */
    public void release() {
        leaseExpiresAt = null;
        removedMarkdown = null;
    }

    /**
     * 문서별 처리 결과를 기록하고 작업을 종료합니다.
     * 문서가 하나라도 성공하면 COMPLETED, 전부 실패하면 FAILED가 됩니다.
     */
    public void finish(List<DocumentParseResult> documentResults) {
        requireProcessing();
        this.documentResults = List.copyOf(documentResults);
        boolean anySucceeded = documentResults.stream().anyMatch(DocumentParseResult::success);
        if (anySucceeded) {
            this.status = AiJobStatus.COMPLETED;
            this.failureReason = null;
        } else {
            this.status = AiJobStatus.FAILED;
            this.failureReason = TextLimit.cut(firstFailureReason(documentResults), FAILURE_REASON_MAX_LENGTH);
        }
        this.finishedAt = Instant.now();
        release();
    }

    /**
     * 문서 단위가 아니라 작업 자체가 실패한 경우입니다. (예: 문서 목록을 읽지 못함)
     */
    public void fail(String failureReason) {
        requireProcessing();
        this.status = AiJobStatus.FAILED;
        this.failureReason = TextLimit.cut(failureReason, FAILURE_REASON_MAX_LENGTH);
        this.finishedAt = Instant.now();
        release();
    }

    /**
     * 아직 시작하지 않은 문서를 멈추라는 관리자 요청입니다. 이미 시작한 문서의 결과는
     * {@link #recordResult(DocumentParseResult)}로 계속 누적할 수 있습니다.
     */
    public void cancel() {
        if (status != AiJobStatus.WAITING && status != AiJobStatus.PROCESSING) {
            throw new IllegalStateException("대기 또는 처리 중인 작업만 취소할 수 있습니다.");
        }
        if (status == AiJobStatus.WAITING) {
            release();
        }
        status = AiJobStatus.CANCELLED;
        finishedAt = Instant.now();
    }

    /** 현재 처리 중이던 문서의 결과를 기존 JSON 결과에 누적한다. */
    public void recordResult(DocumentParseResult result) {
        if (status != AiJobStatus.PROCESSING && status != AiJobStatus.CANCELLED) {
            throw new IllegalStateException("처리 중이거나 취소된 작업에만 문서 결과를 기록할 수 있습니다.");
        }
        List<DocumentParseResult> updated = new java.util.ArrayList<>(documentResults());
        updated.removeIf(existing -> existing.documentId() == result.documentId());
        updated.add(result);
        documentResults = List.copyOf(updated);
    }

    private void requireProcessing() {
        if (status != AiJobStatus.PROCESSING) {
            throw new IllegalStateException("PROCESSING 상태의 작업만 종료할 수 있습니다.");
        }
    }

    private static String firstFailureReason(List<DocumentParseResult> documentResults) {
        return documentResults.stream()
                .filter(result -> !result.success())
                .map(DocumentParseResult::failureReason)
                .filter(reason -> reason != null && !reason.isBlank())
                .findFirst()
                .orElse("문서를 Wiki로 변환하지 못했습니다.");
    }

    @PrePersist
    void prePersist() {
        createdAt = Instant.now();
    }

    public Long id() {
        return id;
    }

    public long requesterId() {
        return requesterId;
    }

    public String scopeKey() {
        return scopeKey;
    }

    public String workspacePath() {
        return workspacePath;
    }

    public AiJobStatus status() {
        return status;
    }

    public List<Long> documentIds() {
        return List.copyOf(documentIds);
    }

    public int attempt() {
        return attempt;
    }

    public Instant leaseExpiresAt() {
        return leaseExpiresAt;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant startedAt() {
        return startedAt;
    }

    public Instant finishedAt() {
        return finishedAt;
    }

    public String failureReason() {
        return failureReason;
    }

    public List<DocumentParseResult> documentResults() {
        return documentResults == null ? List.of() : List.copyOf(documentResults);
    }

    /** 작업 결과에 영향을 준 Wiki의 ID·제목·삭제 여부 스냅샷입니다. */
    public record AffectedWiki(long wikiId, String title, boolean deleted) {

        /** 삭제 표시가 없던 기존 성공 결과는 살아 있는 Wiki입니다. */
        public AffectedWiki(long wikiId, String title) {
            this(wikiId, title, false);
        }
    }

    /**
     * 문서 한 건의 처리 결과입니다. ai_job.document_results JSON으로 저장됩니다.
     *
     * <p>{@code summary}는 FastAPI Wiki 변환 응답의 작업 요약이고,
     * {@code failureStage}는 오류 응답의 실패 단계입니다. 둘 다 없으면 {@code null}입니다.
     *
     * <p>{@code originalFileName}은 <b>그때 그 파일 이름의 스냅샷</b>입니다(S15P11B106-202).
     * 원본이 영구 삭제된 뒤에도 이 결과는 최소 1년 보존되므로(NFR-LOG-001), 이름을 함께
     * 남기지 않으면 이력에 문서 ID만 남아 무엇이 바뀌었는지 알 수 없다. 답변 출처의 제목
     * 스냅샷(구판 DR-021)·Wiki 채팅의 {@code wiki_title_snapshot}(구판 DR-024)과 같은 방식이다.
     * 이 필드가 생기기 전에 저장된 결과는 {@code null}이다.
     */
    public record DocumentParseResult(
            long documentId,
            String originalFileName,
            boolean success,
            String summary,
            String failureReason,
            String failureStage,
            List<AffectedWiki> affectedWikis
    ) {

        public DocumentParseResult {
            affectedWikis = affectedWikis == null ? List.of() : List.copyOf(affectedWikis);
        }

        public static DocumentParseResult succeeded(long documentId, String originalFileName, String summary) {
            return succeeded(documentId, originalFileName, summary, List.of());
        }

        public static DocumentParseResult succeeded(
                long documentId,
                String originalFileName,
                String summary,
                List<AffectedWiki> affectedWikis
        ) {
            return new DocumentParseResult(
                    documentId, originalFileName, true, summary, null, null, affectedWikis);
        }

        public static DocumentParseResult failed(
                long documentId, String originalFileName, String failureReason, String failureStage) {
            return failed(documentId, originalFileName, failureReason, failureStage, List.of());
        }

        public static DocumentParseResult failed(
                long documentId,
                String originalFileName,
                String failureReason,
                String failureStage,
                List<AffectedWiki> affectedWikis
        ) {
            return new DocumentParseResult(
                    documentId, originalFileName, false, null, failureReason, failureStage, affectedWikis);
        }
    }
}
