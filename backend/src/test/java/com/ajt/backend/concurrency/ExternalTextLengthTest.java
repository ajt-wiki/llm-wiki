package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.ajt.backend.domain.document.api.DocumentUploadRequest;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.service.AiJobQueue;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.document.service.DocumentParseWorker;
import com.ajt.backend.domain.document.service.DocumentUploadService;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.question.AiQuestion;
import com.ajt.backend.domain.question.AiQuestionRepository;
import com.ajt.backend.domain.question.QuestionAnswerTransactionService;
import com.ajt.backend.domain.question.QuestionAskService.AuthorizedSources;
import com.ajt.backend.domain.schedule.service.ScheduleSourceService;
import com.ajt.backend.domain.space.SpaceService;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.AiClientException;
import com.ajt.backend.global.ai.client.AiClientFailureType;
import com.ajt.backend.global.ai.client.AnswerGenerationResponse;
import com.ajt.backend.global.ai.client.ScheduleExtractionResponse;
import com.ajt.backend.global.ai.client.SourceParseRequest;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.support.PostgresTestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * AI 서버가 보낸 긴 글을 길이가 정해진 칸에 넣어도 저장이 깨지지 않는지 실제 PostgreSQL 로 확인합니다.
 *
 * <p>H2 시험은 AI 를 흉내 내며 저장소까지 흉내 내 칸 길이를 보지 못한다. 칸을 넘으면 실패 이유조차 남지 않고 자료가
 * 「처리 중」으로 굳으므로, 바깥에서 온 글은 칸에 맞게 앞부분만 남기고 「…」를 붙인다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@DisplayName("바깥에서 온 긴 글을 길이가 정해진 칸에 저장")
class ExternalTextLengthTest {

    private static final long KIM = 1L;
    private static final String LONG_ERROR = "AI 서버 오류: " + "가".repeat(5000);

    @Autowired private SpaceService spaces;
    @Autowired private DocumentUploadService uploads;
    @Autowired private AiJobQueue queue;
    @Autowired private DocumentParseWorker worker;
    @Autowired private ScheduleSourceService scheduleSources;
    @Autowired private QuestionAnswerTransactionService answers;
    @Autowired private AiQuestionRepository questions;
    @Autowired private MemberRepository members;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private AiClient aiClient;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            String root = Files.createTempDirectory("ajt-text-length-test").toString();
            registry.add("ajt.document.storage.root-path", () -> root);
            registry.add("ajt.schedule.source-storage.root-path", () -> root);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @BeforeEach
    void seed() {
        jdbc.execute("""
                truncate table activity_log, answer_source, ai_answer, ai_question, inquiry_reply, inquiry,
                    wiki_chat_message, wiki_search_chunk, wiki, wiki_category, ai_job, document_version, document,
                    document_category, schedule_space, schedule, space_member, wiki_scope, member, department
                    restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('본사')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'kim@example.test', '김최고', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE')
                """);
        when(currentMember.currentMember()).thenReturn(new CurrentMember(KIM));
    }

    @Test
    @DisplayName("AI 가 5000자짜리 오류를 보내도 자료와 작업은 실패로 남고, 이유는 앞부분만 1000자로 남는다")
    void longAiFailureReasonIsRecorded() {
        String scopeKey = spaces.create(admin(), "영업").scopeKey();
        long categoryId = jdbc.queryForObject(
                "select min(document_category_id) from document_category where scope_key = ?", Long.class, scopeKey);
        uploads.upload(DocumentUploadRequest.of(List.of(file("규정.md")), categoryId, scopeKey));
        when(aiClient.parseSource(any())).thenThrow(new AiClientException(
                AiClientFailureType.BAD_REQUEST, 400, "BAD_REQUEST", LONG_ERROR, List.of(), null));
        AiJob claimed = queue.claimNext().orElseThrow();

        worker.parse(claimed);

        Map<String, Object> document = jdbc.queryForMap("select status, failure_reason from document");
        assertThat(document.get("status")).isEqualTo("FAILED");
        assertCut((String) document.get("failure_reason"), 1000);
        Map<String, Object> job = jdbc.queryForMap("select status, failure_reason from ai_job");
        assertThat(job.get("status")).isEqualTo("FAILED");
        assertCut((String) job.get("failure_reason"), 1000);
    }

    @Test
    @DisplayName("질문 답변이 5000자짜리 오류로 실패해도 그 이유가 남는다")
    void longQuestionFailureReasonIsRecorded() {
        long questionId = question();

        answers.markFailed(questionId, LONG_ERROR);

        assertCut(jdbc.queryForObject(
                "select failure_reason from ai_question where ai_question_id = ?", String.class, questionId), 1000);
    }

    @Test
    @DisplayName("AI 가 출처 제목을 길게 보내도 답변과 출처가 저장된다")
    void longAnswerSourceTitleIsStored() {
        long questionId = question();
        long scheduleId = jdbc.queryForObject("""
                insert into schedule (author_id, title, visibility_type, start_at, end_at, status)
                values (1, '회의', 'PERSONAL', now(), now(), 'APPROVED') returning schedule_id
                """, Long.class);
        String longTitle = "출처 " + "나".repeat(400);

        answers.saveAnswer(questionId, "c1",
                new AnswerGenerationResponse("답입니다", List.of(new AnswerGenerationResponse.Source(
                        "schedule", null, String.valueOf(scheduleId), longTitle)), "schedule"),
                new AuthorizedSources(Map.of(), Set.of(scheduleId)), ids -> List.of());

        assertCut(jdbc.queryForObject("select source_title from answer_source", String.class), 255);
    }

    @Test
    @DisplayName("AI 가 뽑은 일정의 제목·장소·대상이 칸보다 길어도 확인할 일정으로 저장된다")
    void longExtractedScheduleFieldsAreStored() {
        when(aiClient.parseSource(any())).thenAnswer(invocation -> {
            SourceParseRequest request = invocation.getArgument(0);
            return new SourceParseResponse("parse", SourceType.SCHEDULE, request.sourceId(), "# 일정", List.of());
        });
        when(aiClient.extractSchedules(any())).thenReturn(new ScheduleExtractionResponse("extracted", List.of(
                new ScheduleExtractionResponse.ExtractedSchedule(1, "제목 " + "다".repeat(300), "본문",
                        "대상 " + "라".repeat(600), "장소 " + "마".repeat(300), "all", List.of(),
                        "2027-01-05T01:00:00Z", "2027-01-05T02:00:00Z")), List.of()));

        scheduleSources.upload(admin(), file("일정.md"), "all", List.of());

        Map<String, Object> schedule = jdbc.queryForMap("select title, target_text, location, status from schedule");
        assertThat(schedule.get("status")).isEqualTo("DRAFT");
        assertCut((String) schedule.get("title"), 200);
        assertCut((String) schedule.get("target_text"), 500);
        assertCut((String) schedule.get("location"), 200);
    }

    private long question() {
        Member kim = members.findById(KIM).orElseThrow();
        return questions.save(AiQuestion.create(kim, "c1", "휴가 규정은?", null, false, null)).getId();
    }

    private static void assertCut(String stored, int limit) {
        assertThat(stored).hasSize(limit).endsWith("…");
    }

    private static AuthenticatedMember admin() {
        return new AuthenticatedMember(KIM, "kim@example.test", Role.SUPER_ADMIN);
    }

    private static MockMultipartFile file(String name) {
        return new MockMultipartFile("file", name, "text/markdown", name.getBytes(StandardCharsets.UTF_8));
    }
}
