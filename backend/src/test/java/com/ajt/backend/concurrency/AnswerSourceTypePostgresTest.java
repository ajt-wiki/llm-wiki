package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.question.AiAnswerRepository;
import com.ajt.backend.domain.question.AnswerSource;
import com.ajt.backend.domain.question.AnswerSourceRepository;
import com.ajt.backend.domain.question.QuestionService;
import com.ajt.backend.domain.question.dto.QuestionSourceResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.support.PostgresTestDatabase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 위키나 일정을 지우면 외래 키(ON DELETE SET NULL)가 출처의 번호를 비운다. 그 뒤에도 출처의 종류가 남는지 본다.
 * H2 시험은 엔티티로 표를 만들어 이 외래 키가 없으므로 실제 PostgreSQL 에서 확인한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@DisplayName("답변 출처의 종류 (PostgreSQL)")
class AnswerSourceTypePostgresTest {

    @Autowired private QuestionService questions;
    @Autowired private AiAnswerRepository answers;
    @Autowired private AnswerSourceRepository sources;
    @Autowired private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
    }

    @BeforeEach
    void seed() {
        jdbc.execute("""
                truncate table activity_log, answer_source, ai_answer, ai_question, schedule, wiki, wiki_category,
                    space_member, wiki_scope, member, department restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('본사')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'park@example.test', '박사원', 'x', 'MEMBER', 'APPROVED', 'ACTIVE')
                """);
        jdbc.update("insert into wiki_scope (scope_key, name, index_path) values ('ALL', '전체 공개', 'wiki/ALL/index.md')");
        jdbc.update("insert into wiki_category (scope_key, name) values ('ALL', '근태')");
        jdbc.update("""
                insert into wiki (wiki_category_id, scope_key, title, wiki_path)
                values (1, 'ALL', '휴가 규정', 'wiki/ALL/pages/1.md')
                """);
        jdbc.update("""
                insert into schedule (author_id, title, visibility_type, start_at, end_at, status)
                values (1, '8월 휴가 일정', 'ALL', current_timestamp, current_timestamp, 'APPROVED')
                """);
        jdbc.update("""
                insert into ai_question (member_id, conversation_key, content, question_type, success)
                values (1, 'chat-1', '연차 규정과 휴가 일정 알려줘', 'MIXED', true)
                """);
        jdbc.update("insert into ai_answer (ai_question_id, content) values (1, '다음과 같습니다.')");
    }

    @Test
    @DisplayName("근거로 쓴 위키와 일정을 지워도 지난 답의 출처 종류는 그대로다")
    void keepsTypeAfterSourceIsDeleted() {
        var answer = answers.findById(1L).orElseThrow();
        sources.save(AnswerSource.wiki(answer, 1L, "휴가 규정"));
        sources.save(AnswerSource.schedule(answer, 1L, "8월 휴가 일정"));

        jdbc.update("delete from wiki");
        jdbc.update("delete from schedule");

        List<QuestionSourceResponse> found = questions.findMyQuestions(
                new AuthenticatedMember(1L, "park@example.test", Role.MEMBER), null, null, null, null)
                .items().getFirst().sources();
        assertThat(found).containsExactlyInAnyOrder(
                new QuestionSourceResponse("wiki", null, null, "휴가 규정"),
                new QuestionSourceResponse("schedule", null, null, "8월 휴가 일정"));
    }

    @Test
    @DisplayName("변경 SQL 은 이미 있는 출처의 종류를 남은 번호로, 번호가 비었으면 질문 유형으로 채운다")
    void changeScriptFillsExistingRows() throws IOException {
        String script = Files.readString(
                Path.of("../docs/db/changes/2026-12-22-answer-source-type.sql"), StandardCharsets.UTF_8);
        List<String> types = jdbc.execute((ConnectionCallback<List<String>>) connection -> {
            try (var statement = connection.createStatement()) {
                try {
                    // 이 변경 전의 모양을 따로 만들어 그 위에 변경 SQL 을 돌린다.
                    statement.execute("""
                            drop schema if exists before_source_type cascade;
                            create schema before_source_type;
                            set search_path to before_source_type;
                            create table ai_question (ai_question_id bigint primary key, question_type varchar(30) null);
                            create table ai_answer (ai_answer_id bigint primary key, ai_question_id bigint not null);
                            create table answer_source (answer_source_id bigint primary key, ai_answer_id bigint not null,
                                wiki_id bigint null, schedule_id bigint null, source_title varchar(255) not null);
                            insert into ai_question values (1, 'WIKI'), (2, 'SCHEDULE'), (3, 'MIXED');
                            insert into ai_answer values (1, 1), (2, 2), (3, 3);
                            insert into answer_source values (1, 3, 7, null, '남은 위키'), (2, 3, null, 7, '남은 일정'),
                                (3, 1, null, null, '지워진 위키'), (4, 2, null, null, '지워진 일정'),
                                (5, 3, null, null, '섞인 질문의 지워진 출처');
                            """);
                    statement.execute(script);
                    List<String> filled = new ArrayList<>();
                    try (var rows = statement.executeQuery(
                            "select source_type from answer_source order by answer_source_id")) {
                        while (rows.next()) {
                            filled.add(rows.getString(1));
                        }
                    }
                    return filled;
                } finally {
                    // 연결은 풀로 돌아가므로 다른 시험이 이 스키마를 보지 않게 되돌린다.
                    statement.execute("rollback; set search_path to public; drop schema if exists before_source_type cascade;");
                }
            }
        });

        assertThat(types).containsExactly("WIKI", "SCHEDULE", "WIKI", "SCHEDULE", "WIKI");
    }
}
