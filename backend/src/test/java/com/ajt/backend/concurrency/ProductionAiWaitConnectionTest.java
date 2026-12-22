package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.WikiEditResponse;
import com.ajt.backend.global.auth.AccessTokenService;
import com.ajt.backend.global.auth.AuthCookieService;
import com.ajt.backend.global.auth.CsrfTokenService;
import com.ajt.backend.support.PostgresTestDatabase;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 운영 프로필(prod) 설정 그대로, 실제 HTTP 요청 경로로 AI 를 기다리는 동안 DB 연결을 쥐지 않는지 확인합니다.
 *
 * <p>{@link WikiPublicationConcurrencyTest} 는 서비스를 바로 불러 HTTP 단계(요청마다 여는 영속성 컨텍스트)를 거치지 않고,
 * 로컬 프로필의 설정으로 돈다. 운영에서만 다른 설정이 이 약속을 깨지 않는지는 이 시험이 본다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "ajt.local-data.enabled=false",
        // 운영은 이 두 키가 없으면 뜨지 않는다. AI 는 가짜라 내부 키의 값은 쓰이지 않는다.
        "ajt.ai.internal-api-key=test-internal-key",
        "ajt.auth.access-token-secret=test-access-token-secret",
        "spring.datasource.hikari.maximum-pool-size=3",
        "spring.datasource.hikari.connection-timeout=2000"
})
@ActiveProfiles("prod")
@AutoConfigureMockMvc
@Timeout(60)
@DisplayName("운영 설정에서 AI 대기와 DB 연결")
class ProductionAiWaitConnectionTest {

    private static final String SCOPE = "ALL";
    private static final String WIKI_PATH = "wiki/ALL/pages/leave.md";
    private static final String CSRF_TOKEN = "csrf-token";

    @Autowired private MockMvc mockMvc;
    @Autowired private AccessTokenService accessTokens;
    @Autowired private MemberRepository members;
    @Autowired private DocumentCategoryRepository documentCategories;
    @Autowired private WikiScopeRepository scopes;
    @Autowired private WikiRepository wikis;
    @Autowired private WikiCategoryRepository wikiCategories;
    @Autowired private WikiFileStorage wikiFiles;
    @Autowired private DataSource dataSource;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private AiClient aiClient;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private Member admin;
    private long wikiId;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            String root = Files.createTempDirectory("ajt-prod-connection-test").toString();
            registry.add("ajt.document.storage.root-path", () -> root);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @BeforeEach
    void seed() throws IOException {
        jdbc.execute("""
                truncate table wiki_chat_message, wiki_search_chunk, wiki, wiki_category, ai_job, document,
                    document_category, wiki_scope, member, department restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('인사부')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'admin@example.test', '관리자', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE')
                """);
        admin = members.findById(1L).orElseThrow();
        scopes.save(WikiScope.all());
        documentCategories.save(DocumentCategory.create(SCOPE, "규정", null));
        documentCategories.save(DocumentCategory.create(SCOPE, "관리자 지시", null));
        long wikiCategoryId = wikiCategories.save(WikiCategory.create(SCOPE, "인사 규정", null)).id();
        Wiki wiki = wikis.save(Wiki.create(SCOPE, wikiCategoryId, "연차 신청 안내"));
        wiki.assignStoragePath(WIKI_PATH);
        wiki.changeContentHash("0".repeat(64));
        wikiFiles.storeWikiMarkdown(WIKI_PATH, "# 연차 규정\n처음 내용");
        wikiId = wikis.save(wiki).id();
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("AI 답을 기다리는 채팅 요청이 DB 연결을 하나도 쥐고 있지 않다")
    void chatRequestsWaitingForAiHoldNoConnection() throws Exception {
        int poolSize = 3;
        CountDownLatch waitingForAi = new CountDownLatch(poolSize);
        CountDownLatch release = new CountDownLatch(1);
        when(aiClient.editWiki(any())).thenAnswer(invocation -> {
            waitingForAi.countDown();
            await(release);
            return new WikiEditResponse("바꿀 것이 없습니다", List.of(), List.of(), List.of(), List.of());
        });

        List<Future<Integer>> requests = new ArrayList<>();
        for (int i = 0; i < poolSize; i++) {
            requests.add(threads.submit(() -> mockMvc.perform(post("/api/v1/wikis/{wikiId}/chat-messages", wikiId)
                            .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME,
                                    accessTokens.createAccessToken(admin)))
                            .cookie(new Cookie(CsrfTokenService.CSRF_COOKIE_NAME, CSRF_TOKEN))
                            .header(CsrfTokenService.CSRF_HEADER_NAME, CSRF_TOKEN)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"content\":\"확인해 주세요\"}"))
                    .andReturn().getResponse().getStatus()));
        }
        try {
            assertThat(waitingForAi.await(10, TimeUnit.SECONDS)).as("채팅 3건이 모두 AI 호출까지 간다").isTrue();
            int borrowed = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections();
            assertThat(borrowed).as("AI 를 기다리는 동안 빌려 간 DB 연결 수").isZero();
        } finally {
            release.countDown();
        }
        for (Future<Integer> request : requests) {
            assertThat(request.get(20, TimeUnit.SECONDS)).isEqualTo(200);
        }
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        if (!latch.await(15, TimeUnit.SECONDS)) {
            throw new IllegalStateException("정해 둔 순서가 오지 않았습니다");
        }
    }
}
