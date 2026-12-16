package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.service.AiJobCancelService;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.document.service.CurrentMemberRole;
import com.ajt.backend.domain.document.service.DocumentParseWorker;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.member.DepartmentScopePolicy;
import com.ajt.backend.domain.member.ScopeAccess;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.service.WikiChatMessageService;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
import com.ajt.backend.global.ai.client.WikiEditRequest;
import com.ajt.backend.global.ai.client.WikiEditResponse;
import com.ajt.backend.global.ai.client.WikiTransformationRequest;
import com.ajt.backend.global.ai.client.WikiTransformationResponse;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.Evidence;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.WikiChange;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.support.PostgresTestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 여러 요청이 같은 위키를 동시에 바꿀 때 지켜야 할 것을 실제 PostgreSQL 로 확인합니다.
 *
 * <p>AI 응답만 가짜다. 걸쇠(latch)로 순서를 고정해 우연에 기대지 않고 매번 같은 경합을 만든다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "ajt.local-data.enabled=false",
        "spring.datasource.hikari.maximum-pool-size=3",
        "spring.datasource.hikari.connection-timeout=2000"
})
@Timeout(60)
@DisplayName("위키 동시 수정")
class WikiPublicationConcurrencyTest {

    private static final String SCOPE = "ALL";
    private static final String WIKI_PATH = "wiki/ALL/pages/leave.md";

