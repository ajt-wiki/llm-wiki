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
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "document")
public class Document {

    /** AI 오류 본문이 길어도 실패로 남도록 이 길이에 맞춘다. */
    private static final int FAILURE_REASON_MAX_LENGTH = 1000;

    /** 지운 자료를 되살릴 수 있는 날 수입니다. 지나면 지난 버전까지 파일째 지운다. */
    public static final int TRASH_DAYS = 30;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "document_id")
    private Long id;

    @Column(name = "uploader_id", nullable = false)
    private long uploaderId;

    // 확정 전 업로드는 카테고리가 없다(S15P11B106-276). 확정(PATCH)에서 채워진다.
    @Column(name = "document_category_id")
    private Long documentCategoryId;

    @Column(name = "scope_key", nullable = false, length = 255)
    private String scopeKey;

    @Column(name = "original_file_name", nullable = false, length = 255)
    private String originalFileName;

    @Column(name = "original_path", nullable = false, length = 500)
    private String originalPath;

    @Column(name = "parsed_path", length = 500)
    private String parsedPath;

    @Column(name = "mime_type", nullable = false, length = 100)
    private String mimeType;

    @Column(name = "file_size", nullable = false)
    private long fileSize;

    /** 파일 내용의 SHA-256 입니다. 한 공간에 같은 파일이 두 번 등록되지 않게 하는 데 쓴다. */
    @Column(name = "content_hash", length = 64)
    private String contentHash;

    /** 지금 파일이 몇 번째 버전인지입니다. 교체가 위키까지 반영된 순간에만 늘어난다. */
    @Column(name = "version_no", nullable = false)
    private int versionNo = 1;

    /**
     * 보관 설정과 관계없이 옛 버전의 파일을 모두 남길지입니다. 공간 관리자가 켠다.
     *
     * <p>문서를 읽고 저장하는 다른 작업이 옛 값으로 덮어쓰지 못하게 따로 고친다
     * ({@code DocumentRepository.changeKeepAllVersions}).
     */
    @Column(name = "keep_all_versions", nullable = false, updatable = false)
    private boolean keepAllVersions;

    /**
     * 옮기기 전 공간의 위키에서 아직 이 자료 내용을 빼지 못한 공간입니다. 빼면 비운다.
     *
     * <p>옮긴 뒤에는 두 공간의 작업이 함께 돈다. 새 공간 작업이 들고 있던 옛 값으로 덮어쓰지 못하게 따로 고친다
     * ({@code DocumentRepository.markRemovalPending}).
     */
    @Column(name = "pending_removal_scope_key", length = 255, updatable = false)
    private String pendingRemovalScopeKey;

    /**
     * 그 공간의 위키에 들어 있는 이 자료의 본문입니다. 빼거나 다시 맞출 때 AI 에 넘긴다. 빼면 비운다.
     *
     * <p>작업 행의 옛 본문은 작업이 끝나면 지우고, 자료의 지금 본문은 그 뒤에 바뀔 수 있어 여기에 따로 둔다.
     */
    @Column(name = "pending_removal_markdown", columnDefinition = "text", updatable = false)
    private String pendingRemovalMarkdown;

    /** 지운 때입니다. 지운 자료는 이때부터 {@link #TRASH_DAYS}일 동안 되살릴 수 있다. 지우지 않았으면 {@code null}. */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "deleted_by")
    private Long deletedBy;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "document_wiki_refs", nullable = false)
    private List<Long> documentWikiRefs = List.of();

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private DocumentStatus status;

    @Column(name = "failure_reason", length = FAILURE_REASON_MAX_LENGTH)
    private String failureReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "approval_status", nullable = false, length = 20)
    // 빠뜨려도 안전하게 승인 전이 기본이다. 자료를 만드는 쪽은 approveOnUpload 나 requestApproval 로 직접 정한다.
    private DocumentApproval approval = DocumentApproval.PENDING;

    @Column(name = "rejection_reason", length = 500)
    private String rejectionReason;

    @Column(name = "reviewed_by")
    private Long reviewedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    /** 올린 사람이 반려를 「내 자료」에서 본 때. 다시 검토되면 비운다. DocumentRepository.markRejectionsSeen 이 채운다. */
    @Column(name = "rejection_seen_at")
    private Instant rejectionSeenAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Document() {
    }

    private Document(
            long uploaderId,
            Long documentCategoryId,
            String scopeKey,
            String originalFileName,
            String originalPath,
            String mimeType,
            long fileSize
    ) {
        this.uploaderId = uploaderId;
        this.documentCategoryId = documentCategoryId;
        this.scopeKey = scopeKey;
        this.originalFileName = originalFileName;
        this.originalPath = originalPath;
        this.mimeType = mimeType;
        this.fileSize = fileSize;
        this.status = DocumentStatus.UPLOADED;
    }

    public static Document uploaded(
            long uploaderId,
            Long documentCategoryId,
            String scopeKey,
            String originalFileName,
            String originalPath,
            String mimeType,
            long fileSize
    ) {
        return new Document(
                uploaderId,
                documentCategoryId,
                scopeKey,
                originalFileName,
                originalPath,
                mimeType,
                fileSize
        );
    }

    /**
     * 확인할 필요가 없는 자료를 올리면서 바로 승인합니다. 공간 관리자가 공간을 정해 올린 자료나 AI 고치기 지시처럼
     * 올린 사람이 곧 확인할 사람인 경우다. 따로 확인한 사람은 없다.
     */
    public Document approveOnUpload() {
        if (status != DocumentStatus.UPLOADED) {
            throw new IllegalStateException("AI 처리를 시작한 자료는 올릴 때처럼 승인할 수 없습니다.");
        }
        review(DocumentApproval.APPROVED, null, null);
        return this;
    }

    /** 공간 관리자의 확인을 받게 합니다. 반려된 자료를 고쳤을 때도 이리로 돌아온다. */
    public void requestApproval() {
        if (status != DocumentStatus.UPLOADED) {
            throw new IllegalStateException("AI 처리를 시작한 자료는 승인 대기로 되돌릴 수 없습니다.");
        }
        review(DocumentApproval.PENDING, null, null);
    }

    public void approve(long reviewerId) {
        review(DocumentApproval.APPROVED, reviewerId, null);
    }

    public void reject(long reviewerId, String reason) {
        review(DocumentApproval.REJECTED, reviewerId, reason);
    }

    private void review(DocumentApproval result, Long reviewerId, String reason) {
        this.approval = result;
        this.reviewedBy = reviewerId;
        this.reviewedAt = reviewerId == null ? null : Instant.now();
        this.rejectionReason = reason;
        this.rejectionSeenAt = null;
    }

    public void startParsing() {
        if (isDeleted()) {
            throw new IllegalStateException("지운 자료는 처리할 수 없습니다.");
        }
        if (!isApproved()) {
            throw new IllegalStateException("승인된 자료만 처리할 수 있습니다.");
        }
        if (status != DocumentStatus.UPLOADED) {
            throw new IllegalStateException("UPLOADED 상태의 문서만 파싱할 수 있습니다.");
        }
        status = DocumentStatus.PARSING;
    }

    public void cancel() {
        if (status != DocumentStatus.UPLOADED) {
            throw new IllegalStateException("UPLOADED 상태의 문서만 취소할 수 있습니다.");
        }
        status = DocumentStatus.CANCELLED;
    }

    /** 작업자가 사라져 처리하다 만 문서를 처음부터 다시 처리할 수 있게 되돌립니다. 삭제 대기는 그대로 둔다. */
    public void resetInterrupted() {
        if (status == DocumentStatus.PARSING || status == DocumentStatus.PROCESSING) {
            status = DocumentStatus.UPLOADED;
        }
    }

    /** 이어서 처리하기를 포기한 문서를 실패로 남깁니다. 실패로 남아야 관리자가 다시 시도하거나 지울 수 있다. */
    public void failInterrupted(String failureReason) {
        if (isInProgress()) {
            this.failureReason = TextLimit.cut(failureReason, FAILURE_REASON_MAX_LENGTH);
            this.status = DocumentStatus.FAILED;
        }
    }

    public void cancelReplacement() {
        if (status == DocumentStatus.UPLOADED || status == DocumentStatus.PARSING || status == DocumentStatus.PROCESSING) {
            status = DocumentStatus.CANCELLED;
        }
    }

    public void completeParsing(String parsedPath) {
        completeParsing(parsedPath, List.of());
    }

    public void completeParsing(String parsedPath, List<Long> documentWikiRefs) {
        startWikiProcessing();
        this.parsedPath = parsedPath;
        this.documentWikiRefs = List.copyOf(documentWikiRefs);
    }

    public void startWikiProcessing() {
        ensureParsing();
        this.failureReason = null;
        this.status = DocumentStatus.PROCESSING;
    }

    public void publishReplacement(
            String fileName, String originalPath, String mimeType, long fileSize, String contentHash,
            String parsedPath, List<Long> affectedWikiIds
    ) {
        completeProcessing(affectedWikiIds);
        replaceFile(fileName, originalPath, mimeType, fileSize);
        this.contentHash = contentHash;
        this.parsedPath = parsedPath;
        this.versionNo++;
    }

    /**
     * Wiki 변환 결과까지 반영된 문서를 완료 처리합니다.
     * 변환으로 생성·수정된 Wiki가 문서의 참조 목록이 됩니다.
     */
    /**
     * 관리자 지시가 아무 위키 변경으로도 이어지지 않아 근거 연결을 회수할 때, 문서 상세의
     * 「연결 Wiki」(역참조)도 사실과 맞춥니다. (S15P11B106-303)
     */
    public void clearWikiRefs() {
        this.documentWikiRefs = List.of();
    }

    public void completeProcessing(List<Long> documentWikiRefs) {
        if (status != DocumentStatus.PROCESSING) {
            throw new IllegalStateException("PROCESSING 상태의 문서만 완료할 수 있습니다.");
        }
        this.documentWikiRefs = List.copyOf(documentWikiRefs);
        this.failureReason = null;
        this.status = DocumentStatus.COMPLETED;
    }

    public void failParsing(String failureReason) {
        ensureParsing();
        this.failureReason = TextLimit.cut(failureReason, FAILURE_REASON_MAX_LENGTH);
        this.status = DocumentStatus.FAILED;
    }

    /**
     * Wiki 변환 단계에서 실패한 문서를 실패 처리합니다.
     */
    public void failProcessing(String failureReason) {
        if (status != DocumentStatus.PROCESSING) {
            throw new IllegalStateException("PROCESSING 상태의 문서만 변환 실패로 처리할 수 있습니다.");
        }
        this.failureReason = TextLimit.cut(failureReason, FAILURE_REASON_MAX_LENGTH);
        this.status = DocumentStatus.FAILED;
    }

    /**
     * 삭제 요청을 받아 Wiki 걷어내기를 기다리는 상태로 표시합니다(S15P11B106-195).
     *
     * <p>행과 파일은 아직 지우지 않는다. 걷어내기가 성공한 뒤에 워커가 지운다.
     */
    public void markForDeletion() {
        if (isInProgress()) {
            throw new IllegalStateException("처리 중인 문서는 삭제 대상으로 표시할 수 없습니다.");
        }
        this.status = DocumentStatus.DELETING;
        this.failureReason = null;
    }

    /**
     * Wiki 걷어내기에 실패한 삭제를 실패 처리합니다(S15P11B106-195).
     *
     * <p>{@code failParsing}·{@code failProcessing}을 재사용하지 않는다 — 그 둘은 각각
     * {@code PARSING}·{@code PROCESSING}만 받는다. 실패 전이가 어느 상태에서 오는지 막아 두어야
     * 잘못된 순서로 부른 코드가 조용히 통과하지 않는다.
     */
    public void failDeleting(String failureReason) {
        if (status != DocumentStatus.DELETING) {
            throw new IllegalStateException("DELETING 상태의 문서만 삭제 실패로 처리할 수 있습니다.");
        }
        this.failureReason = TextLimit.cut(failureReason, FAILURE_REASON_MAX_LENGTH);
        this.status = DocumentStatus.FAILED;
    }

    /**
     * 위키에서 빼기 전에 삭제를 멈췄습니다. 지우는 중이 아니면 아무것도 하지 않는다. 그대로 두면 맡은 작업이 없는데도
     * 지우는 중으로 남아 다시 시도하거나 지울 수 없다.
     */
    public void stopDeleting() {
        if (status == DocumentStatus.DELETING) {
            failDeleting("지우기를 멈춰 위키에 내용이 남아 있습니다. 지우려면 「다시 시도」를 눌러 주세요.");
        }
    }

    /**
     * 위키에서 뺀 자료를 「지운 자료」로 옮깁니다. 위키에 반영되지 않은 자료로 돌아가므로, 되살리면 AI 가 다시 읽는다.
     *
     * @param memberId 지운 사람
     */
    public void moveToTrash(long memberId, Instant now) {
        if (status == DocumentStatus.PARSING || status == DocumentStatus.PROCESSING) {
            throw new IllegalStateException("처리 중인 문서는 지울 수 없습니다.");
        }
        this.status = DocumentStatus.UPLOADED;
        this.failureReason = null;
        this.documentWikiRefs = List.of();
        this.deletedAt = now;
        this.deletedBy = memberId;
    }

    /** 「지운 자료」에서 꺼냅니다. 위키에 넣으려면 AI 가 다시 읽어야 한다. */
    public void restoreFromTrash() {
        if (!isDeleted()) {
            throw new IllegalStateException("지운 자료가 아닙니다.");
        }
        this.deletedAt = null;
        this.deletedBy = null;
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    public Instant deletedAt() {
        return deletedAt;
    }

    public Long deletedBy() {
        return deletedBy;
    }

    /** 이때가 지나면 지운 자료를 파일째 지웁니다. 지우지 않았으면 {@code null}. */
    public Instant purgeAt() {
        return deletedAt == null ? null : deletedAt.plus(java.time.Duration.ofDays(TRASH_DAYS));
    }

    public void retryParsing() {
        if (status != DocumentStatus.FAILED && status != DocumentStatus.CANCELLED) {
            throw new IllegalStateException("FAILED 또는 CANCELLED 상태의 문서만 재시도할 수 있습니다.");
        }
        this.status = DocumentStatus.UPLOADED;
        this.failureReason = null;
    }

    /**
     * 파일 교체 확정(promote)이 커밋 후 실패한 경우처럼, 재처리를 시작하기도 전에 문서를 실패로 표시합니다(S15P11B106-146).
     * DB에는 이미 새 파일 메타데이터가 커밋됐지만 실제 파일이 최종 경로에 없을 수 있어, 문서 자체를 FAILED로 남겨
     * 다운로드/상세 조회에서 정상인 것처럼 보이지 않게 한다. 처리 중(PARSING/PROCESSING) 문서에는 쓰지 않는다.
     */
    public void failReplace(String failureReason) {
        if (isInProgress()) {
            throw new IllegalStateException("처리 중인 문서는 교체 실패로 표시할 수 없습니다.");
        }
        this.failureReason = TextLimit.cut(failureReason, FAILURE_REASON_MAX_LENGTH);
        this.status = DocumentStatus.FAILED;
    }

    public void recordContentHash(String contentHash) {
        this.contentHash = contentHash;
    }

    public void changeOriginalPath(String originalPath) {
        this.originalPath = originalPath;
    }

    /**
     * DOC: 원본 파일 교체. 파일명·저장경로·MIME·크기를 새 파일 기준으로 갱신한다.
     * 문서 ID·카테고리·공개범위(scopeKey)는 유지한다. 재처리 전환은 별도 호출({@link #markForReprocess()})로 한다.
     */
    public void replaceFile(String originalFileName, String originalPath, String mimeType, long fileSize) {
        this.originalFileName = originalFileName;
        this.originalPath = originalPath;
        this.mimeType = mimeType;
        this.fileSize = fileSize;
    }

    /**
     * 처리 중(파싱·변환·삭제 진행)인지 여부. 수정·교체·삭제 요청은 처리 중이면 거부한다(409).
     *
     * <p>{@code DELETING}이 포함된다(S15P11B106-195). 삭제 대기 문서는 걷어내기가 도는 중이므로
     * 수정·교체를 받으면 안 되고, {@code ensureScopeNotProcessing}이 같은 메서드를 쓰므로 그 범위의
     * 다른 Wiki 작업도 함께 막힌다 — 걷어내기와 다른 변환이 같은 범위를 동시에 고치면 안 된다.
     */
    public boolean isInProgress() {
        return status == DocumentStatus.PARSING
                || status == DocumentStatus.PROCESSING
                || status == DocumentStatus.DELETING;
    }

    /**
     * 재처리를 위해 문서를 UPLOADED로 되돌린다(실패/취소/완료 문서를 다시 파싱 대상으로).
     * 처리 중인 문서는 되돌릴 수 없다.
     */
    public void markForReprocess() {
        if (isInProgress()) {
            throw new IllegalStateException("처리 중인 문서는 재처리 대상으로 되돌릴 수 없습니다.");
        }
        this.status = DocumentStatus.UPLOADED;
        this.failureReason = null;
    }

    /** DOC-05 메타데이터 수정: 카테고리와 공개 범위(scopeKey)를 함께 변경한다. */
    public void changeCategoryAndScope(long documentCategoryId, String scopeKey) {
        this.documentCategoryId = documentCategoryId;
        this.scopeKey = scopeKey;
    }

    public void changeCategoryScopeAndPaths(long documentCategoryId, String scopeKey, String originalPath, String parsedPath) {
        changeCategoryAndScope(documentCategoryId, scopeKey);
        this.originalPath = originalPath;
        this.parsedPath = parsedPath;
    }

    @PrePersist
    void prePersist() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }

    public Long id() {
        return id;
    }

    public long uploaderId() {
        return uploaderId;
    }

    /** 확정 전 업로드는 null이다(S15P11B106-276). */
    public Long documentCategoryId() {
        return documentCategoryId;
    }

    /** 카테고리와 공개 범위가 모두 정해져 AI 작업에 넣을 수 있는 문서인지. */
    public boolean isClassified() {
        return documentCategoryId != null;
    }

    public String scopeKey() {
        return scopeKey;
    }

    public String originalFileName() {
        return originalFileName;
    }

    public String originalPath() {
        return originalPath;
    }

    public String parsedPath() {
        return parsedPath;
    }

    public List<Long> documentWikiRefs() {
        return List.copyOf(documentWikiRefs);
    }

    public String mimeType() {
        return mimeType;
    }

    public long fileSize() {
        return fileSize;
    }

    public String contentHash() {
        return contentHash;
    }

    public int versionNo() {
        return versionNo;
    }

    public boolean keepsAllVersions() {
        return keepAllVersions;
    }

    /** 옮기기 전 공간의 위키에 이 자료 내용이 남아 있으면 그 공간입니다. 없으면 {@code null}. */
    public String pendingRemovalScopeKey() {
        return pendingRemovalScopeKey;
    }

    public String pendingRemovalMarkdown() {
        return pendingRemovalMarkdown;
    }

    public DocumentStatus status() {
        return status;
    }

    public DocumentApproval approval() {
        return approval;
    }

    public boolean isApproved() {
        return approval == DocumentApproval.APPROVED;
    }

    public String rejectionReason() {
        return rejectionReason;
    }

    public Long reviewedBy() {
        return reviewedBy;
    }

    public Instant reviewedAt() {
        return reviewedAt;
    }

    public String failureReason() {
        return failureReason;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    private void ensureParsing() {
        if (status != DocumentStatus.PARSING) {
            throw new IllegalStateException("PARSING 상태의 문서만 파싱 결과를 처리할 수 있습니다.");
        }
    }
}
