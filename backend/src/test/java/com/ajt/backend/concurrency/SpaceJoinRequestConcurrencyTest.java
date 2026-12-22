package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.space.SpaceJoinRequestService;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.domain.space.SpaceService;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.support.PostgresTestDatabase;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 들어가기 요청을 승인하는 일이 다른 일과 겹쳐도 지킬 것을 실제 PostgreSQL 로 확인합니다.
 *
 * <p>잠금 순서는 사람 → 요청 → 공간이다. 공간 삭제도 요청을 공간보다 먼저 잠근다.
 *
 * <p>시험용 PostgreSQL 은 모든 시험이 함께 쓰고 받을 수 있는 연결 수가 정해져 있다. 한 번에 세 연결까지만 쓰므로
 * 연결을 넷으로 줄이고, 끝나면 이 시험의 스프링 컨텍스트를 닫아 연결을 돌려준다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {"ajt.local-data.enabled=false", "spring.datasource.hikari.maximum-pool-size=4"})
@DirtiesContext
@Timeout(120)
@DisplayName("들어가기 요청 동시 처리")
class SpaceJoinRequestConcurrencyTest {

    private static final int ROUNDS = 20;
    private static final long KIM = 1L;
    private static final long LEE = 2L;
    private static final long PARK = 3L;

    @Autowired private SpaceService spaces;
    @Autowired private SpaceJoinRequestService joinRequests;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;
    @Autowired private EntityManager entityManager;

    @MockitoBean private AiClient aiClient;

    private final ExecutorService threads = Executors.newCachedThreadPool();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            String root = Files.createTempDirectory("ajt-join-test").toString();
            registry.add("ajt.document.storage.root-path", () -> root);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @BeforeEach
    void seed() {
        jdbc.execute("""
                truncate table activity_log, inquiry_reply, inquiry, document_version, document, document_category, ai_job,
                    space_join_request, space_member, wiki_scope, member, department restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('본사')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'kim@example.test', '김최고', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE'),
                       (1, 'lee@example.test', '이최고', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE'),
                       (1, 'park@example.test', '박사원', 'x', 'MEMBER', 'APPROVED', 'ACTIVE')
                """);
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("두 관리자가 같은 요청을 동시에 승인해도 한 번만 들어가고 기록도 하나이며 오류가 나지 않는다")
    void doubleApprovalJoinsOnce() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String scopeKey = space("공간 " + round);
            long requestId = request(scopeKey);

            List<Object> results = together(
                    () -> joinRequests.approve(admin(KIM), requestId),
                    () -> joinRequests.approve(admin(LEE), requestId));

            assertThat(errorsOf(results)).as("%d번째", round).isEmpty();
            assertThat(count("space_member where scope_key = '%s' and member_id = 3".formatted(scopeKey))).isEqualTo(1);
            assertThat(count("activity_log where scope_key = '%s' and action = 'SPACE_JOIN_APPROVED'".formatted(scopeKey)))
                    .isEqualTo(1);
            // 요청을 승인한 것은 관리자가 바로 넣은 것으로 또 남지 않는다.
            assertThat(count("activity_log where scope_key = '%s' and action = 'SPACE_MEMBER_ADDED'".formatted(scopeKey)))
                    .isZero();
            assertThat(count("space_join_request where status = 'APPROVED' and space_join_request_id = " + requestId))
                    .isEqualTo(1);
        }
    }

    @Test
    @DisplayName("승인과 공간 삭제가 겹쳐도 서로 기다리다 멈추지 않고, 지운 뒤에 요청이나 구성원이 남지 않는다")
    void approvalAndSpaceDeletionLeaveNothingBehind() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String scopeKey = space("공간 " + round);
            long requestId = request(scopeKey);

            List<Object> results = together(
                    () -> {
                        spaces.delete(admin(KIM), scopeKey);
                        return "지움";
                    },
                    () -> joinRequests.approve(admin(LEE), requestId));

            assertThat(results).as("%d번째", round).contains("지움");
            assertThat(errorsOf(results))
                    .isSubsetOf(ErrorCode.SPACE_JOIN_REQUEST_NOT_FOUND, ErrorCode.SPACE_NOT_FOUND);
            assertThat(count("wiki_scope")).isZero();
            assertThat(count("space_member")).isZero();
            assertThat(count("space_join_request")).isZero();
        }
    }

    @Test
    @DisplayName("요청한 사람을 바로 넣는 일과 공간 삭제가 겹쳐도 서로 기다리다 멈추지 않는다")
    void directAddOfRequesterAndSpaceDeletionDoNotDeadlock() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String scopeKey = space("공간 " + round);
            request(scopeKey);

            List<Object> results = together(
                    () -> {
                        spaces.delete(admin(KIM), scopeKey);
                        return "지움";
                    },
                    () -> spaces.putMember(admin(LEE), scopeKey, PARK, SpaceRole.MEMBER));

            assertThat(results).as("%d번째", round).contains("지움");
            assertThat(errorsOf(results)).isSubsetOf(ErrorCode.SPACE_NOT_FOUND);
            assertThat(count("space_member")).isZero();
            assertThat(count("space_join_request")).isZero();
        }
    }

    @Test
    @DisplayName("승인이 아직 끝나지 않았으면 공간 삭제가 기다렸다가 들어온 사람까지 함께 지운다")
    void deletionWaitsForApprovalInProgress() throws Exception {
        String scopeKey = space("공간");
        long requestId = request(scopeKey);

        Future<Object> deletion = transactions.execute(status -> {
            joinRequests.approve(admin(LEE), requestId);
            entityManager.flush();
            Future<Object> running = threads.submit(() -> {
                spaces.delete(admin(KIM), scopeKey);
                return "지움";
            });
            awaitBlockedQuery();
            return running;
        });

        assertThat(deletion.get(30, TimeUnit.SECONDS)).isEqualTo("지움");
        assertThat(count("space_member")).isZero();
        assertThat(count("space_join_request")).isZero();
    }

    @Test
    @DisplayName("승인과 요청 취소가 겹치면 먼저 한 쪽만 되고, 결과가 서로 어긋나지 않는다")
    void approvalAndCancellationDecideOnce() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String scopeKey = space("공간 " + round);
            long requestId = request(scopeKey);

            List<Object> results = together(
                    () -> joinRequests.approve(admin(KIM), requestId),
                    () -> {
                        joinRequests.cancel(member(PARK), requestId);
                        return "취소";
                    });

            List<ErrorCode> errors = errorsOf(results);
            assertThat(errors).as("%d번째", round).hasSize(1)
                    .isSubsetOf(ErrorCode.SPACE_JOIN_REQUEST_NOT_FOUND, ErrorCode.SPACE_JOIN_REQUEST_DECIDED);
            boolean cancelled = results.contains("취소");
            long joined = count("space_member where scope_key = '%s' and member_id = 3".formatted(scopeKey));
            assertThat(joined).isEqualTo(cancelled ? 0 : 1);
            assertThat(count("space_join_request where space_join_request_id = " + requestId))
                    .isEqualTo(cancelled ? 0 : 1);
        }
    }

    private long request(String scopeKey) {
        return Long.parseLong(joinRequests.request(member(PARK), scopeKey, "보고 싶습니다.").requestId());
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

    private static AuthenticatedMember member(long memberId) {
        return new AuthenticatedMember(memberId, "park@example.test", Role.MEMBER);
    }

    private long count(String target) {
        return jdbc.queryForObject("select count(*) from " + target, Long.class);
    }

    /** 업무 오류만 모읍니다. 그 밖의 예외(교착, 외래 키 오류)는 화면에 서버 오류로 나가므로 실패로 본다. */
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
