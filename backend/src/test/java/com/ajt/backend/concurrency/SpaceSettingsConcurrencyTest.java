package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.space.SpaceService;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.support.PostgresTestDatabase;
import java.util.Map;
import java.util.concurrent.Callable;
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
 * AI 가 위키를 반영하느라 공간 행을 붙잡은 사이 공간을 숨기거나 이름을 바꿔도, 반영이 올린 판 번호와 목차 위치가 그대로
 * 남는지 실제 PostgreSQL 로 확인합니다.
 *
 * <p>반영은 공간 행을 잠그고 판 번호와 목차 위치를 바꾼 뒤 끝난다. 그 사이 온 설정 변경이 예전 값을 읽어 두었다가 모든 칸을
 * 다시 쓰면 판 번호가 뒤로 가고 목차는 옛 파일을 가리킨다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Timeout(60)
@DisplayName("공간 설정 변경과 AI 반영")
class SpaceSettingsConcurrencyTest {

    private static final long KIM = 1L;

    @Autowired private SpaceService spaces;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;

    private final ExecutorService threads = Executors.newCachedThreadPool();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
    }

    @BeforeEach
    void seed() {
        jdbc.execute("""
                truncate table activity_log, space_join_request, space_member, document_category, wiki_scope,
                    member, department restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('본사')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'kim@example.test', '김최고', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE')
                """);
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("AI 반영이 공간을 붙잡은 사이 숨겨도 반영한 판 번호와 목차 위치가 남는다")
    void hidingWhilePublicationHoldsSpace() throws Exception {
        String scopeKey = spaces.create(admin(), "영업").scopeKey();

        Map<String, Object> after = raceWithPublication(scopeKey, () -> spaces.changeVisibility(admin(), scopeKey, true));

        assertThat(after).containsEntry("scope_version", 1L)
                .containsEntry("index_path", "wiki/" + scopeKey + "/index-v1.md")
                .containsEntry("hidden", true);
    }

    @Test
    @DisplayName("AI 반영이 공간을 붙잡은 사이 이름을 바꿔도 반영한 판 번호와 목차 위치가 남는다")
    void renamingWhilePublicationHoldsSpace() throws Exception {
        String scopeKey = spaces.create(admin(), "영업").scopeKey();

        Map<String, Object> after = raceWithPublication(scopeKey, () -> spaces.rename(admin(), scopeKey, "영업팀"));

        assertThat(after).containsEntry("scope_version", 1L)
                .containsEntry("index_path", "wiki/" + scopeKey + "/index-v1.md")
                .containsEntry("name", "영업팀");
    }

    /** 반영처럼 공간 행을 잠가 판 번호와 목차 위치를 바꾼 채 {@code change} 가 그 행을 기다리게 한 뒤 놓습니다. */
    private Map<String, Object> raceWithPublication(String scopeKey, Callable<Object> change) throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<Object> publication = threads.submit(() -> transactions.execute(status -> {
            jdbc.queryForList("select scope_key from wiki_scope where scope_key = ? for update", scopeKey);
            jdbc.update("update wiki_scope set scope_version = scope_version + 1, index_path = ? where scope_key = ?",
                    "wiki/" + scopeKey + "/index-v1.md", scopeKey);
            held.countDown();
            await(release);
            return "반영 끝";
        }));
        await(held);
        Future<Object> changing = threads.submit(change);
        awaitWaiting();
        release.countDown();

        assertThat(resultOf(publication)).isEqualTo("반영 끝");
        assertThat(resultOf(changing)).isNotInstanceOf(Throwable.class);
        return jdbc.queryForMap(
                "select name, hidden, scope_version, index_path from wiki_scope where scope_key = ?", scopeKey);
    }

    private void awaitWaiting() {
        for (int attempt = 0; attempt < 400; attempt++) {
            if (jdbc.queryForObject("select count(*) from pg_locks where not granted", Long.class) >= 1) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25));
        }
        throw new AssertionError("설정 변경이 공간 행을 기다리지 않았습니다.");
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

    private static Object resultOf(Future<Object> request) throws Exception {
        try {
            return request.get(30, TimeUnit.SECONDS);
        } catch (ExecutionException exception) {
            return exception.getCause();
        }
    }

    private static AuthenticatedMember admin() {
        return new AuthenticatedMember(KIM, "kim@example.test", Role.SUPER_ADMIN);
    }
}
