package com.ajt.backend.domain.document.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;

/**
 * 새 파일로 교체되기 전의 옛 파일입니다. 지금 쓰는 파일은 {@link Document} 에 있고 여기에는 지난 것만 둔다.
 *
 * <p>위키는 언제나 지금 파일만 근거로 쓴다. 옛 파일은 「그때 무엇이었나」를 확인하고 되돌리는 데만 쓴다.
 */
@Entity
@Table(name = "document_version", uniqueConstraints = @UniqueConstraint(
        name = "uk_document_version_no", columnNames = {"document_id", "version_no"}))
public class DocumentVersion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "document_version_id")
    private Long id;

    @Column(name = "document_id", nullable = false)
    private long documentId;

    @Column(name = "version_no", nullable = false)
    private int versionNo;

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

    @Column(name = "content_hash", length = 64)
    private String contentHash;

    /** 다음 버전의 파일을 올린 사람입니다. 관리자가 남의 파일을 합쳤으면 관리자가 아니라 그 파일을 올린 사람이다. */
    @Column(name = "replaced_by", nullable = false)
    private long replacedBy;

    @Column(name = "replaced_at", nullable = false)
    private Instant replacedAt;

    /** 보관 설정에 따라 파일을 지운 시각입니다. 다음 버전을 올린 사람이 이 행에 있어 행은 지우지 않는다. */
    @Column(name = "file_removed_at")
    private Instant fileRemovedAt;

    protected DocumentVersion() {
    }

    /** 교체되기 직전의 문서를 그대로 옮겨 적습니다. */
    public static DocumentVersion archive(Document document, long replacedBy) {
        DocumentVersion version = new DocumentVersion();
        version.documentId = document.id();
        version.versionNo = document.versionNo();
        version.originalFileName = document.originalFileName();
        version.originalPath = document.originalPath();
        version.parsedPath = document.parsedPath();
        version.mimeType = document.mimeType();
        version.fileSize = document.fileSize();
        version.contentHash = document.contentHash();
        version.replacedBy = replacedBy;
        version.replacedAt = Instant.now();
        return version;
    }

    public void markFileRemoved() {
        this.fileRemovedAt = Instant.now();
    }

    public boolean isFileRemoved() {
        return fileRemovedAt != null;
    }

    public long documentId() {
        return documentId;
    }

    public int versionNo() {
        return versionNo;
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

    public String mimeType() {
        return mimeType;
    }

    public long fileSize() {
        return fileSize;
    }

    public String contentHash() {
        return contentHash;
    }

    public long replacedBy() {
        return replacedBy;
    }

    public Instant replacedAt() {
        return replacedAt;
    }
}
