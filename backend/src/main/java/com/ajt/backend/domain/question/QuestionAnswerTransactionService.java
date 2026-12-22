package com.ajt.backend.domain.question;

import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.question.QuestionAskService.AuthorizedSources;
import com.ajt.backend.domain.question.dto.QuestionAskResponse;
import com.ajt.backend.domain.question.dto.QuestionAskSourceResponse;
import com.ajt.backend.domain.question.dto.QuestionEvidenceDocumentResponse;
import com.ajt.backend.global.ai.client.AnswerGenerationResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 질문·답변 저장만 담당합니다. AI 호출은 오래 걸려 트랜잭션 밖에 두므로 저장 단위를 여기로 분리합니다.
 */
@Service
public class QuestionAnswerTransactionService {

    private final AiQuestionRepository questionRepository;
    private final AiAnswerRepository answerRepository;
    private static final String UNTITLED_SOURCE = "제목 없는 자료";

    private final AnswerSourceRepository answerSourceRepository;

    public QuestionAnswerTransactionService(
            AiQuestionRepository questionRepository,
            AiAnswerRepository answerRepository,
            AnswerSourceRepository answerSourceRepository
    ) {
        this.questionRepository = questionRepository;
        this.answerRepository = answerRepository;
        this.answerSourceRepository = answerSourceRepository;
    }

    /**
     * 질문을 먼저 남깁니다. AI 호출 전에 저장해 실패해도 이력이 남고, 발급된 ID를 요청에 싣습니다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AiQuestion saveQuestion(Member member, String conversationKey, String content) {
        return questionRepository.save(AiQuestion.create(
                member, conversationKey, content, null, false, null));
    }

    /**
     * 답변과 출처를 저장하고 응답을 만듭니다.
     *
     * <p>수정(S15P11B106-169): {@code questionType}이 AI 응답으로 옮겨왔으므로 인자로 받지 않고
     * 응답에서 읽는다. 출처 제목도 <b>AI가 준 값을</b> 저장한다 — 에이전트가 읽은 기록의
     * 제목이고 계약이 필수로 정한 값이다. 비어 오면 그 Wiki·일정의 지금 제목으로 채운다. <b>열람 권한만</b> 백엔드가 다시 걸러
     * ({@code authorized}) 권한 밖 ID는 저장·응답에서 뺀다.
     *
     * <p>{@code sources}가 비어 있는 것은 정상이다 — 근거를 찾지 못한 답변이며
     * {@code answer_source} 행이 0건이 된다 (FR-QNA-007).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public QuestionAskResponse saveAnswer(
            long questionId,
            String conversationKey,
            AnswerGenerationResponse answer,
            AuthorizedSources authorized,
            Function<List<Long>, List<QuestionEvidenceDocumentResponse>> evidenceLoader
    ) {
        AiQuestion question = questionRepository.findById(questionId)
                .orElseThrow(() -> new IllegalStateException("질문을 찾을 수 없습니다: " + questionId));
        QuestionType questionType = questionTypeOf(answer);
        question.recordSuccess(questionType);

        AiAnswer saved = answerRepository.save(AiAnswer.create(question, answer.answer()));

        List<QuestionAskSourceResponse> sources = new ArrayList<>();
        for (AnswerGenerationResponse.Source source : answer.sources()) {
            if (source.isWiki()) {
                Long wikiId = parseId(source.wikiId());
                if (!authorized.allowsWiki(wikiId)) {
                    // 열람 권한이 없거나 그 사이 삭제된 Wiki다. 저장·응답에서 제외한다.
                    continue;
                }
                String title = titleOr(source.title(), authorized.wikiTitle(wikiId));
                answerSourceRepository.save(AnswerSource.wiki(saved, wikiId, title));
                sources.add(QuestionAskSourceResponse.wiki(
                        String.valueOf(wikiId),
                        title,
                        evidenceLoader.apply(authorized.wikiDocumentRefs().getOrDefault(wikiId, List.of()))
                ));
                continue;
            }
            if (source.isSchedule()) {
                Long scheduleId = parseId(source.scheduleId());
                if (!authorized.allowsSchedule(scheduleId)) {
                    continue;
                }
                String title = titleOr(source.title(), authorized.scheduleTitle(scheduleId));
                answerSourceRepository.save(AnswerSource.schedule(saved, scheduleId, title));
                sources.add(QuestionAskSourceResponse.schedule(String.valueOf(scheduleId), title));
            }
        }

        return new QuestionAskResponse(
                conversationKey,
                String.valueOf(questionId),
                questionType.apiValue(),
                answer.answer(),
                List.copyOf(sources),
                saved.getCreatedAt()
        );
    }

    /** AI 호출이 실패한 질문에 사유를 남깁니다. 답변은 저장하지 않습니다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(long questionId, String failureReason) {
        questionRepository.findById(questionId)
                .ifPresent(question -> question.recordFailure(failureReason));
    }

    /** 멀티턴 문맥에 쓸 최근 질문과 답변입니다. 물은 순서대로 돌려준다. */
    @Transactional(readOnly = true)
    public List<AiAnswer> recentAnswers(long memberId, String conversationKey, int limit) {
        return answerRepository.findRecentInConversation(memberId, conversationKey, Limit.of(limit)).reversed();
    }

    /**
     * AI가 정한 질문 유형입니다. 모르는 값이 오면 답변을 버리지 않고 출처의 종류로 정한다 — Wiki 와 일정이
     * 섞였으면 mixed, 일정만이면 schedule, 그 밖에는 wiki.
     */
    private static QuestionType questionTypeOf(AnswerGenerationResponse answer) {
        try {
            return QuestionType.fromApiValue(answer.questionType());
        } catch (IllegalArgumentException unknown) {
            boolean wiki = answer.sources().stream().anyMatch(AnswerGenerationResponse.Source::isWiki);
            boolean schedule = answer.sources().stream().anyMatch(AnswerGenerationResponse.Source::isSchedule);
            if (wiki && schedule) {
                return QuestionType.MIXED;
            }
            return schedule ? QuestionType.SCHEDULE : QuestionType.WIKI;
        }
    }

    /**
     * AI가 출처 제목을 비워 보내면 그 Wiki·일정의 지금 제목을 쓴다. {@code source_title}이 NOT NULL이라
     * 빈 제목 하나로 답변 저장 전체가 깨지던 것을 막는다. 둘 다 없으면 「제목 없는 자료」로 남긴다.
     */
    private static String titleOr(String aiTitle, String storedTitle) {
        if (aiTitle != null && !aiTitle.isBlank()) {
            return aiTitle.strip();
        }
        if (storedTitle != null && !storedTitle.isBlank()) {
            return storedTitle;
        }
        return UNTITLED_SOURCE;
    }

    private Long parseId(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException | NullPointerException exception) {
            return null;
        }
    }
}
