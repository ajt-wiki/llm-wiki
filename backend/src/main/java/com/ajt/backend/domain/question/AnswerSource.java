package com.ajt.backend.domain.question;

import com.ajt.backend.global.text.TextLimit;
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
import jakarta.persistence.Table;
import lombok.Getter;

/**
 * 답변 출처입니다. Wiki 또는 일정 중 하나를 가리키며, 종류와 표시용 제목을 함께 보관합니다(FR-QNA-006).
 * wiki/schedule 원본 행이 삭제되면 FK는 SET NULL 되지만 source_type과 source_title은 남아 이력 표시가 유지됩니다.
 * 그래서 종류는 번호가 비었는지로 판단하지 않는다.
 */
@Getter
@Entity
@Table(name = "answer_source")
public class AnswerSource {

    private static final int SOURCE_TITLE_MAX_LENGTH = 255;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "answer_source_id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ai_answer_id", nullable = false)
    private AiAnswer answer;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 30)
    private AnswerSourceType type;

    @Column(name = "wiki_id")
    private Long wikiId;

    @Column(name = "schedule_id")
    private Long scheduleId;

    @Column(name = "source_title", nullable = false, length = SOURCE_TITLE_MAX_LENGTH)
    private String sourceTitle;

    protected AnswerSource() {
    }

    private AnswerSource(AiAnswer answer, AnswerSourceType type, Long wikiId, Long scheduleId, String sourceTitle) {
        this.answer = answer;
        this.type = type;
        this.wikiId = wikiId;
        this.scheduleId = scheduleId;
        // 제목은 AI 응답의 값이라 길이를 믿을 수 없다. 넘치면 답변까지 저장되지 않으므로 칸에 맞춘다.
        this.sourceTitle = TextLimit.cut(sourceTitle, SOURCE_TITLE_MAX_LENGTH);
    }

    public static AnswerSource wiki(AiAnswer answer, Long wikiId, String sourceTitle) {
        return new AnswerSource(answer, AnswerSourceType.WIKI, wikiId, null, sourceTitle);
    }

    public static AnswerSource schedule(AiAnswer answer, Long scheduleId, String sourceTitle) {
        return new AnswerSource(answer, AnswerSourceType.SCHEDULE, null, scheduleId, sourceTitle);
    }
}
