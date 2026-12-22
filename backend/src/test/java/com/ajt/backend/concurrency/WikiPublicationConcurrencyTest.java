package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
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
import com.ajt.backend.domain.document.service.DocumentParseWorker;
import com.ajt.backend.domain.document.service.DocumentWikiTransformationTransactionService;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.domain.wiki.api.WikiChatMessageResponse;
import com.ajt.backend.domain.wiki.api.WikiChatReplyResponse;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.service.WikiChatMessageService;
import com.ajt.backend.domain.wiki.service.WikiQueryService;
import com.ajt.backend.domain.wiki.service.WikiSearchIndexer;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
import com.ajt.backend.global.ai.client.WikiEditRequest;
import com.ajt.backend.global.ai.client.WikiEditResponse;
import com.ajt.backend.global.ai.client.WikiTransformationRequest;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.Evidence;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.WikiChange;
import com.ajt.backend.global.ai.client.WikiTransformationResponse;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.support.PostgresTestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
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
    private static final String ORIGINAL = "# 연차 규정\n처음 내용";

    @Autowired private WikiChatMessageService chat;
    @Autowired private DocumentParseWorker worker;
    @Autowired private DocumentWikiTransformationTransactionService publication;
    @Autowired private WikiQueryService wikiQueries;
    @Autowired private AiJobCancelService cancelService;
    @Autowired private AiJobRepository jobs;
    @Autowired private DocumentRepository documents;
    @MockitoSpyBean private DocumentCategoryRepository documentCategories;
    @Autowired private WikiScopeRepository scopes;
    @Autowired private WikiRepository wikis;
    @Autowired private WikiCategoryRepository wikiCategories;
    @Autowired private DocumentFileStorage sourceFiles;
    @Autowired private WikiFileStorage wikiFiles;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private SpaceAccessPolicy scopePolicy;
    @MockitoBean private AiClient aiClient;
    @MockitoSpyBean private WikiSearchIndexer searchIndexer;

    private static Path storageRoot;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private long adminId;
    private long categoryId;
    private Wiki wiki;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            storageRoot = Files.createTempDirectory("ajt-concurrency-test");
            String root = storageRoot.toString();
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
        adminId = 1L;
        scopes.save(WikiScope.all());
        categoryId = documentCategories.save(DocumentCategory.create(SCOPE, "규정", null)).id();
        documentCategories.save(DocumentCategory.create(SCOPE, "관리자 지시", null));
        long wikiCategoryId = wikiCategories.save(WikiCategory.create(SCOPE, "인사 규정", null)).id();
        wiki = wikis.save(Wiki.create(SCOPE, wikiCategoryId, "연차 신청 안내"));
        wiki.assignStoragePath(WIKI_PATH);
        wiki.changeContentHash("0".repeat(64));
        wikiFiles.storeWikiMarkdown(WIKI_PATH, ORIGINAL);
        wiki = wikis.save(wiki);

        when(currentMember.currentMember()).thenReturn(new CurrentMember(adminId));
        when(scopePolicy.resolve(anyLong())).thenReturn(TestSpaces.superAdmin());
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

    @Test
    @DisplayName("문서 반영이 커밋되기 전에는 위키를 연 사람이 옛 본문을 보고, 반영이 실패하면 옛 본문이 남는다")
    void documentPublicationLeavesLivePageUntilCommit() throws Exception {
        when(aiClient.transformWiki(any())).thenAnswer(invocation -> {
            WikiTransformationRequest request = invocation.getArgument(0);
            return new WikiTransformationResponse("반영했습니다", List.of(),
                    List.of(update("# 연차 규정\n확정되지 않은 내용", request.documentId())), List.of(), List.of());
        });
        Document document = uploaded("휴가규정.md");
        AiJob job = started(document);

        PausedPublication paused = pauseAfterWrite();
        Future<?> running = threads.submit(() -> worker.parse(job));
        String duringPublication = paused.openWikiThenFail();
        running.get(20, TimeUnit.SECONDS);

        // 멈춘 그 순간에 서버가 꺼졌다면 디스크에 남는 것도 이 본문이다.
        assertThat(duringPublication).as("반영 트랜잭션이 끝나기 전에 연 위키").isEqualTo(ORIGINAL);
        assertThat(currentWikiPath()).isEqualTo(WIKI_PATH);
        assertThat(wikiQueries.getWiki(wiki.id()).contentMarkdown()).isEqualTo(ORIGINAL);
        assertThat(documents.findById(document.id()).orElseThrow().status()).isEqualTo(DocumentStatus.FAILED);
    }

    @Test
    @DisplayName("채팅 수정이 커밋되기 전에는 위키를 연 사람이 옛 본문을 보고, 반영이 실패하면 옛 본문이 남는다")
    void chatEditLeavesLivePageUntilCommit() throws Exception {
        when(aiClient.editWiki(any())).thenAnswer(invocation -> {
            WikiEditRequest request = invocation.getArgument(0);
            return new WikiEditResponse("고쳤습니다", List.of(), List.of(update(
                    "# 연차 규정\n확정되지 않은 내용", request.adminInstructionDocumentId())), List.of(), List.of());
        });

        PausedPublication paused = pauseAfterWrite();
        Future<?> running = threads.submit(() -> chat.sendChatMessage(wiki.id(), "고쳐 주세요"));
        String duringEdit = paused.openWikiThenFail();

        assertThatThrownBy(() -> running.get(20, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
        assertThat(duringEdit).as("반영 트랜잭션이 끝나기 전에 연 위키").isEqualTo(ORIGINAL);
        assertThat(currentWikiPath()).isEqualTo(WIKI_PATH);
        assertThat(wikiQueries.getWiki(wiki.id()).contentMarkdown()).isEqualTo(ORIGINAL);
    }

    @Test
    @DisplayName("근거 문서와 함께 지우는 위키도 삭제가 커밋되기 전에는 본문이 그대로 읽힌다")
    void prunedPageStaysReadableUntilCommit() throws Exception {
        Document document = uploaded("휴가규정.md");
        wiki.addDocumentRefs(List.of(document.id()));
        wiki = wikis.save(wiki);
        AiJob job = started(document);

        PausedPublication paused = new PausedPublication();
        doAnswer(paused::pauseThenFail).when(searchIndexer).deleteByWikiId(anyLong());
        Future<?> running = threads.submit(() ->
                publication.pruneFullyDependentWikis(job, document.id(), document.originalFileName()));
        String duringPrune = paused.openWikiThenFail();

        assertThatThrownBy(() -> running.get(20, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
        assertThat(duringPrune).as("삭제 트랜잭션이 끝나기 전에 연 위키").isEqualTo(ORIGINAL);
        assertThat(wikiQueries.getWiki(wiki.id()).contentMarkdown()).isEqualTo(ORIGINAL);
    }

    @Test
    @DisplayName("반영이 커밋되면 새 파일을 가리키고, 옛 파일은 바로 지우지 않고 정리 대기열에 적어 둔다")
    void committedPublicationLeavesOldFileToCleanupQueue() throws Exception {
        when(aiClient.transformWiki(any())).thenAnswer(invocation -> {
            WikiTransformationRequest request = invocation.getArgument(0);
            return new WikiTransformationResponse("반영했습니다", List.of(),
                    List.of(update("# 연차 규정\n새 내용", request.documentId())), List.of(), List.of());
        });
        Document document = uploaded("휴가규정.md");

        worker.parse(started(document));

        assertThat(currentWikiPath()).isNotEqualTo(WIKI_PATH);
        assertThat(wikiQueries.getWiki(wiki.id()).contentMarkdown()).isEqualTo("# 연차 규정\n새 내용");
        // 커밋 직전에 옛 경로를 읽은 요청이 아직 읽고 있을 수 있다. 지우는 것은 대기열이 DB 를 다시 본 뒤다.
        assertThat(wikiFiles.readWikiMarkdown(WIKI_PATH)).isEqualTo(ORIGINAL);
        assertThat(queuedForCleanup()).contains(WIKI_PATH, currentWikiPath());
    }

    @Test
    @DisplayName("보던 위키를 다른 위키에 합쳐 달라고 하면 합쳐지고, 대화는 합쳐진 위키에서 이어진다")
    void mergesViewedWikiByChat() throws Exception {
        Wiki target = saveWiki("휴가 규정", "wiki/ALL/pages/vacation.md");
        when(aiClient.editWiki(any())).thenAnswer(invocation -> {
            WikiEditRequest request = invocation.getArgument(0);
            // AI 서버는 만들거나 고친 위키에만 근거를 붙이고, 지우는 위키에는 붙이지 않는다(local.py pending_changes).
            return new WikiEditResponse("하나로 합쳤습니다", List.of(), List.of(
                    new WikiChange("update", target.id().toString(), null, null, null, "# 휴가 규정\n합친 내용",
                            List.of(new Evidence(request.adminInstructionDocumentId(), "1", "지시", "내용"))),
                    new WikiChange("delete", wiki.id().toString(), null, null, null, null, List.of())
            ), List.of(), List.of());
        });

        WikiChatReplyResponse reply = chat.sendChatMessage(wiki.id(), "중복된 규정을 하나로 합쳐 주세요");

        assertThat(wikis.findById(wiki.id())).isEmpty();
        assertThat(wikiQueries.getWiki(target.id()).contentMarkdown()).isEqualTo("# 휴가 규정\n합친 내용");
        assertThat(reply.updatedWiki()).as("지워진 위키의 상세는 없다").isNull();
        assertThat(chat.getChatMessages(target.id(), 1, 20).items())
                .extracting(WikiChatMessageResponse::content)
                .containsExactly("중복된 규정을 하나로 합쳐 주세요", "하나로 합쳤습니다");
    }

    @Test
    @DisplayName("보던 위키를 지워 달라고 하면 지우고, 대화는 어느 위키에도 붙지 않은 채 남는다")
    void deletesViewedWikiByChat() {
        when(aiClient.editWiki(any())).thenReturn(new WikiEditResponse("지웠습니다", List.of(), List.of(
                new WikiChange("delete", wiki.id().toString(), null, null, null, null, List.of())
        ), List.of(), List.of()));

        WikiChatReplyResponse reply = chat.sendChatMessage(wiki.id(), "이 위키를 지워 주세요");

        assertThat(wikis.findById(wiki.id())).isEmpty();
        assertThat(reply.updatedWiki()).isNull();
        assertThat(reply.agentMessage().wikiId()).isNull();
        assertThat(jdbc.queryForList("select content from wiki_chat_message where wiki_id is null", String.class))
                .containsExactlyInAnyOrder("이 위키를 지워 주세요", "지웠습니다");
    }

    @Test
    @DisplayName("다음 지시를 받아 적는 사이 앞선 채팅이 고친 위키가 옛 상태로 되돌아가지 않는다")
    void writingInstructionDoesNotRevertConcurrentEdit() throws Exception {
        CountDownLatch firstWaitingForAi = new CountDownLatch(1);
        CountDownLatch secondReadWiki = new CountDownLatch(1);
        CountDownLatch resumeSecond = new CountDownLatch(1);
        when(aiClient.editWiki(any())).thenAnswer(invocation -> {
            WikiEditRequest request = invocation.getArgument(0);
            if (!request.instruction().equals("첫째 지시")) {
                return new WikiEditResponse("바꿀 것이 없습니다", List.of(), List.of(), List.of(), List.of());
            }
            firstWaitingForAi.countDown();
            await(secondReadWiki);
            return new WikiEditResponse("고쳤습니다", List.of(), List.of(update(
                    "# 연차 규정\n첫째 지시로 고친 내용", request.adminInstructionDocumentId())), List.of(), List.of());
        });
        Future<?> first = threads.submit(() -> chat.sendChatMessage(wiki.id(), "첫째 지시"));
        await(firstWaitingForAi);
        // 자료를 넣으면 외래 키가 공간 행을 붙잡아 첫째가 기다린다. 넣기 전, 카테고리를 찾는 때에 멈춰 세운다.
        Optional<DocumentCategory> instructions =
                documentCategories.findByScopeKeyAndName(SCOPE, DocumentCategory.ADMIN_INSTRUCTION);
        doAnswer(invocation -> {
            secondReadWiki.countDown();
            await(resumeSecond);
            return instructions;
        }).when(documentCategories).findByScopeKeyAndName(SCOPE, DocumentCategory.ADMIN_INSTRUCTION);
        Future<?> second = threads.submit(() -> chat.sendChatMessage(wiki.id(), "둘째 지시"));
        await(secondReadWiki);
        try {
            // 둘째가 아무것도 잠그지 않은 때라 첫째의 반영이 여기서 끝난다.
            first.get(1, TimeUnit.SECONDS);
        } catch (TimeoutException waitingForLock) {
            // 둘째가 받아 적기를 끝내길 기다리는 중이다.
        }
        resumeSecond.countDown();
        first.get(20, TimeUnit.SECONDS);
        try {
            second.get(20, TimeUnit.SECONDS);
        } catch (ExecutionException wikiChanged) {
            assertThat(wikiChanged).hasCauseInstanceOf(BusinessException.class);
        }

        assertThat(wikiQueries.getWiki(wiki.id()).contentMarkdown()).isEqualTo("# 연차 규정\n첫째 지시로 고친 내용");
    }

    private Wiki saveWiki(String title, String path) throws IOException {
        Wiki saved = wikis.save(Wiki.create(SCOPE, wiki.wikiCategoryId(), title));
        saved.assignStoragePath(path);
        saved.changeContentHash("0".repeat(64));
        wikiFiles.storeWikiMarkdown(path, "# " + title);
        return wikis.save(saved);
    }

    private List<String> queuedForCleanup() throws IOException {
        Path queue = storageRoot.resolve(".retired-publications");
        List<String> paths = new ArrayList<>();
        try (var entries = Files.newDirectoryStream(queue, "*.txt")) {
            for (Path entry : entries) {
                paths.addAll(Files.readAllLines(entry));
            }
        }
        return paths;
    }

    /** 반영 트랜잭션이 새 본문을 쓰고 검색 색인까지 고친 직후에 멈춰 세웁니다. */
    private PausedPublication pauseAfterWrite() {
        PausedPublication paused = new PausedPublication();
        doAnswer(paused::pauseThenFail).when(searchIndexer).replace(any(), any());
        return paused;
    }

    /** 반영 트랜잭션을 커밋 전에 멈춰 세우고, 그 사이 위키를 열어 본 뒤 반영을 실패시켜 되돌립니다. */
    private final class PausedPublication {

        private final CountDownLatch written = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        Object pauseThenFail(InvocationOnMock invocation) throws Throwable {
            invocation.callRealMethod();
            written.countDown();
            await(release);
            throw new IllegalStateException("반영 도중 실패");
        }

        String openWikiThenFail() throws InterruptedException {
            try {
                await(written);
                return wikiQueries.getWiki(wiki.id()).contentMarkdown();
            } finally {
                release.countDown();
            }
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
                Document.uploaded(adminId, categoryId, SCOPE, name, "pending", "text/markdown", 20).approveOnUpload());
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
