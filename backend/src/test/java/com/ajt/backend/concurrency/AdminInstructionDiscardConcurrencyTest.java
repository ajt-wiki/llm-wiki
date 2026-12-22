package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.space.SpaceService;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.api.WikiChatReplyResponse;
import com.ajt.backend.domain.wiki.service.AdminInstructionDocumentService;
import com.ajt.backend.domain.wiki.service.WikiChatMessageService;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.WikiEditResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.support.PostgresTestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * AI 로 고치지 못한 지시 자료를 지우거나 근거에서 거두는 것과 공간 삭제가 겹쳐도 서로 기다리다 멈추지 않는지 실제
 * PostgreSQL 로 확인합니다.
 *
 * <p>공간 삭제는 문서 → 카테고리 → 공간 순으로 잠근다. 지시 자료를 지울 때 공간을 먼저 잠그면, 공간 삭제가 그 문서를
 * 잠근 채 공간을 기다리고 이쪽은 공간을 잠근 채 문서를 기다려 DB 가 한쪽을 멈춘다. 경합 순서를 매번 같게 만들려고
 * 위키 행을 잠깐 붙잡아 지시 자료 삭제를 공간 잠금 다음에서 세워 둔다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Timeout(120)
@DisplayName("관리자 지시 자료 삭제와 공간 삭제")
class AdminInstructionDiscardConcurrencyTest {

    private static final long KIM = 1L;

    @Autowired private SpaceService spaces;
    @Autowired private AdminInstructionDocumentService instructions;
    @Autowired private WikiChatMessageService chat;
    @Autowired private WikiRepository wikis;
    @Autowired private WikiCategoryRepository wikiCategories;
    @Autowired private WikiFileStorage wikiFiles;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private AiClient aiClient;

    private final ExecutorService threads = Executors.newCachedThreadPool();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            String root = Files.createTempDirectory("ajt-instruction-test").toString();
            registry.add("ajt.document.storage.root-path", () -> root);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @BeforeEach
    void seed() {
        jdbc.execute("""
                truncate table activity_log, wiki_chat_message, wiki_search_chunk, wiki, wiki_category, ai_job,
                    document_version, document, document_category, space_member, wiki_scope, member, department
                    restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('본사')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'kim@example.test', '김최고', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE')
                """);
        when(currentMember.currentMember()).thenReturn(new CurrentMember(KIM));
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("고치지 못한 지시 자료를 지우는 사이 공간을 지워도 둘 다 끝난다")
    void discardAndSpaceDeletionDoNotDeadlock() throws Exception {
        String scopeKey = spaces.create(admin(), "영업").scopeKey();
        long wikiId = wiki(scopeKey);
        long documentId = instructions.create(wikiId, scopeKey, KIM, "연차 일수를 15일로 고쳐 주세요.");

        CountDownLatch wikiHeld = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<Object> holder = threads.submit(() -> transactions.execute(status -> {
            jdbc.queryForList("select wiki_id from wiki where scope_key = ? for update", scopeKey);
            wikiHeld.countDown();
            await(release);
            return "놓음";
        }));
        await(wikiHeld);

        Future<Object> discard = threads.submit(() -> {
            instructions.discard(documentId);
            return "지시 자료 지움";
        });
        awaitWaiting(1);
        Future<Object> deletion = threads.submit(() -> {
            spaces.delete(admin(), scopeKey);
            return "공간 지움";
        });
        awaitWaiting(2);
        release.countDown();

        assertThat(resultOf(holder)).isEqualTo("놓음");
        assertThat(resultOf(discard)).isEqualTo("지시 자료 지움");
        assertThat(resultOf(deletion)).isEqualTo("공간 지움");
        assertThat(count("document")).isZero();
        assertThat(count("wiki_scope where scope_key = '" + scopeKey + "'")).isZero();
    }

    @Test
    @DisplayName("AI 가 아무것도 고치지 않아 지시 자료를 근거에서 거두는 사이 공간을 지워도 둘 다 끝난다")
    void unchangedEditAndSpaceDeletionDoNotDeadlock() throws Exception {
        String scopeKey = spaces.create(admin(), "영업").scopeKey();
        long wikiId = wiki(scopeKey);

        // 지시 자료가 만들어지고 AI 가 답하는 사이에 위키 행을 붙잡는다. 반영은 공간을 잠근 뒤 대화를 남기다 여기서 선다.
        CountDownLatch wikiHeld = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Future<Object>> holder = new AtomicReference<>();
        when(aiClient.editWiki(any())).thenAnswer(invocation -> {
            holder.set(threads.submit(() -> transactions.execute(status -> {
                jdbc.queryForList("select wiki_id from wiki where wiki_id = ? for update", wikiId);
                wikiHeld.countDown();
                await(release);
                return "놓음";
            })));
            await(wikiHeld);
            return new WikiEditResponse("바꿀 것이 없습니다", List.of(), List.of(), List.of(), List.of());
        });

        Future<Object> edit = threads.submit(() -> chat.sendChatMessage(wikiId, "연차 일수를 15일로 고쳐 주세요."));
        awaitWaiting(1);
        Future<Object> deletion = threads.submit(() -> {
            spaces.delete(admin(), scopeKey);
            return "공간 지움";
        });
        awaitWaiting(2);
        release.countDown();

        assertThat(resultOf(holder.get())).isEqualTo("놓음");
        assertThat(resultOf(edit)).isInstanceOf(WikiChatReplyResponse.class);
        assertThat(resultOf(deletion)).isEqualTo("공간 지움");
        assertThat(count("document")).isZero();
        assertThat(count("wiki_scope where scope_key = '" + scopeKey + "'")).isZero();
    }

    private long wiki(String scopeKey) throws IOException {
        long categoryId = wikiCategories.save(WikiCategory.create(scopeKey, "인사 규정", null)).id();
        Wiki wiki = wikis.save(Wiki.create(scopeKey, categoryId, "연차 신청 안내"));
        String path = "wiki/" + scopeKey + "/pages/leave.md";
        wiki.assignStoragePath(path);
        wiki.changeContentHash("0".repeat(64));
        wikiFiles.storeWikiMarkdown(path, "# 연차 규정\n처음 내용");
        return wikis.save(wiki).id();
    }

    private static AuthenticatedMember admin() {
        return new AuthenticatedMember(KIM, "kim@example.test", Role.SUPER_ADMIN);
    }

    /** 잠금을 기다리는 요청이 {@code waiting} 개가 될 때까지 기다립니다. */
    private void awaitWaiting(int waiting) {
        for (int attempt = 0; attempt < 400; attempt++) {
            if (count("pg_locks where not granted") >= waiting) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25));
        }
        throw new AssertionError("요청 %d개가 잠금을 기다리지 않았습니다.".formatted(waiting));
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

    private long count(String target) {
        return jdbc.queryForObject("select count(*) from " + target, Long.class);
    }
}
