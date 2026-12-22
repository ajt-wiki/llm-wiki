package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.ajt.backend.domain.document.api.DocumentCategoryCreateRequest;
import com.ajt.backend.domain.document.service.DocumentCategoryService;
import com.ajt.backend.support.PostgresTestDatabase;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.domain.document.api.DocumentUploadRequest;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.document.service.DocumentUploadService;
import com.ajt.backend.domain.inquiry.InquiryService;
import com.ajt.backend.domain.inquiry.dto.InquiryCreateRequest;
import com.ajt.backend.domain.member.MemberService;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.member.dto.UserUpdateRequest;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.domain.space.SpaceService;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 권한을 바꾸는 요청이 겹쳐도 지켜야 할 것을 실제 PostgreSQL 로 확인합니다.
 *
 * <p>한 번의 우연에 기대지 않도록 같은 경합을 여러 번 되풀이한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Timeout(120)
@DisplayName("공간 권한 동시 변경")
class SpacePermissionConcurrencyTest {

    private static final int ROUNDS = 20;
    private static final long KIM = 1L;
    private static final long LEE = 2L;
    private static final long PARK = 3L;

    /** 비활성 계정이 맡아 아무도 답할 수 없는 문의입니다. */
    private static final String ORPHANED_INQUIRY = """
            inquiry i join member m on m.member_id = i.assignee_id
            where i.status = 'PENDING' and m.account_status <> 'ACTIVE'
            """;

    @Autowired private SpaceService spaces;
    @Autowired private MemberService members;
    @Autowired private InquiryService inquiries;
    @Autowired private DocumentUploadService uploads;
    @Autowired private DocumentCategoryService categories;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;
    @Autowired private EntityManager entityManager;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private AiClient aiClient;

