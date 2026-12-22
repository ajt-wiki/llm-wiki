package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.schedule.api.ScheduleDetailResponse;
import com.ajt.backend.domain.schedule.api.ScheduleUpdateRequest;
import com.ajt.backend.domain.schedule.service.ScheduleService;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.support.PostgresTestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 일정 수정끼리 겹치거나, AI 가 찾은 일정을 승인·거부하는 일이 다른 관리자의 수정·거부와 겹쳐도 내용과 원본 파일이 어긋나지
 * 않는지 실제 PostgreSQL 로 확인합니다.
 *
 * <p>순서를 매번 같게 만들려고 앞선 요청을 커밋 직전에 세워 두고, 뒤 요청이 그 행을 기다리기 시작한 다음 놓아 준다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Timeout(120)
@DisplayName("일정 수정·승인·거부와 동시 요청")
class ScheduleReviewConcurrencyTest {

    private static final AuthenticatedMember ADMIN =
            new AuthenticatedMember(1L, "admin@example.test", Role.SUPER_ADMIN);
    private static final String GROUP = "schedule-source-20261222-abcd1234";

    private static Path root;

    @Autowired private ScheduleService schedules;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private Path sourceFile;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            root = Files.createTempDirectory("ajt-schedule-review-test");
            registry.add("ajt.document.storage.root-path", () -> root.toString());
            registry.add("ajt.schedule.source-storage.root-path", () -> root.toString());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @BeforeEach
    void seed() throws IOException {
        jdbc.execute("""
                truncate table activity_log, schedule_space, schedule, space_member, wiki_scope, member, department
                    restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('본사')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'admin@example.test', '최고관리자', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE')
                """);
        sourceFile = root.resolve("schedule-sources/" + GROUP + "/original/source.md");
        Files.createDirectories(sourceFile.getParent());
        Files.writeString(sourceFile, "원본");
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("같은 화면을 보고 두 사람이 동시에 고치면 먼저 저장한 수정이 남고, 늦은 쪽은 409 를 받은 뒤 다시 읽어 고칠 수 있다")
    void secondConcurrentEditIsRejected() throws Exception {
        long id = draft("워크숍");
        Instant seenByBoth = schedules.getDetail(ADMIN, id).updatedAt();
        CountDownLatch release = new CountDownLatch(1);

        Future<Object> first = holdBeforeCommit(
                () -> schedules.update(ADMIN, id, seenAt(seenByBoth, title("워크숍 (시간 변경)"))), release);
        Future<Object> second = threads.submit(
                () -> schedules.update(ADMIN, id, seenAt(seenByBoth, location("3층 회의실"))));
        awaitWaiting(second);
        assertThat(second.isDone()).as("늦은 수정이 앞선 수정의 커밋을 기다린다").isFalse();
        release.countDown();

        assertThat(resultOf(first)).isEqualTo("커밋");
        assertThat(resultOf(second)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.SCHEDULE_VERSION_CONFLICT));
        ScheduleDetailResponse current = schedules.getDetail(ADMIN, id);
        assertThat(current.title()).isEqualTo("워크숍 (시간 변경)");
        assertThat(current.location()).isNull();

        schedules.update(ADMIN, id, seenAt(current.updatedAt(), location("3층 회의실")));

        assertThat(schedules.getDetail(ADMIN, id)).satisfies(saved -> {
            assertThat(saved.title()).isEqualTo("워크숍 (시간 변경)");
            assertThat(saved.location()).isEqualTo("3층 회의실");
        });
    }

    @Test
    @DisplayName("다른 관리자가 고치는 사이 승인해도 고친 내용이 사라지지 않는다")
    void approvalKeepsConcurrentEdit() throws Exception {
        long id = draft("워크숍");
        CountDownLatch release = new CountDownLatch(1);

        Future<Object> editing = holdBeforeCommit(() -> schedules.update(ADMIN, id, title("워크숍 (장소 변경)")), release);
        Future<Object> approving = threads.submit(() -> schedules.approve(ADMIN, id, null));
        awaitWaiting(approving);
        release.countDown();

        assertThat(resultOf(editing)).isEqualTo("커밋");
        assertThat(resultOf(approving)).isNotInstanceOf(Throwable.class);
        assertThat(jdbc.queryForObject("select title from schedule where schedule_id = ?", String.class, id))
                .isEqualTo("워크숍 (장소 변경)");
        assertThat(statusOf(id)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("승인하는 사람이 본 뒤에 바뀐 일정은 승인하지 않고 409 로 알린다")
    void approvalOfUnseenContentIsRejected() throws Exception {
        long id = draft("워크숍");
        Instant seen = schedules.getDetail(ADMIN, id).updatedAt();
        CountDownLatch release = new CountDownLatch(1);

        Future<Object> editing = holdBeforeCommit(() -> schedules.update(ADMIN, id, title("워크숍 (장소 변경)")), release);
        Future<Object> approving = threads.submit(() -> schedules.approve(ADMIN, id, seen));
        awaitWaiting(approving);
        release.countDown();

        assertThat(resultOf(editing)).isEqualTo("커밋");
        assertThat(resultOf(approving)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.SCHEDULE_VERSION_CONFLICT));
        assertThat(statusOf(id)).isEqualTo("DRAFT");
    }

    @Test
    @DisplayName("승인 응답의 갱신 시각으로 바로 이어서 고칠 수 있다")
    void approvalReturnsCurrentVersion() {
        long id = draft("워크숍");

        Instant approvedAt = schedules.approve(ADMIN, id, schedules.getDetail(ADMIN, id).updatedAt()).updatedAt();

        assertThat(approvedAt).isEqualTo(schedules.getDetail(ADMIN, id).updatedAt());
    }

    @Test
    @DisplayName("같은 일정을 두 사람이 동시에 거부하면 늦은 쪽은 이미 없다고 듣는다")
    void secondRejectionFindsNothing() throws Exception {
        long id = draft("워크숍");
        CountDownLatch release = new CountDownLatch(1);

        Future<Object> first = holdBeforeCommit(() -> schedules.delete(ADMIN, id), release);
        Future<Object> second = threads.submit(() -> {
            schedules.delete(ADMIN, id);
            return "지움";
        });
        awaitWaiting(second);
        release.countDown();

        assertThat(resultOf(first)).isEqualTo("커밋");
        assertThat(resultOf(second)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.SCHEDULE_NOT_FOUND));
    }