    @Autowired private WikiChatMessageService chat;
    @Autowired private DocumentParseWorker worker;
    @Autowired private AiJobCancelService cancelService;
    @Autowired private AiJobRepository jobs;
    @Autowired private DocumentRepository documents;
    @Autowired private DocumentCategoryRepository documentCategories;
    @Autowired private WikiScopeRepository scopes;
    @Autowired private WikiRepository wikis;
    @Autowired private WikiCategoryRepository wikiCategories;
    @Autowired private DocumentFileStorage sourceFiles;
    @Autowired private WikiFileStorage wikiFiles;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private DepartmentScopePolicy scopePolicy;
    @MockitoBean private AiClient aiClient;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private long adminId;
    private long categoryId;
    private Wiki wiki;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            String root = Files.createTempDirectory("ajt-concurrency-test").toString();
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
                values (1, 'admin@example.test', '관리자', 'x', 'ADMIN', 'APPROVED', 'ACTIVE')
                """);
        adminId = 1L;
        scopes.save(WikiScope.all());
        categoryId = documentCategories.save(DocumentCategory.create(SCOPE, "규정", null)).id();
        documentCategories.save(DocumentCategory.create(SCOPE, "관리자 지시", null));
        long wikiCategoryId = wikiCategories.save(WikiCategory.create(SCOPE, "인사 규정", null)).id();
        wiki = wikis.save(Wiki.create(SCOPE, wikiCategoryId, "연차 신청 안내"));
        wiki.assignStoragePath(WIKI_PATH);
        wiki.changeContentHash("0".repeat(64));
        wikiFiles.storeWikiMarkdown(WIKI_PATH, "# 연차 규정\n처음 내용");
        wiki = wikis.save(wiki);

        when(currentMember.currentMember()).thenReturn(new CurrentMember(adminId, CurrentMemberRole.ADMIN));
        when(scopePolicy.resolve(anyLong())).thenReturn(ScopeAccess.superAdmin());
        when(aiClient.parseSource(any())).thenAnswer(invocation -> new SourceParseResponse(
                "parse", SourceType.WIKI, "1", "# 원본\n문서에서 온 내용", List.of()));
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("문서를 반영하는 동안 채팅으로 고친 내용이 사라지지 않는다")
    void documentPublicationKeepsConcurrentChatEdit() throws Exception {
        CountDownLatch chatStarted = new CountDownLatch(1);
        CountDownLatch documentReadOldWiki = new CountDownLatch(1);
        CountDownLatch chatPublished = new CountDownLatch(1);
        when(aiClient.editWiki(any())).thenAnswer(invocation -> {
            WikiEditRequest request = invocation.getArgument(0);
            String current = wikiFiles.readWikiMarkdown(WIKI_PATH);
            chatStarted.countDown();
            await(documentReadOldWiki);
            return new WikiEditResponse("고쳤습니다", List.of(), List.of(update(
                    current + "\n채팅으로 고친 내용", request.adminInstructionDocumentId())), List.of(), List.of());
        });
        AtomicInteger transformations = new AtomicInteger();
        when(aiClient.transformWiki(any())).thenAnswer(invocation -> {
            WikiTransformationRequest request = invocation.getArgument(0);
            String current = wikiFiles.readWikiMarkdown(currentWikiPath());
            if (transformations.incrementAndGet() == 1) {
                documentReadOldWiki.countDown();
                await(chatPublished);
            }
            return new WikiTransformationResponse("반영했습니다", List.of(),
                    List.of(update(current + "\n문서에서 온 내용", request.documentId())), List.of(), List.of());
        });
        Document document = uploaded("휴가규정.md");

        Future<?> chatEdit = threads.submit(() -> {
            chat.sendChatMessage(wiki.id(), "채팅으로 고쳐 주세요");
            chatPublished.countDown();
        });
        await(chatStarted);
        AiJob job = started(document);
        Future<?> publication = threads.submit(() -> worker.parse(job));
        chatEdit.get(20, TimeUnit.SECONDS);
        publication.get(20, TimeUnit.SECONDS);

        assertThat(wikiFiles.readWikiMarkdown(currentWikiPath()))
                .contains("채팅으로 고친 내용")
                .contains("문서에서 온 내용");
        assertThat(documents.findById(document.id()).orElseThrow().status()).isEqualTo(DocumentStatus.COMPLETED);
    }

    @Test
    @DisplayName("취소가 성공했다고 답했으면 작업자가 그 상태를 되돌리지 않는다")
    void cancellationIsNotOverwrittenByWorker() throws Exception {
        List<String> overwritten = new ArrayList<>();
        int cancelledCount = 0;
        for (int round = 0; round < 60; round++) {
            AiJob job = started(uploaded("첫째" + round + ".md"), uploaded("둘째" + round + ".md"));
            CountDownLatch transformed = new CountDownLatch(1);
            when(aiClient.transformWiki(any())).thenAnswer(invocation -> {
                transformed.countDown();
                return new WikiTransformationResponse("반영했습니다", List.of(), List.of(), List.of(), List.of());
            });
            long delayMicros = round * 250L;
            Future<Boolean> cancellation = threads.submit(() -> {
                await(transformed);
                TimeUnit.MICROSECONDS.sleep(delayMicros);
                try {
                    cancelService.cancel(job.id());
                    return true;
                } catch (BusinessException alreadyFinished) {
                    return false;
                }
            });

            worker.parse(job);

            if (cancellation.get(10, TimeUnit.SECONDS)) {
                cancelledCount++;
                AiJobStatus status = jobs.findById(job.id()).orElseThrow().status();
                if (status != AiJobStatus.CANCELLED) {
                    overwritten.add(round + "번째: " + status);
                }
            }
        }
        assertThat(cancelledCount).as("취소가 실제로 처리와 겹쳤다").isPositive();
        assertThat(overwritten).as("취소 %d건 중 되돌려진 것", cancelledCount).isEmpty();
    }

    @Test
    @DisplayName("AI 답을 기다리는 채팅이 DB 연결 수만큼 있어도 다른 요청은 처리된다")
    void waitingForAiDoesNotHoldDatabaseConnections() throws Exception {
        int poolSize = 3;
        CountDownLatch waitingForAi = new CountDownLatch(poolSize);
        CountDownLatch release = new CountDownLatch(1);
        when(aiClient.editWiki(any())).thenAnswer(invocation -> {
            waitingForAi.countDown();
            await(release);
            return new WikiEditResponse("바꿀 것이 없습니다", List.of(), List.of(), List.of(), List.of());
        });

        List<Future<?>> edits = new ArrayList<>();
        for (int i = 0; i < poolSize; i++) {
            edits.add(threads.submit(() -> chat.sendChatMessage(wiki.id(), "확인해 주세요")));
        }
        try {
            assertThat(waitingForAi.await(10, TimeUnit.SECONDS)).as("채팅 3건이 모두 AI 호출까지 간다").isTrue();
            assertThatCode(() -> jdbc.queryForObject("select 1", Integer.class)).doesNotThrowAnyException();
        } finally {
            release.countDown();
        }
        for (Future<?> edit : edits) {
            edit.get(20, TimeUnit.SECONDS);
        }
    }

    private WikiChange update(String markdown, String evidenceDocumentId) {
        return new WikiChange("update", wiki.id().toString(), null, null, null, markdown,
                List.of(new Evidence(evidenceDocumentId, "1", "연차", "내용")));
    }

    private String currentWikiPath() {
        return wikis.findById(wiki.id()).orElseThrow().wikiPath();
    }

    private Document uploaded(String name) throws IOException {
        Document document = documents.save(
                Document.uploaded(adminId, categoryId, SCOPE, name, "pending", "text/markdown", 20));
        document.changeOriginalPath(sourceFiles.storeOriginal(SCOPE, document.id(), new MockMultipartFile(
                "file", name, "text/markdown", "문서에서 온 내용".getBytes(StandardCharsets.UTF_8))));
        return documents.save(document);
    }

    private AiJob started(Document... targets) {
        AiJob job = AiJob.waiting(adminId, SCOPE, SCOPE + "/jobs/test",
                java.util.Arrays.stream(targets).map(Document::id).toList());
        job.claim(Instant.now().plusSeconds(120));
        return jobs.save(job);
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        if (!latch.await(15, TimeUnit.SECONDS)) {
            throw new IllegalStateException("정해 둔 순서가 오지 않았습니다");
        }
    }
}