    private final ExecutorService threads = Executors.newCachedThreadPool();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            String root = Files.createTempDirectory("ajt-space-test").toString();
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
                       (1, 'lee@example.test', '이최고', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE'),
                       (1, 'park@example.test', '박사원', 'x', 'MEMBER', 'APPROVED', 'ACTIVE')
                """);
        when(currentMember.currentMember()).thenReturn(new CurrentMember(KIM));
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("최고관리자 둘이 동시에 서로를 내려도 한 명은 남는다")
    void superAdminsCannotDemoteEachOther() throws Exception {
        UserUpdateRequest demote = new UserUpdateRequest();
        demote.setRole("member");
        for (int round = 0; round < ROUNDS; round++) {
            jdbc.update("update member set role = 'SUPER_ADMIN' where member_id in (1, 2)");

            List<Object> results = together(
                    () -> members.updateUser(admin(KIM), LEE, demote),
                    () -> members.updateUser(admin(LEE), KIM, demote));

            assertThat(count("member where role = 'SUPER_ADMIN'")).as("%d번째", round).isEqualTo(1);
            assertThat(errorsOf(results)).containsExactly(ErrorCode.ADMIN_PERMISSION_REQUIRED);
        }
    }

    @Test
    @DisplayName("두 사람이 같은 사람을 같은 공간에 동시에 넣어도 한 번만 들어가고 오류가 나지 않는다")
    void addingSameMemberTwiceKeepsOneRow() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String scopeKey = space("공간 " + round);

            List<Object> results = together(
                    () -> spaces.putMember(admin(KIM), scopeKey, PARK, SpaceRole.MEMBER),
                    () -> spaces.putMember(admin(LEE), scopeKey, PARK, SpaceRole.MEMBER));

            assertThat(errorsOf(results)).as("%d번째", round).isEmpty();
            assertThat(count("space_member where scope_key = '%s' and member_id = 3".formatted(scopeKey)))
                    .isEqualTo(1);
        }
    }

    @Test
    @DisplayName("한 명은 가입을 승인하고 한 명은 거절하면 먼저 한 쪽만 되고 기록도 하나만 남는다")
    void signupIsDecidedOnce() throws Exception {
        String scopeKey = space("공간");
        for (int round = 0; round < ROUNDS; round++) {
            long userId = jdbc.queryForObject("""
                    insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                    values (1, ?, '신청자', 'x', 'MEMBER', 'PENDING', 'INACTIVE') returning member_id
                    """, Long.class, "pending%d@example.test".formatted(round));

            List<Object> results = together(
                    () -> members.approveSignupRequest(admin(KIM), userId, List.of(scopeKey)),
                    () -> members.rejectSignupRequest(admin(LEE), userId));

            assertThat(errorsOf(results)).as("%d번째", round).containsExactly(ErrorCode.INVALID_SIGNUP_STATUS);
            boolean approved = count("member where signup_status = 'APPROVED' and member_id = " + userId) == 1;
            assertThat(count("space_member where member_id = " + userId)).isEqualTo(approved ? 1 : 0);
            assertThat(count("activity_log where action like 'SIGNUP_%'")).isEqualTo(round + 1);
        }
    }

    @Test
    @DisplayName("같은 이름의 공간을 동시에 만들면 하나만 생긴다")
    void sameNameSpaceIsCreatedOnce() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String name = "신제품 출시 " + round;

            List<Object> results = together(
                    () -> spaces.create(admin(KIM), name), () -> spaces.create(admin(LEE), name));

            assertThat(errorsOf(results)).containsExactly(ErrorCode.SPACE_NAME_DUPLICATED);
            assertThat(count("wiki_scope where name = '%s'".formatted(name))).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("공간을 지우는 동안 들어온 자료와 카테고리는 함께 지워지거나 거절되고, 주인 없는 자료로 남지 않는다")
    void newContentDuringSpaceDeletionLeavesNothingBehind() throws Exception {
        // 구성원이 올린다. 관리자가 올리면 AI 가 바로 읽기 시작해, 그 작업이 끝날 때까지 공간을 지울 수 없다.
        when(currentMember.currentMember()).thenReturn(new CurrentMember(PARK));
        for (int round = 0; round < ROUNDS; round++) {
            String scopeKey = space("공간 " + round);
            spaces.putMember(admin(KIM), scopeKey, PARK, SpaceRole.MEMBER);
            long categoryId = jdbc.queryForObject(
                    "select min(document_category_id) from document_category where scope_key = ?",
                    Long.class, scopeKey);

            List<Object> results = together(
                    () -> {
                        spaces.delete(admin(KIM), scopeKey);
                        return "지움";
                    },
                    () -> uploads.upload(DocumentUploadRequest.of(List.of(file()), categoryId, scopeKey)),
                    () -> categories.createCategory(
                            admin(KIM), new DocumentCategoryCreateRequest(scopeKey, "새 카테고리 1", null)),
                    () -> categories.createCategory(
                            admin(KIM), new DocumentCategoryCreateRequest(scopeKey, "새 카테고리 2", null)));

            assertThat(results).as("%d번째", round).contains("지움");
            assertThat(results).filteredOn(Throwable.class::isInstance).allSatisfy(error ->
                    assertThat(error).isInstanceOfAny(
                            BusinessException.class, DataIntegrityViolationException.class));
            assertThat(count("wiki_scope")).isZero();
            assertThat(count("document")).isZero();
            assertThat(count("document_category")).isZero();
        }
    }

    @Test
    @DisplayName("아직 저장이 끝나지 않은 카테고리가 있으면 삭제가 기다렸다가 함께 지운다")
    void deletionWaitsForUncommittedCategory() throws Exception {
        String scopeKey = space("공간");
        Future<Object> deletion = transactions.execute(status -> {
            categories.createCategory(admin(KIM), new DocumentCategoryCreateRequest(scopeKey, "새 카테고리", null));
            entityManager.flush();
            Future<Object> running = threads.submit(() -> {
                spaces.delete(admin(KIM), scopeKey);
                return "지움";
            });
            awaitBlockedQuery();
            return running;
        });

        assertThat(deletion.get(30, TimeUnit.SECONDS)).isEqualTo("지움");
        assertThat(count("wiki_scope")).isZero();
        assertThat(count("document_category")).isZero();
    }

    @Test
    @DisplayName("옛 공간에서 빼지 못한 자료를 다시 시도하는 사이 그 공간을 지워도 서로 기다리다 멈추지 않는다")
    void spaceDeletionWaitsForDocumentPendingRemovalThere() throws Exception {
        String oldSpace = space("옛 공간");
        String newSpace = space("새 공간");
        long categoryId = jdbc.queryForObject(
                "select min(document_category_id) from document_category where scope_key = ?", Long.class, newSpace);
        long id = Long.parseLong(uploads.upload(DocumentUploadRequest.of(List.of(file()), categoryId, newSpace))
                .documentIds().getFirst());
        jdbc.update("delete from ai_job");
        jdbc.update("update document set pending_removal_scope_key = ?, pending_removal_markdown = '# 본문' "
                + "where document_id = ?", oldSpace, id);

        Future<Object> deletion = transactions.execute(status -> {
            // 「다시 시도」는 자료를 잠그고 옛 공간에서 빼는 작업을 만든다.
            jdbc.queryForList("select document_id from document where document_id = ? for update", id);
            Future<Object> running = threads.submit(() -> {
                try {
                    spaces.delete(admin(KIM), oldSpace);
                    return "지움";
                } catch (BusinessException exception) {
                    return exception.errorCode();
                }
            });
            awaitBlockedQuery();
            jdbc.update("""
                    insert into ai_job (requester_id, scope_key, workspace_path, status, document_ids)
                    values (?, ?, ?, 'WAITING', ?::jsonb)
                    """, KIM, oldSpace, oldSpace + "/jobs/retry", "[" + id + "]");
            return running;
        });

        assertThat(deletion.get(30, TimeUnit.SECONDS)).as("다시 시도가 먼저 끝나 그 작업이 끝날 때까지 지우지 않는다")
                .isEqualTo(ErrorCode.WIKI_EDIT_IN_PROGRESS);
    }

    @Test
    @DisplayName("공간을 지우는 동안 그 공간의 관리자를 정하거나 빼도 서로 기다리다 멈추지 않는다")
    void spaceDeletionDoesNotDeadlockWithMemberChange() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String scopeKey = space("공간 " + round);
            spaces.putMember(admin(KIM), scopeKey, PARK, SpaceRole.MANAGER);

            List<Object> results = together(
                    () -> {
                        spaces.delete(admin(KIM), scopeKey);
                        return "지움";
                    },
                    () -> spaces.putMember(admin(LEE), scopeKey, PARK, SpaceRole.MEMBER),
                    () -> {
                        spaces.removeMember(admin(LEE), scopeKey, KIM);
                        return "뺌";
                    });

            assertThat(results).as("%d번째", round).contains("지움");
            assertThat(errorsOf(results)).isSubsetOf(ErrorCode.SPACE_NOT_FOUND, ErrorCode.SPACE_MEMBER_NOT_FOUND);
            assertThat(count("space_member")).isZero();
        }
    }

    @Test
    @DisplayName("승인을 기다리는 자료가 있는 공간에서 두 관리자가 동시에 나가도 한 명은 남는다")
    void twoManagersCannotLeaveTogether() throws Exception {
        String scopeKey = space("공간");
        spaces.putMember(admin(KIM), scopeKey, PARK, SpaceRole.MANAGER);
        long categoryId = Long.parseLong(categories.createCategory(
                admin(KIM), new DocumentCategoryCreateRequest(scopeKey, "규정", null)).categoryId());
        jdbc.update("""
                insert into document (uploader_id, document_category_id, scope_key, original_file_name, original_path,
                    mime_type, file_size, status, approval_status)
                values (?, ?, ?, '출장.md', 'wiki/출장.md', 'text/markdown', 1, 'UPLOADED', 'PENDING')
                """, PARK, categoryId, scopeKey);
        AuthenticatedMember park = new AuthenticatedMember(PARK, "park@example.test", Role.MEMBER);
        for (int round = 0; round < ROUNDS; round++) {
            List<Object> results = together(
                    () -> {
                        spaces.removeMember(admin(KIM), scopeKey, KIM);
                        return "김최고 나감";
                    },
                    () -> {
                        spaces.removeMember(park, scopeKey, PARK);
                        return "박사원 나감";
                    });

            assertThat(errorsOf(results)).as("%d번째", round).containsExactly(ErrorCode.SPACE_MANAGER_REQUIRED);
            assertThat(count("space_member where role = 'MANAGER'")).as("%d번째", round).isEqualTo(1);
            jdbc.update("""
                    insert into space_member (scope_key, member_id, role) values (?, ?, 'MANAGER'), (?, ?, 'MANAGER')
                    on conflict do nothing
                    """, scopeKey, KIM, scopeKey, PARK);
        }
    }

    @Test
    @DisplayName("문의를 맡기는 순간 공간 관리자에서 빠져도 답할 사람 없는 문의가 남지 않는다")
    void inquiryNeverLosesItsAssignee() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String scopeKey = space("공간 " + round);
            spaces.putMember(admin(KIM), scopeKey, PARK, SpaceRole.MANAGER);

            List<Object> results = together(
                    () -> inquiries.create(admin(KIM), InquiryCreateRequest.of(
                            PARK, "연차 문의", "기준이 궁금합니다.", "normal", List.of())),
                    () -> {
                        spaces.removeMember(admin(LEE), scopeKey, PARK);
                        return "뺌";
                    });

            assertThat(errorsOf(results)).as("%d번째", round).hasSize(1).isSubsetOf(
                    ErrorCode.INQUIRY_ASSIGNEE_NOT_ELIGIBLE, ErrorCode.INQUIRY_ASSIGNEE_HAS_PENDING);
            jdbc.update("delete from inquiry");
            jdbc.update("delete from space_member");
        }
    }

    @Test
    @DisplayName("문의를 맡기는 사이 담당자 계정을 비활성화하면, 맡기기가 끝나길 기다렸다가 남은 문의를 보고 거절한다")
    void deactivationWaitsForAssignmentInProgress() throws Exception {
        spaces.putMember(admin(KIM), space("공간"), PARK, SpaceRole.MANAGER);
        CountDownLatch assigned = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        Future<Object> assignment = threads.submit(() -> transactions.execute(status -> {
            Object created = inquiries.create(admin(KIM), InquiryCreateRequest.of(
                    PARK, "연차 문의", "기준이 궁금합니다.", "normal", List.of()));
            assigned.countDown();
            await(finish);
            return created;
        }));
        await(assigned);

        Future<Object> deactivation = threads.submit(() -> members.updateUser(admin(LEE), PARK, deactivate()));
        awaitBlockedOrDone(deactivation);
        finish.countDown();

        assertThat(assignment.get(30, TimeUnit.SECONDS)).isNotInstanceOf(Throwable.class);
        assertThat(resultOf(deactivation)).isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.errorCode()).isEqualTo(ErrorCode.INQUIRY_ASSIGNEE_HAS_PENDING));
        assertThat(count("member where member_id = 3 and account_status = 'ACTIVE'")).isEqualTo(1);
        assertThat(count(ORPHANED_INQUIRY)).isZero();
    }

    @Test
    @DisplayName("담당자 계정을 비활성화하는 사이 문의를 맡기면, 비활성화가 끝나길 기다렸다가 맡길 수 없다고 거절한다")
    void assignmentWaitsForDeactivationInProgress() throws Exception {
        spaces.putMember(admin(KIM), space("공간"), PARK, SpaceRole.MANAGER);
        CountDownLatch deactivated = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        Future<Object> deactivation = threads.submit(() -> transactions.execute(status -> {
            Object updated = members.updateUser(admin(LEE), PARK, deactivate());
            deactivated.countDown();
            await(finish);
            return updated;
        }));
        await(deactivated);

        Future<Object> assignment = threads.submit(() -> inquiries.create(admin(KIM), InquiryCreateRequest.of(
                PARK, "연차 문의", "기준이 궁금합니다.", "normal", List.of())));
        awaitBlockedOrDone(assignment);
        finish.countDown();

        assertThat(deactivation.get(30, TimeUnit.SECONDS)).isNotInstanceOf(Throwable.class);
        assertThat(resultOf(assignment)).isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.errorCode()).isEqualTo(ErrorCode.INQUIRY_ASSIGNEE_NOT_ELIGIBLE));
        assertThat(count("inquiry")).isZero();
        assertThat(count(ORPHANED_INQUIRY)).isZero();
    }

    @Test
    @DisplayName("문의를 넘기는 순간 넘겨받을 사람을 비활성화해도 답할 사람 없는 문의가 남지 않는다")
    void handOverNeverLeavesInquiryWithInactiveAssignee() throws Exception {
        spaces.putMember(admin(KIM), space("공간"), PARK, SpaceRole.MANAGER);
        for (int round = 0; round < ROUNDS; round++) {
            jdbc.update("update member set account_status = 'ACTIVE' where member_id = ?", PARK);
            long inquiryId = Long.parseLong(inquiries.create(admin(PARK), InquiryCreateRequest.of(
                    KIM, "연차 문의", "기준이 궁금합니다.", "normal", List.of())).inquiryId());

            List<Object> results = together(
                    () -> inquiries.changeAssignee(admin(KIM), inquiryId, PARK),
                    () -> members.updateUser(admin(LEE), PARK, deactivate()));

            assertThat(errorsOf(results)).as("%d번째", round).hasSize(1).isSubsetOf(
                    ErrorCode.INQUIRY_ASSIGNEE_NOT_ELIGIBLE, ErrorCode.INQUIRY_ASSIGNEE_HAS_PENDING);
            assertThat(count(ORPHANED_INQUIRY)).as("%d번째", round).isZero();
            jdbc.update("delete from inquiry");
        }
    }

    @Test
    @DisplayName("답변을 고치는 사이 문의를 넘겨도 넘긴 것이 되돌아가지 않는다")
    void editingAnswerDoesNotRevertHandOver() {
        spaces.putMember(admin(KIM), space("공간"), PARK, SpaceRole.MANAGER);
        long inquiryId = Long.parseLong(inquiries.create(admin(PARK), InquiryCreateRequest.of(
                KIM, "연차 문의", "기준이 궁금합니다.", "normal", List.of())).inquiryId());
        inquiries.upsertAnswer(admin(KIM), inquiryId, "첫 답변");

        transactions.executeWithoutResult(status -> {
            inquiries.upsertAnswer(admin(KIM), inquiryId, "고친 답변");
            try {
                threads.submit(() -> inquiries.changeAssignee(admin(KIM), inquiryId, PARK)).get(20, TimeUnit.SECONDS);
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        });

        assertThat(jdbc.queryForObject("select assignee_id from inquiry where inquiry_id = ?", Long.class, inquiryId))
                .isEqualTo(PARK);
    }

    private static UserUpdateRequest deactivate() {
        UserUpdateRequest request = new UserUpdateRequest();
        request.setAccountStatus("inactive");
        return request;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new AssertionError("상대 트랜잭션이 제때 이 지점에 오지 않았습니다.");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    /** 요청이 잠금을 기다리기 시작하거나, 기다리지 않고 끝날 때까지 기다립니다. */
    private void awaitBlockedOrDone(Future<Object> request) {
        for (int attempt = 0; attempt < 200; attempt++) {
            if (request.isDone() || count("pg_locks where not granted") > 0) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25));
        }
        throw new AssertionError("요청이 잠금을 기다리지도, 끝나지도 않았습니다.");
    }

    private static Object resultOf(Future<Object> request) throws Exception {
        try {
            return request.get(30, TimeUnit.SECONDS);
        } catch (ExecutionException exception) {
            return exception.getCause();
        }
    }

    /** 다른 트랜잭션이 잠금을 기다리기 시작할 때까지 기다립니다. */
    private void awaitBlockedQuery() {
        for (int attempt = 0; attempt < 200; attempt++) {
            if (count("pg_locks where not granted") > 0) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25));
        }
        throw new AssertionError("삭제가 잠금을 기다리지 않았습니다.");
    }

    private String space(String name) {
        return spaces.create(admin(KIM), name).scopeKey();
    }

    private static AuthenticatedMember admin(long memberId) {
        return new AuthenticatedMember(memberId, "admin@example.test", Role.SUPER_ADMIN);
    }

    private long count(String target) {
        return jdbc.queryForObject("select count(*) from " + target, Long.class);
    }

    private static MockMultipartFile file() {
        return new MockMultipartFile("file", "규정.md", "text/markdown", "본문".getBytes(StandardCharsets.UTF_8));
    }

    /** 업무 오류만 모읍니다. 그 밖의 예외는 화면에 서버 오류로 나가므로 여기서 실패로 본다. */
    private static List<ErrorCode> errorsOf(List<Object> results) {
        assertThat(results).filteredOn(Throwable.class::isInstance)
                .allSatisfy(error -> assertThat(error).isInstanceOf(BusinessException.class));
        return results.stream().filter(BusinessException.class::isInstance)
                .map(error -> ((BusinessException) error).errorCode()).toList();
    }

    /** 동시에 시작해서 각자의 결과나 예외를 모읍니다. */
    @SafeVarargs
    private List<Object> together(Callable<Object>... actions) throws Exception {
        CyclicBarrier start = new CyclicBarrier(actions.length);
        List<Future<Object>> running = new ArrayList<>();
        for (Callable<Object> action : actions) {
            running.add(threads.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return action.call();
            }));
        }
        List<Object> results = new ArrayList<>();
        for (Future<Object> future : running) {
            try {
                results.add(future.get(30, TimeUnit.SECONDS));
            } catch (ExecutionException exception) {
                results.add(exception.getCause());
            }
        }
        return results;
    }
}
