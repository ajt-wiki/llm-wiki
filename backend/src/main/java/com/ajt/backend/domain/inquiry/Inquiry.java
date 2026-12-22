package com.ajt.backend.domain.inquiry;

import com.ajt.backend.domain.member.Member;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import lombok.Getter;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 문의 엔티티입니다.
 * 등록자(author)와 등록자가 직접 선택한 담당자(assignee)를 함께 보관하며,
 * 첨부 이미지 메타데이터는 별도 테이블 없이 JSON 컬럼에 저장합니다.
 *
 * <p>바뀐 컬럼만 고쳐 쓴다. 담당자를 넘기는 사이 답이 달려도, 답을 저장하는 쪽이 읽어 둔 옛 담당자로
 * 넘긴 담당자를 덮어쓰지 않는다.
 */
@Getter
@Entity
@DynamicUpdate
@Table(name = "inquiry")
public class Inquiry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "inquiry_id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "member_id", nullable = false)
    private Member author;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assignee_id", nullable = false)
    private Member assignee;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private InquiryPriority priority;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private InquiryStatus status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "attachment_refs", nullable = false)
    private List<InquiryAttachment> attachmentRefs = List.of();

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * 쓴 사람이 지금 답을 열어 본 때. 답이 달리거나 고쳐지면 비워 「새 답변」으로 알린다.
     * 열어 볼 때는 InquiryRepository.markReadByAuthor 로 이 컬럼만 고친다(수정 시각을 건드리지 않는다).
     */
    @Column(name = "author_read_at")
    private Instant authorReadAt;

    protected Inquiry() {
    }

    private Inquiry(Member author, Member assignee, String title, String content, InquiryPriority priority) {
        this.author = Objects.requireNonNull(author, "등록자는 필수입니다.");
        this.assignee = Objects.requireNonNull(assignee, "담당자는 필수입니다.");
        this.title = requireTitle(title);
        this.content = requireContent(content);
        this.priority = Objects.requireNonNull(priority, "우선순위는 필수입니다.");
        this.status = InquiryStatus.PENDING;
    }

    public static Inquiry create(Member author, Member assignee, String title, String content, InquiryPriority priority) {
        return new Inquiry(author, assignee, title, content, priority);
    }

    /**
     * 저장 후 발급된 문의 ID로 첨부 경로를 만든 뒤, 첨부 메타데이터를 반영합니다.
     */
    public void attach(List<InquiryAttachment> attachments) {
        this.attachmentRefs = List.copyOf(attachments);
        touch();
    }

    /** 다른 담당자에게 넘깁니다. 넘겨받을 사람이 맡을 수 있는지는 부르는 쪽이 잠가서 확인한다. */
    public void changeAssignee(Member next) {
        this.assignee = Objects.requireNonNull(next, "담당자는 필수입니다.");
        touch();
    }

    /**
     * 답변이 등록되면 처리 완료 상태로 전환합니다.
     */
    public void markAnswered() {
        this.status = InquiryStatus.DONE;
        touch();
    }

    /** 답이 달리거나 고쳐졌습니다. 답한 사람이 쓴 사람 본인이 아니면 쓴 사람에게 새로 알린다. */
    public void answeredBy(Member responder) {
        markAnswered();
        this.authorReadAt = author.getId().equals(responder.getId()) ? Instant.now() : null;
    }

    /** 답을 받은 뒤 쓴 사람이 아직 열어 보지 않았는지. */
    public boolean hasUnreadAnswer() {
        return status == InquiryStatus.DONE && authorReadAt == null;
    }

    /**
     * 답변이 삭제되면 다시 답변 대기 상태로 되돌립니다.
     */
    public void markPending() {
        this.status = InquiryStatus.PENDING;
        touch();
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

    private String requireTitle(String title) {
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("제목은 필수 입력 항목입니다.");
        }
        String trimmed = title.trim();
        if (trimmed.length() > 200) {
            throw new IllegalArgumentException("제목은 200자 이하로 입력해야 합니다.");
        }
        return trimmed;
    }

    private String requireContent(String content) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("내용은 필수 입력 항목입니다.");
        }
        return content;
    }

    private void touch() {
        updatedAt = Instant.now();
    }
}