    @Test
    @DisplayName("한 파일에서 찾은 마지막 두 일정을 동시에 거부해도 원본 파일이 남지 않는다")
    void lastTwoRejectionsRemoveSourceFile() throws Exception {
        long one = draft("워크숍");
        long other = draft("회식");
        CountDownLatch release = new CountDownLatch(1);

        Future<Object> first = holdBeforeCommit(() -> schedules.delete(ADMIN, one), release);
        schedules.delete(ADMIN, other);
        assertThat(sourceFile).as("앞선 거부가 아직 끝나지 않았다").exists();
        release.countDown();

        assertThat(resultOf(first)).isEqualTo("커밋");
        assertThat(jdbc.queryForObject("select count(*) from schedule", Long.class)).isZero();
        assertThat(sourceFile).doesNotExist();
    }

    @Test
    @DisplayName("거부가 취소되면 일정과 함께 원본 파일도 남는다")
    void rolledBackRejectionKeepsSourceFile() {
        long id = draft("워크숍");

        transactions.executeWithoutResult(status -> {
            schedules.delete(ADMIN, id);
            status.setRollbackOnly();
        });

        assertThat(statusOf(id)).isEqualTo("DRAFT");
        assertThat(sourceFile).exists();
    }

    private long draft(String title) {
        return jdbc.queryForObject("""
                insert into schedule (author_id, source_group_key, source_original_path, source_original_file_name,
                    title, visibility_type, start_at, end_at, status, created_at, updated_at)
                values (1, ?, ?, '공지.md', ?, 'ALL', '2026-12-28 01:00:00', '2026-12-28 03:00:00', 'DRAFT',
                    '2026-12-22 00:00:00', '2026-12-22 00:00:00')
                returning schedule_id
                """, Long.class, GROUP, "schedule-sources/" + GROUP + "/original/source.md", title);
    }

    private String statusOf(long id) {
        return jdbc.queryForObject("select status from schedule where schedule_id = ?", String.class, id);
    }

    private static ScheduleUpdateRequest title(String title) {
        ScheduleUpdateRequest request = new ScheduleUpdateRequest();
        request.setTitle(title);
        return request;
    }

    private static ScheduleUpdateRequest location(String location) {
        ScheduleUpdateRequest request = new ScheduleUpdateRequest();
        request.setLocation(location);
        return request;
    }

    /** 화면이 마지막으로 본 갱신 시각을 함께 보냅니다. */
    private static ScheduleUpdateRequest seenAt(Instant updatedAt, ScheduleUpdateRequest request) {
        request.setExpectedUpdatedAt(updatedAt);
        return request;
    }

    /** 요청을 끝까지 처리하고 커밋만 {@code release} 뒤로 미룹니다. */
    private Future<Object> holdBeforeCommit(Runnable request, CountDownLatch release) throws InterruptedException {
        CountDownLatch done = new CountDownLatch(1);
        Future<Object> holder = threads.submit(() -> {
            transactions.executeWithoutResult(status -> {
                request.run();
                done.countDown();
                await(release);
            });
            return "커밋";
        });
        await(done);
        return holder;
    }

    /** 요청이 앞 요청의 잠금을 기다리기 시작하거나 끝날 때까지 기다립니다. */
    private void awaitWaiting(Future<?> request) {
        for (int attempt = 0; attempt < 400; attempt++) {
            if (request.isDone()
                    || jdbc.queryForObject("select count(*) from pg_locks where not granted", Long.class) > 0) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25));
        }
        throw new AssertionError("요청이 잠금을 기다리지도 끝나지도 않았습니다.");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new AssertionError("상대 요청이 제때 이 지점에 오지 않았습니다.");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private static Object resultOf(Future<Object> request) throws Exception {
        try {
            return request.get(30, TimeUnit.SECONDS);
        } catch (ExecutionException exception) {
            return exception.getCause();
        }
    }
}
