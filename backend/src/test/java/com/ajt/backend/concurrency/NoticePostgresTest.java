package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.inquiry.InquiryService;
import com.ajt.backend.domain.inquiry.dto.InquiryCreateRequest;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.notice.NoticeService;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.support.PostgresTestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 메뉴 알림(새 답변·새 반려)을 실제 PostgreSQL 에서 확인합니다.
 * 읽음 표시는 그 컬럼만 고치는 일괄 UPDATE 라, H2 와 다르게 동작하지 않는지와 변경 SQL 이 기존 데이터에 맞게 도는지를 본다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@DisplayName("메뉴 알림 (PostgreSQL)")
class NoticePostgresTest {

    private static final long KIM = 1L;
    private static final long PARK = 2L;

    @Autowired private InquiryService inquiries;
    @Autowired private NoticeService notices;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private AiClient aiClient;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            String root = Files.createTempDirectory("ajt-notice-test").toString();
            registry.add("ajt.document.storage.root-path", () -> root);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @BeforeEach
    void seed() {
        jdbc.execute("""
                truncate table activity_log, inquiry_reply, inquiry, document_version, document, document_category, ai_job,
                    space_member, wiki_scope, member, department restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('본사')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'kim@example.test', '김최고', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE'),
                       (1, 'park@example.test', '박사원', 'x', 'MEMBER', 'APPROVED', 'ACTIVE')
                """);
        jdbc.update("insert into wiki_scope (scope_key, name, index_path) values ('ALL', '전체 공개', 'wiki/ALL/index.md')");
    }

    @Test
    @DisplayName("쓴 사람이 답을 열어 보면 알림이 지워지고, 문의의 수정 시각은 그대로다")
    void readingAnswerKeepsUpdatedAt() {
        long inquiryId = Long.parseLong(inquiries.create(login(PARK, Role.MEMBER), InquiryCreateRequest.of(
                KIM, "연차 문의", "남은 연차는 돈으로 받나요?", "normal", List.of())).inquiryId());
        inquiries.upsertAnswer(login(KIM, Role.SUPER_ADMIN), inquiryId, "네, 받습니다.");
        assertThat(notices.find(login(PARK, Role.MEMBER)).unreadAnswerCount()).isEqualTo(1);
        Timestamp answeredAt = updatedAt("inquiry", inquiryId);

        inquiries.getInquiry(login(PARK, Role.MEMBER), inquiryId);

        assertThat(notices.find(login(PARK, Role.MEMBER)).unreadAnswerCount()).isZero();
        assertThat(updatedAt("inquiry", inquiryId)).isEqualTo(answeredAt);
        inquiries.upsertAnswer(login(KIM, Role.SUPER_ADMIN), inquiryId, "네, 연말에 받습니다.");
        assertThat(notices.find(login(PARK, Role.MEMBER)).unreadAnswerCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("반려된 내 자료는 내 자료를 볼 때까지 알리고, 자료의 수정 시각은 그대로다")
    void seeingRejectionsKeepsUpdatedAt() {
        jdbc.update("""
                insert into document (uploader_id, scope_key, original_file_name, original_path, mime_type, file_size,
                    status, approval_status, rejection_reason, reviewed_by, reviewed_at)
                values (2, 'ALL', '규정.md', 'wiki/ALL/sources/규정.md', 'text/markdown', 1,
                    'UPLOADED', 'REJECTED', '오래된 규정입니다.', 1, current_timestamp)
                """);
        Timestamp rejectedAt = updatedAt("document", 1L);
        assertThat(notices.find(login(PARK, Role.MEMBER)).newRejectionCount()).isEqualTo(1);

        notices.markRejectionsSeen(login(PARK, Role.MEMBER));

        assertThat(notices.find(login(PARK, Role.MEMBER)).newRejectionCount()).isZero();
        assertThat(updatedAt("document", 1L)).isEqualTo(rejectedAt);
    }

    @Test
    @DisplayName("변경 SQL 은 이미 답을 받은 문의와 이미 반려된 자료를 본 것으로 채운다")
    void changeScriptMarksExistingAsSeen() throws IOException {
        String script = Files.readString(Path.of("../docs/db/changes/2026-12-20-inquiry-notices.sql"), StandardCharsets.UTF_8);
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (var statement = connection.createStatement()) {
                try {
                    // 이 변경 전의 모양을 따로 만들어 그 위에 변경 SQL 을 돌린다.
                    statement.execute("""
                            drop schema if exists before_notices cascade;
                            create schema before_notices;
                            set search_path to before_notices;
                            create table inquiry (inquiry_id bigint primary key, member_id bigint not null,
                                status varchar(30) not null, updated_at timestamp(6) not null);
                            create table document (document_id bigint primary key, approval_status varchar(20) not null,
                                reviewed_at timestamp(6) null, updated_at timestamp(6) not null);
                            insert into inquiry values (1, 2, 'DONE', '2026-12-01 09:00'), (2, 2, 'PENDING', '2026-12-02 09:00');
                            insert into document values (1, 'REJECTED', '2026-12-03 09:00', '2026-12-03 10:00'),
                                (2, 'PENDING', null, '2026-12-04 09:00');
                            """);
                    statement.execute(script);
                    try (var rows = statement.executeQuery("""
                            select (select count(*) from inquiry where author_read_at is null and status = 'DONE')
                                 + (select count(*) from document where rejection_seen_at is null and approval_status = 'REJECTED'),
                                   (select count(*) from inquiry where author_read_at is null)
                                 + (select count(*) from document where rejection_seen_at is null)
                            """)) {
                        rows.next();
                        assertThat(rows.getLong(1)).as("본 것으로 채우지 않은 옛 알림").isZero();
                        assertThat(rows.getLong(2)).as("답을 기다리는 문의와 검토 전 자료는 비워 둔다").isEqualTo(2);
                    }
                } finally {
                    // 연결은 풀로 돌아가므로 다른 시험이 이 스키마를 보지 않게 되돌린다.
                    statement.execute("set search_path to public; drop schema if exists before_notices cascade;");
                }
            }
            return null;
        });
    }

    private Timestamp updatedAt(String table, long id) {
        return jdbc.queryForObject(
                "select updated_at from " + table + " where " + table + "_id = ?", Timestamp.class, id);
    }

    private static AuthenticatedMember login(long memberId, Role role) {
        return new AuthenticatedMember(memberId, "user@example.test", role);
    }
}
