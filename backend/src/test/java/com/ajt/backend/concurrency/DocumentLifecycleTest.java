package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

import com.ajt.backend.domain.document.api.DocumentMetadataUpdateRequest;
import com.ajt.backend.domain.document.api.DocumentUploadRequest;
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
import com.ajt.backend.domain.document.service.AiJobQueue;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.document.service.DocumentManagementService;
import com.ajt.backend.domain.document.service.DocumentParseWorker;
import com.ajt.backend.domain.document.service.DeletedDocumentService;
import com.ajt.backend.domain.document.service.DocumentDuplicates;
import com.ajt.backend.domain.document.service.DocumentUploadService;
import com.ajt.backend.domain.document.service.DocumentVersionService;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.domain.wiki.api.WikiDetailResponse;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.service.WikiQueryService;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.ai.client.SourceParseRequest;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
import com.ajt.backend.global.ai.client.WikiDocumentChangeType;
import com.ajt.backend.global.ai.client.WikiTransformationRequest;
import com.ajt.backend.global.ai.client.WikiTransformationResponse;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.Evidence;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.WikiChange;
import com.ajt.backend.support.PostgresTestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.FileSystemUtils;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 자료를 옮기고 지우고 되살리는 동안 위키와 자료가 어긋나지 않는지 실제 PostgreSQL 로 확인합니다. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Timeout(60)
@DisplayName("자료의 일생")
class DocumentLifecycleTest {

    private static Path root;

    @Autowired private DocumentUploadService uploads;
    @Autowired private DocumentManagementService management;
    @Autowired private DeletedDocumentService deletedDocuments;
    @Autowired private DocumentVersionService versions;
    @Autowired private AiJobCancelService jobCancels;
    @Autowired private AiJobQueue queue;
    @Autowired private DocumentParseWorker worker;
    @Autowired private WikiQueryService wikiQueries;
    @Autowired private AiJobRepository jobs;
    @Autowired private DocumentRepository documents;
    @Autowired private DocumentCategoryRepository categories;
    @Autowired private WikiScopeRepository scopes;
    @Autowired private WikiRepository wikis;
    @Autowired private WikiCategoryRepository wikiCategories;
    @Autowired private WikiFileStorage wikiFiles;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;
    @Autowired private DocumentDuplicates duplicates;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private SpaceAccessPolicy scopePolicy;
    @MockitoBean private AiClient aiClient;

    /** 켜 두면 전체 공개 공간에서 자료를 빼는 AI 요청이 실패한다. */
    private final AtomicBoolean removalFails = new AtomicBoolean();
    /** 공간에서 자료를 빼 달라고 AI 에 보낸 요청들 */
    private final List<WikiTransformationRequest> removals = new CopyOnWriteArrayList<>();
    /** 전체 공개 공간에 보낸 모든 요청 */
    private final List<WikiTransformationRequest> requestsToAll = new CopyOnWriteArrayList<>();
    private long categoryOfAll;
    private long categoryOfD1;
    private Wiki leaveWiki;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            root = Files.createTempDirectory("ajt-lifecycle-test");
            registry.add("ajt.document.storage.root-path", () -> root.toString());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @BeforeEach
    void seed() throws IOException {
        FileSystemUtils.deleteRecursively(root);
        Files.createDirectories(root);
        jdbc.execute("""
                truncate table wiki_chat_message, wiki_search_chunk, wiki, wiki_category, ai_job, document_version,
                    document, document_category, wiki_scope, member, department restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('인사부')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'kim@example.test', '김관리', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE')
                """);
        scopes.save(WikiScope.all());
        scopes.save(TestSpaces.space(1L));
        categoryOfAll = categories.save(DocumentCategory.create("ALL", "규정", null)).id();
        categoryOfD1 = categories.save(DocumentCategory.create("D1", "규정", null)).id();
        long wikiCategoryId = wikiCategories.save(WikiCategory.create("ALL", "인사 규정", null)).id();
        leaveWiki = wikis.save(Wiki.create("ALL", wikiCategoryId, "연차 안내"));
        leaveWiki.assignStoragePath("wiki/ALL/pages/leave.md");
        leaveWiki.changeContentHash("0".repeat(64));
        wikiFiles.storeWikiMarkdown(leaveWiki.wikiPath(), "# 연차 안내");
        leaveWiki = wikis.save(leaveWiki);
        removalFails.set(false);
        removals.clear();
        requestsToAll.clear();

        when(currentMember.currentMember()).thenReturn(new CurrentMember(1L));
        when(scopePolicy.resolve(anyLong())).thenReturn(TestSpaces.superAdmin());
        when(aiClient.parseSource(any())).thenAnswer(invocation -> {
            SourceParseRequest request = invocation.getArgument(0);
            return new SourceParseResponse("parse", SourceType.WIKI, request.sourceId(),
                    "# " + request.file().getContentAsString(StandardCharsets.UTF_8), List.of());
        });
        // 전체 공개 공간에 들어온 자료는 「연차 안내」의 근거가 되고, 빠지면 근거에서 빠진다. 다른 공간은 위키를 만들지 않는다.
        when(aiClient.transformWiki(any())).thenAnswer(invocation -> {
            WikiTransformationRequest request = invocation.getArgument(0);
            if (!"ALL".equals(request.scopeKey())) {
                return new WikiTransformationResponse("반영했습니다", List.of(), List.of(), List.of(), List.of());
            }
            requestsToAll.add(request);
            String current = wikiFiles.readWikiMarkdown(wikis.findById(leaveWiki.id()).orElseThrow().wikiPath());
            if (request.changeType() == WikiDocumentChangeType.DOCUMENT_REPLACED) {
                // 옛 본문을 새 본문으로 바꾼다. 같은 자료의 내용이 두 번 들어가지 않는다.
                current = current.lines().filter(line -> !line.contains(request.documentId() + "번 자료"))
                        .collect(java.util.stream.Collectors.joining("\n"));
            }
            if (request.changeType() == WikiDocumentChangeType.DOCUMENT_REMOVED) {
                removals.add(request);
                if (removalFails.get()) {
                    throw new IllegalStateException("AI 서버가 응답하지 않습니다");
                }
                String removedName = request.documentId() + "번 자료";
                String kept = current.lines().filter(line -> !line.contains(removedName))
                        .collect(java.util.stream.Collectors.joining("\n"));
                return new WikiTransformationResponse("뺐습니다", List.of(), List.of(update(kept, null)),
                        List.of(), List.of());
            }
            // 본문이 파일 이름으로 인용해야 근거로 남는다. 인용이 없으면 빼기 전에 기록만 지운다.
            // 파일을 바꾸는 중이면 반영된 뒤의 이름(바꾼 파일 이름)으로 인용한다.
            String fileName = request.replacementFileName() != null ? request.replacementFileName()
                    : documents.findById(Long.parseLong(request.documentId())).orElseThrow().originalFileName();
            return new WikiTransformationResponse("반영했습니다", List.of(), List.of(update(
                    current + "\n" + request.documentId() + "번 자료 내용[^" + fileName + "]", request.documentId())),
                    List.of(), List.of());
        });
    }

    @Test
    @DisplayName("옮기기 전 공간에서 빼지 못한 자료는 그 공간 위키의 근거에서 바로 빠지고, 다시 시도하면 그 공간에서 뺀다")
    void failedRemovalFromOldSpaceIsVisibleAndRetryable() throws Exception {
        long moved = processed("연차규정.md", "연차는 3일 전에 신청");
        long staying = processed("휴가규정.md", "휴가는 팀장 승인");
        assertThat(wikis.findById(leaveWiki.id()).orElseThrow().documentRefs()).containsExactly(moved, staying);

        removalFails.set(true);
        management.update(moved, new DocumentMetadataUpdateRequest(categoryOfD1, "D1"));
        List<AiJob> finished = runAll();

        assertThat(finished).extracting(AiJob::scopeKey, AiJob::status).containsExactly(
                org.assertj.core.groups.Tuple.tuple("ALL", AiJobStatus.FAILED),
                org.assertj.core.groups.Tuple.tuple("D1", AiJobStatus.COMPLETED));
        assertThat(evidenceOfLeaveWiki()).as("옮긴 자료는 옛 공간 위키의 근거로 보이지 않는다")
                .containsExactly(String.valueOf(staying));
        assertThat(documents.findById(moved).orElseThrow().pendingRemovalScopeKey()).isEqualTo("ALL");
        assertThat(management.getDocument(moved).pendingRemovalSpaceName()).isEqualTo("전체 공개");

        removalFails.set(false);
        management.retry(moved);
        assertThat(runAll()).extracting(AiJob::scopeKey, AiJob::status)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("ALL", AiJobStatus.COMPLETED));

        assertThat(wikis.findById(leaveWiki.id()).orElseThrow().documentRefs()).containsExactly(staying);
        assertThat(documents.findById(moved).orElseThrow().pendingRemovalScopeKey()).isNull();
        assertThat(documents.findById(moved).orElseThrow().status()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(management.getDocument(moved).pendingRemovalSpaceName()).isNull();
    }

    @Test
    @DisplayName("지운 자료는 위키에서 빠진 뒤 「지운 자료」에 30일 남고, 되살리면 AI 가 다시 읽어 위키에 넣는다")
    void deletedDocumentWaitsInTrashAndCanBeRestored() throws Exception {
        long deleted = processed("연차규정.md", "연차는 3일 전에 신청");
        long staying = processed("휴가규정.md", "휴가는 팀장 승인");

        management.delete(deleted);
        runAll();

        assertThat(wikis.findById(leaveWiki.id()).orElseThrow().documentRefs()).containsExactly(staying);
        assertThat(listedDocuments()).as("목록에서는 빠진다").containsExactly(String.valueOf(staying));
        assertThatThrownBy(() -> management.getDocument(deleted)).isInstanceOf(BusinessException.class)
                .extracting(exception -> ((BusinessException) exception).errorCode()).isEqualTo(ErrorCode.NOT_FOUND);
        assertThat(storedFiles()).as("파일은 30일 동안 남는다").anyMatch(path -> path.contains("/" + deleted + "/"));
        assertThat(deletedDocuments.findDeleted().items()).singleElement().satisfies(item -> {
            assertThat(item.documentId()).isEqualTo(String.valueOf(deleted));
            assertThat(item.originalFileName()).isEqualTo("연차규정.md");
            assertThat(item.spaceName()).isEqualTo("전체 공개");
            assertThat(item.deletedBy().name()).isEqualTo("김관리");
            assertThat(Duration.between(item.deletedAt(), item.purgeAt())).isEqualTo(Duration.ofDays(30));
        });

        deletedDocuments.restore(deleted);
        runAll();

        assertThat(deletedDocuments.findDeleted().items()).isEmpty();
        assertThat(management.getDocument(deleted).status()).isEqualTo("completed");
        assertThat(wikis.findById(leaveWiki.id()).orElseThrow().documentRefs()).containsExactlyInAnyOrder(staying, deleted);
    }

    @Test
    @DisplayName("차례를 기다리던 삭제를 멈추면 자료가 지우는 중으로 굳지 않고, 다시 시도하면 지워진다")
    void stoppedDeletionCanBeRetried() {
        long document = processed("연차규정.md", "연차는 3일 전에 신청");
        management.delete(document);

        jobCancels.cancel(waitingJobIn("ALL").id());

        assertThat(management.getDocument(document).status()).isEqualTo("failed");
        assertThat(management.getDocument(document).failureReason()).contains("멈춰");
        assertThat(evidenceOfLeaveWiki()).as("위키에는 그대로 남아 있다").containsExactly(String.valueOf(document));

        management.retry(document);
        runAll();
        assertThat(deletedDocuments.findDeleted().items()).extracting(item -> item.documentId())
                .containsExactly(String.valueOf(document));
    }

    @Test
    @DisplayName("작업자가 막 집은 삭제를 멈춰도, 멈춘 뒤 서버가 꺼져도 자료가 지우는 중으로 굳지 않는다")
    void stoppedDeletionDoesNotStayDeletingAfterClaim() {
        long stoppedBeforeStart = processed("연차규정.md", "연차는 3일 전에 신청");
        management.delete(stoppedBeforeStart);
        AiJob claimed = queue.claimNext().orElseThrow();
        jobCancels.cancel(claimed.id());
        worker.parse(claimed);
        assertThat(management.getDocument(stoppedBeforeStart).status()).isEqualTo("failed");

        long serverDied = processed("휴가규정.md", "휴가는 팀장 승인");
        management.delete(serverDied);
        AiJob abandoned = queue.claimNext().orElseThrow();
        jobCancels.cancel(abandoned.id());
        jdbc.update("update ai_job set lease_expires_at = lease_expires_at - interval '1 day' where job_id = ?",
                abandoned.id());
        queue.recoverAbandoned();
        assertThat(management.getDocument(serverDied).status()).isEqualTo("failed");
    }

    @Test
    @DisplayName("AI 가 아무것도 빼지 않은 삭제는 몇 번을 다시 시도해도 지운 것으로 끝나지 않는다")
    void emptyRemovalNeverCountsAsDeleted() {
        long deleted = processed("연차규정.md", "연차는 3일 전에 신청");
        long staying = processed("휴가규정.md", "휴가는 팀장 승인");
        doReturn(new WikiTransformationResponse("바꿀 것이 없습니다", List.of(), List.of(), List.of(), List.of()))
                .when(aiClient).transformWiki(any());

        management.delete(deleted);
        assertThat(runAll()).extracting(AiJob::status).containsExactly(AiJobStatus.FAILED);
        assertThat(wikis.findById(leaveWiki.id()).orElseThrow().documentRefs())
                .as("위키 본문에 남아 있으니 근거 기록도 남는다").containsExactly(deleted, staying);

        management.retry(deleted);
        assertThat(runAll()).extracting(AiJob::status).containsExactly(AiJobStatus.FAILED);
        assertThat(deletedDocuments.findDeleted().items()).isEmpty();
    }

    @Test
    @DisplayName("다른 공간으로 옮긴 자료에는 옛 공간의 위키 제목이 보이지 않는다")
    void movedDocumentDoesNotNameWikisOfOldSpace() {
        long moved = processed("연차규정.md", "연차는 3일 전에 신청");
        assertThat(management.getDocument(moved).relatedWikis()).extracting("title").containsExactly("연차 안내");

        management.update(moved, new DocumentMetadataUpdateRequest(categoryOfD1, "D1"));

        assertThat(management.getDocument(moved).relatedWikis()).isEmpty();
        assertThat(management.findDocuments(1, 50, null, null, null, null, null, null, null, null, null, null, null)
                .items()).singleElement().satisfies(item -> {
                    assertThat(item.relatedWikis()).isEmpty();
                    assertThat(item.wikiCount()).isZero();
                });
    }

    @Test
    @DisplayName("파일을 바꾸는 사이 위키가 바뀌면 새 내용으로 다시 요청해 반영한다")
    void replacementRetriesWhenWikiChangedMeanwhile() throws Exception {
        long document = processed("연차규정.md", "연차는 3일 전에 신청");
        AtomicInteger requests = new AtomicInteger();
        doAnswer(invocation -> {
            if (requests.incrementAndGet() == 1) {
                jdbc.update("update wiki_scope set scope_version = scope_version + 1 where scope_key = 'ALL'");
            }
            return new WikiTransformationResponse("반영했습니다", List.of(), List.of(update(
                    "# 연차 안내\n연차는 5일 전에 신청[^연차규정-2차.md]", String.valueOf(document))), List.of(), List.of());
        }).when(aiClient).transformWiki(any());

        management.replaceFile(document, file("연차규정-2차.md", "연차는 5일 전에 신청"));
        assertThat(runAll()).extracting(AiJob::status).containsExactly(AiJobStatus.COMPLETED);

        assertThat(requests).hasValue(2);
        assertThat(management.getDocument(document).originalFileName()).isEqualTo("연차규정-2차.md");
    }

    @Test
    @DisplayName("위키에서 빼지 못한 삭제를 다른 관리자가 다시 시도해도 「지운 자료」에는 처음 지운 사람이 남는다")
    void retriedDeletionKeepsWhoDeletedIt() throws Exception {
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'lee@example.test', '이관리', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE')
                """);
        long deleted = processed("연차규정.md", "연차는 3일 전에 신청");
        processed("휴가규정.md", "휴가는 팀장 승인");
        removalFails.set(true);
        management.delete(deleted);
        assertThat(runAll()).extracting(AiJob::status).containsExactly(AiJobStatus.FAILED);

        removalFails.set(false);
        when(currentMember.currentMember()).thenReturn(new CurrentMember(2L));
        management.retry(deleted);
        assertThat(runAll()).extracting(AiJob::status).containsExactly(AiJobStatus.COMPLETED);

        assertThat(deletedDocuments.findDeleted().items()).singleElement()
                .satisfies(item -> assertThat(item.deletedBy().name()).isEqualTo("김관리"));
    }

    @Test
    @DisplayName("같은 파일은 DB 의 거절 이름으로 알아보고, 다른 제약에 걸린 저장은 파일 이름이 그 이름을 담아도 같은 파일이라 하지 않는다")
    void duplicateIsToldByConstraintNameNotMessageText() {
        long first = processed("연차규정.md", "연차는 3일 전에 신청");
        String hash = documents.findById(first).orElseThrow().contentHash();

        Document copy = Document.uploaded(1L, categoryOfAll, "ALL", "사본.md", "ALL/sources/copy.md", "text/markdown", 10);
        copy.recordContentHash(hash);
        assertThatThrownBy(() -> duplicates.saveAndFlush(copy)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.DUPLICATE_DOCUMENT));

        // PostgreSQL 은 CHECK 위반 설명에 행 전체를 싣는다. 파일 이름에 인덱스 이름이 들어 있어도 속지 않는다.
        Document tooBig = Document.uploaded(1L, categoryOfAll, "ALL", "uk_document_scope_content.md",
                "ALL/sources/big.md", "text/markdown", 30_000_000);
        assertThatThrownBy(() -> duplicates.saveAndFlush(tooBig))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("AI 가 읽기 전에 지운 자료도 「지운 자료」로 가고, 그동안 같은 파일을 다시 올릴 수 있다")
    void unprocessedDocumentGoesToTrashAndFreesItsFile() {
        long deleted = waitingForAi("연차규정.md", "연차는 3일 전에 신청");

        management.delete(deleted);

        assertThat(deletedDocuments.findDeleted().items()).extracting(item -> item.documentId())
                .containsExactly(String.valueOf(deleted));
        long again = upload("연차규정.md", "연차는 3일 전에 신청");
        assertThatThrownBy(() -> deletedDocuments.restore(deleted)).isInstanceOf(BusinessException.class)
                .extracting(exception -> ((BusinessException) exception).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_DOCUMENT);
        assertThat(listedDocuments()).containsExactly(String.valueOf(again));
    }

    @Test
    @DisplayName("30일이 지난 지운 자료는 지난 버전까지 파일째 지운다")
    void expiredTrashIsErased() throws Exception {
        long expired = waitingForAi("연차규정.md", "연차는 3일 전에 신청");
        long recent = waitingForAi("휴가규정.md", "휴가는 팀장 승인");
        management.delete(expired);
        management.delete(recent);
        jdbc.update("update document set deleted_at = deleted_at - interval '31 days' where document_id = ?", expired);

        assertThat(deletedDocuments.purgeExpired()).isEqualTo(1);

        assertThat(documents.findById(expired)).isEmpty();
        assertThat(documents.findById(recent)).isPresent();
        assertThat(storedFiles()).noneMatch(path -> path.contains("/" + expired + "/"));
        assertThat(deletedDocuments.findDeleted().items()).extracting(item -> item.documentId())
                .containsExactly(String.valueOf(recent));
    }

    @Test
    @DisplayName("공간을 정하지 않고 올린 지 30일이 지난 자료는 매일 정리할 때 파일째 지운다")
    void unclassifiedUploadsExpireAfterThirtyDays() throws Exception {
        long forgotten = unclassified("연차규정.md", "연차는 3일 전에 신청");
        long recent = unclassified("휴가규정.md", "휴가는 팀장 승인");
        long classified = waitingForAi("출장규정.md", "출장은 하루 전에 신청");
        String forgottenPath = documents.findById(forgotten).orElseThrow().originalPath();
        jdbc.update("update document set created_at = created_at - interval '31 days',"
                + " updated_at = updated_at - interval '31 days' where document_id in (?, ?)", forgotten, classified);
        jdbc.update("update document set created_at = created_at - interval '29 days',"
                + " updated_at = updated_at - interval '29 days' where document_id = ?", recent);

        assertThat(deletedDocuments.purgeExpired()).isEqualTo(1);

        assertThat(documents.findById(forgotten)).isEmpty();
        assertThat(documents.findById(recent)).isPresent();
        assertThat(documents.findById(classified)).isPresent();
        assertThat(storedFiles()).noneMatch(path -> path.contains("/" + forgotten + "/"));
        assertThat(retiredPaths()).as("다른 자료처럼 정리 목록에 적는다").contains(forgottenPath);
    }

    @Test
    @DisplayName("공간을 정하지 않은 자료라도 최근에 파일을 바꿨으면 올린 지 30일이 지나도 지우지 않는다")
    void unclassifiedUploadWithRecentlyReplacedFileIsKept() throws Exception {
        long replaced = unclassified("연차규정.md", "연차는 3일 전에 신청");
        long forgotten = unclassified("휴가규정.md", "휴가는 팀장 승인");
        jdbc.update("update document set created_at = created_at - interval '31 days',"
                + " updated_at = updated_at - interval '31 days' where document_id in (?, ?)", replaced, forgotten);
        management.replaceFile(replaced, file("연차규정_v2.md", "연차는 5일 전에 신청"));

        assertThat(deletedDocuments.purgeExpired()).isEqualTo(1);

        assertThat(documents.findById(replaced)).as("방금 파일을 바꾼 자료").isPresent();
        assertThat(documents.findById(forgotten)).isEmpty();
    }

    @Test
    @DisplayName("옛 공간에서 빼지 못한 자료는 그 사이 본문 파일이 바뀌어도 옛 공간에 있던 본문으로 빼고, 빼기 전에는 파일을 바꾸거나 되돌리거나 합칠 수 없다")
    void retryRemovesTheTextThatWasInTheOldSpace() throws Exception {
        long moved = processed("연차규정.md", "연차는 3일 전에 신청");
        management.replaceFile(moved, file("연차규정_v2.md", "연차는 5일 전에 신청"));
        runAll();
        processed("휴가규정.md", "휴가는 팀장 승인");  // 위키가 옮긴 자료만 근거로 삼으면 AI 없이 위키째 지운다.
        removalFails.set(true);
        management.update(moved, new DocumentMetadataUpdateRequest(categoryOfD1, "D1"));
        runAll();
        assertThat(documents.findById(moved).orElseThrow().pendingRemovalScopeKey()).isEqualTo("ALL");

        long other = Long.parseLong(uploads.upload(DocumentUploadRequest.of(
                List.of(file("출장규정.md", "출장은 하루 전 신청")), null, null)).documentIds().getFirst());
        assertRemovalPending(() -> management.replaceFile(moved, file("연차규정_v3.md", "연차는 7일 전에 신청")));
        assertRemovalPending(() -> versions.restore(moved, 1));
        assertRemovalPending(() -> versions.mergeAsNewVersion(moved, other, null));

        // 새 공간의 본문 파일이 그 사이 달라졌다. 옛 공간의 위키에 든 것은 여전히 옮기기 전 본문이다.
        Files.writeString(root.resolve(documents.findById(moved).orElseThrow().parsedPath()), "# 전혀 다른 본문");
        removalFails.set(false);
        removals.clear();
        management.retry(moved);
        runAll();

        assertThat(removals).singleElement().satisfies(request ->
                assertThat(request.removedParsedMarkdown()).isEqualTo("# 연차는 5일 전에 신청"));
        assertThat(documents.findById(moved).orElseThrow().pendingRemovalScopeKey()).isNull();
    }

    @Test
    @DisplayName("옛 공간에서 빼는 작업을 취소하거나 작업자가 사라져 멈춰도 새 공간의 자료는 그대로 두고, 옛 공간에서 빼지 못했다고 적는다")
    void stoppedRemovalFromOldSpaceIsRecordedAsPending() {
        long cancelled = processed("연차규정.md", "연차는 3일 전에 신청");
        long abandoned = processed("휴가규정.md", "휴가는 팀장 승인");
        processed("출장규정.md", "출장은 하루 전 신청");  // 위키가 옮긴 자료만 근거로 삼지 않게 한다.

        management.update(cancelled, new DocumentMetadataUpdateRequest(categoryOfD1, "D1"));
        jobCancels.cancel(waitingJobIn("ALL").id());
        runAll();

        assertThat(documents.findById(cancelled).orElseThrow()).satisfies(document -> {
            assertThat(document.status()).as("새 공간의 작업은 끝까지 돈다").isEqualTo(DocumentStatus.COMPLETED);
            assertThat(document.pendingRemovalScopeKey()).isEqualTo("ALL");
            assertThat(document.pendingRemovalMarkdown()).isEqualTo("# 연차는 3일 전에 신청");
        });

        management.update(abandoned, new DocumentMetadataUpdateRequest(categoryOfD1, "D1"));
        // 새 공간의 작업이 읽는 중인데, 옛 공간에서 빼던 작업자가 세 번 사라졌다.
        jdbc.update("update document set status = 'PARSING' where document_id = ?", abandoned);
        jdbc.update("""
                update ai_job set status = 'PROCESSING', attempt = 3, started_at = '2000-01-01',
                    lease_expires_at = '2000-01-01' where job_id = ?
                """, waitingJobIn("ALL").id());
        queue.recoverAbandoned();

        assertThat(documents.findById(abandoned).orElseThrow()).satisfies(document -> {
            assertThat(document.status()).as("새 공간의 작업을 건드리지 않는다").isEqualTo(DocumentStatus.PARSING);
            assertThat(document.pendingRemovalScopeKey()).isEqualTo("ALL");
            assertThat(document.pendingRemovalMarkdown()).isEqualTo("# 휴가는 팀장 승인");
        });
    }

    @Test
    @DisplayName("볼 수 없는 옛 공간은 이름도 알리지 않고, 그 공간을 관리하는 사람만 그 공간에서 다시 뺄 수 있다")
    void pendingRemovalInUnreadableSpaceIsNotNamed() {
        scopes.save(TestSpaces.space(2L));
        long id = Long.parseLong(uploads.upload(DocumentUploadRequest.of(
                List.of(file("연차규정.md", "연차는 3일 전에 신청")), categoryOfD1, "D1")).documentIds().getFirst());
        runAll();
        jdbc.update("update document set pending_removal_scope_key = 'D2', pending_removal_markdown = '# 옛 본문' "
                + "where document_id = ?", id);

        when(scopePolicy.resolve(anyLong())).thenReturn(TestSpaces.managerOf("D1"));
        assertThat(management.getDocument(id)).satisfies(detail -> {
            assertThat(detail.removalPending()).isTrue();
            assertThat(detail.pendingRemovalScopeKey()).isNull();
            assertThat(detail.pendingRemovalSpaceName()).isNull();
        });
        assertThat(management.findDocuments(1, 50, null, null, null, null, null, null, null, null, null, null, null)
                .items()).singleElement().satisfies(item -> {
                    assertThat(item.removalPending()).isTrue();
                    assertThat(item.pendingRemovalScopeKey()).isNull();
                    assertThat(item.pendingRemovalSpaceName()).isNull();
                });
        assertThatThrownBy(() -> management.retry(id)).isInstanceOfSatisfying(BusinessException.class, error -> {
            assertThat(error.errorCode()).isEqualTo(ErrorCode.FORBIDDEN);
            assertThat(error.getMessage()).doesNotContain("D2");
        });
        assertThatThrownBy(() -> management.delete(id)).isInstanceOfSatisfying(BusinessException.class, error -> {
            assertThat(error.errorCode()).isEqualTo(ErrorCode.DOCUMENT_REMOVAL_PENDING);
            assertThat(error.getMessage()).doesNotContain("D2");
        });
        assertThat(jobs.findAll()).noneMatch(job -> job.scopeKey().equals("D2"));

        when(scopePolicy.resolve(anyLong())).thenReturn(TestSpaces.managerOf("D1", "D2"));
        assertThat(management.getDocument(id)).satisfies(detail -> {
            assertThat(detail.pendingRemovalScopeKey()).isEqualTo("D2");
            assertThat(detail.pendingRemovalSpaceName()).isEqualTo("D2 공간");
        });
        management.retry(id);
        runAll();
        assertThat(documents.findById(id).orElseThrow().pendingRemovalScopeKey()).isNull();
    }

    @Test
    @DisplayName("옛 공간에서 빼지 못한 채 그 공간으로 되돌려 옮기면 그 공간에 남은 옛 본문을 바꾸게 하고, 응답에도 빼지 못했다고 하지 않는다")
    void movingBackIntoPendingSpaceReplacesTheOldText() throws IOException {
        long moved = processed("연차규정.md", "연차는 3일 전에 신청");
        processed("휴가규정.md", "휴가는 팀장 승인");
        removalFails.set(true);
        management.update(moved, new DocumentMetadataUpdateRequest(categoryOfD1, "D1"));
        runAll();
        removalFails.set(false);
        requestsToAll.clear();

        var response = management.update(moved, new DocumentMetadataUpdateRequest(categoryOfAll, "ALL"));

        assertThat(response.document().removalPending()).isFalse();
        assertThat(response.document().pendingRemovalScopeKey()).isNull();
        runAll();
        assertThat(requestsToAll).singleElement().satisfies(request -> {
            assertThat(request.changeType()).isEqualTo(WikiDocumentChangeType.DOCUMENT_REPLACED);
            assertThat(request.removedParsedMarkdown()).isEqualTo("# 연차는 3일 전에 신청");
        });
        assertThat(wikiFiles.readWikiMarkdown(wikis.findById(leaveWiki.id()).orElseThrow().wikiPath()))
                .containsOnlyOnce(moved + "번 자료 내용");
        assertThat(documents.findById(moved).orElseThrow()).satisfies(document -> {
            assertThat(document.status()).isEqualTo(DocumentStatus.COMPLETED);
            assertThat(document.pendingRemovalScopeKey()).isNull();
            assertThat(document.pendingRemovalMarkdown()).isNull();
        });
    }

    private AiJob waitingJobIn(String scopeKey) {
        return jobs.findAll().stream()
                .filter(job -> job.scopeKey().equals(scopeKey) && job.status() == AiJobStatus.WAITING)
                .findFirst().orElseThrow();
    }

    private static void assertRemovalPending(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, error ->
                assertThat(error.errorCode()).isEqualTo(ErrorCode.DOCUMENT_REMOVAL_PENDING));
    }

    @Test
    @DisplayName("공간 관리자가 공간을 정해 올린 자료는 AI 가 바로 읽고, 구성원이 올린 자료는 승인을 기다린다")
    void managerUploadsAreReadRightAway() {
        var response = uploads.upload(DocumentUploadRequest.of(
                List.of(file("연차규정.md", "연차는 3일 전에 신청"), file("휴가규정.md", "휴가는 팀장 승인")),
                categoryOfAll, "ALL"));
        long first = Long.parseLong(response.documentIds().getFirst());

        assertThat(response.jobId()).isNotNull();
        assertThat(jobs.findAll()).singleElement().satisfies(job -> {
            assertThat(job.scopeKey()).isEqualTo("ALL");
            assertThat(job.documentIds()).containsExactlyElementsOf(
                    response.documentIds().stream().map(Long::parseLong).toList());
        });
        runAll();
        assertThat(documents.findById(first).orElseThrow().status()).isEqualTo(DocumentStatus.COMPLETED);

        when(scopePolicy.resolve(anyLong())).thenReturn(TestSpaces.memberOf("D1"));
        var pending = uploads.upload(DocumentUploadRequest.of(List.of(file("출장규정.md", "출장은 하루 전 신청")),
                categoryOfAll, "ALL"));
        assertThat(pending.approvalStatus()).isEqualTo("pending");
        assertThat(pending.jobId()).isNull();
        assertThat(jobs.findAll()).hasSize(1);
    }

    @Test
    @DisplayName("맥에서 자모로 풀어 보낸 한글 파일 이름도 붙여 저장해 검색에 걸리고, 이미 저장된 이름은 한 번 고쳐 쓴다")
    void decomposedKoreanFileNamesAreComposed() throws IOException {
        String decomposed = Normalizer.normalize("연차규정.md", Normalizer.Form.NFD);
        long uploaded = Long.parseLong(uploads.upload(DocumentUploadRequest.of(
                List.of(file(decomposed, "연차는 3일 전에 신청")), null, null)).documentIds().getFirst());

        assertThat(documents.findById(uploaded).orElseThrow().originalFileName()).isEqualTo("연차규정.md");
        assertThat(management.findDocuments(1, 50, null, null, null, "연차", null, null, null, null, null, null, null)
                .items()).extracting(item -> item.documentId()).containsExactly(String.valueOf(uploaded));

        // 고치기 전에 올라와 자모로 풀린 채 저장된 이름들
        jdbc.update("update document set original_file_name = ? where document_id = ?", decomposed, uploaded);
        jdbc.update("insert into inquiry (member_id, assignee_id, title, content, priority, status, attachment_refs) "
                + "values (1, 1, '문의', '내용', 'NORMAL', 'PENDING', ?::jsonb)",
                "[{\"attachmentId\":\"a\",\"originalFileName\":\"" + Normalizer.normalize("화면.png", Normalizer.Form.NFD)
                        + "\",\"storedPath\":\"p\",\"mimeType\":\"image/png\",\"size\":1}]");

        jdbc.execute(Files.readString(Path.of("../docs/db/changes/2026-12-20-file-name-nfc.sql")));

        assertThat(jdbc.queryForObject("select original_file_name from document where document_id = ?",
                String.class, uploaded)).isEqualTo("연차규정.md");
        assertThat(jdbc.queryForObject("select attachment_refs -> 0 ->> 'originalFileName' from inquiry",
                String.class)).isEqualTo("화면.png");
    }

    @Test
    @DisplayName("올린 자료의 공간을 정하는 일이 커밋되기 전에는 옛 파일을 그대로 읽고, 되돌려지면 새로 만든 파일만 지운다")
    void choosingSpaceKeepsOldFileUntilCommit() throws IOException {
        long id = Long.parseLong(uploads.upload(DocumentUploadRequest.of(
                List.of(file("연차규정.md", "연차는 3일 전에 신청")), null, null)).documentIds().getFirst());
        String before = documents.findById(id).orElseThrow().originalPath();

        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            management.update(id, new DocumentMetadataUpdateRequest(categoryOfD1, "D1"));
            // 아직 커밋 전이다. 다른 요청은 DB 에서 옛 경로를 읽어 그 파일을 연다.
            assertThat(root.resolve(before)).as("커밋 전 옛 파일").hasContent("연차는 3일 전에 신청");
            throw new IllegalStateException("되돌린다");
        })).hasMessage("되돌린다");
        assertThat(documents.findById(id).orElseThrow().originalPath()).isEqualTo(before);
        assertThat(storedFiles()).containsExactly(root.resolve(before).toString());

        management.update(id, new DocumentMetadataUpdateRequest(categoryOfD1, "D1"));

        String after = documents.findById(id).orElseThrow().originalPath();
        assertThat(after).startsWith("wiki/D1/sources/" + id + "/");
        assertThat(root.resolve(after)).hasContent("연차는 3일 전에 신청");
        // 옛 파일은 바로 지우지 않는다. 옛 경로를 읽던 요청이 끝날 시간을 준 뒤 정리 작업이 지운다.
        assertThat(root.resolve(before)).exists();
        assertThat(retiredPaths()).contains(before);
    }

    @Test
    @DisplayName("승인 상태를 적지 않고 넣은 자료는 승인 전이 되고, 바꾸는 스크립트는 있던 자료를 건드리지 않는다")
    void approvalDefaultsToPending() throws IOException {
        String insert = """
                insert into document (uploader_id, scope_key, original_file_name, original_path, mime_type, file_size,
                    status)
                values (1, 'ALL', ?, 'wiki/ALL/sources/x', 'text/markdown', 1, 'UPLOADED')
                """;
        jdbc.update(insert, "새 규정.md");
        assertThat(jdbc.queryForObject("select approval_status from document where original_file_name = '새 규정.md'",
                String.class)).isEqualTo("PENDING");

        // 이미 운영 중인 DB 는 옛 기본값(승인)이다. 그 위에서 바꾸는 스크립트를 돌린다. DB 는 다른 시험과 함께 쓰므로
        // 실패해도 원래 기본값으로 돌려 둔다.
        String original = jdbc.queryForObject("""
                select column_default from information_schema.columns
                where table_name = 'document' and column_name = 'approval_status'
                """, String.class);
        try {
            jdbc.execute("alter table document alter column approval_status set default 'APPROVED'");
            jdbc.update(insert, "옛 규정.md");
            jdbc.execute(Files.readString(Path.of("../docs/db/changes/2026-12-21-document-approval-default.sql")));
            jdbc.update(insert, "다음 규정.md");
        } catch (IOException | RuntimeException failure) {
            jdbc.execute("alter table document alter column approval_status set default " + original);
            throw failure;
        }

        assertThat(jdbc.queryForList("select approval_status from document order by document_id", String.class))
                .containsExactly("PENDING", "APPROVED", "PENDING");
    }

    /** 정리 작업이 나중에 지우도록 적어 둔 파일입니다. */
    private List<String> retiredPaths() throws IOException {
        Path queue = root.resolve(".retired-publications");
        if (!Files.exists(queue)) {
            return List.of();
        }
        try (var entries = Files.list(queue)) {
            List<String> paths = new ArrayList<>();
            for (Path entry : entries.toList()) {
                paths.addAll(Files.readAllLines(entry));
            }
            return paths;
        }
    }

    private List<String> listedDocuments() {
        return management.findDocuments(1, 50, null, null, null, null, null, null, null, null, null, null, null)
                .items().stream().map(item -> item.documentId()).toList();
    }

    /** 저장소에 남아 있는 원본·본문 파일입니다. */
    private List<String> storedFiles() throws IOException {
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).map(Path::toString)
                    .filter(path -> path.contains("/sources/")).toList();
        }
    }

    private List<String> evidenceOfLeaveWiki() {
        return wikiQueries.getWiki(leaveWiki.id()).evidenceDocuments().stream()
                .map(WikiDetailResponse.EvidenceDocument::documentId).toList();
    }

    private WikiChange update(String markdown, String evidenceDocumentId) {
        return new WikiChange("update", leaveWiki.id().toString(), null, null, null, markdown,
                evidenceDocumentId == null ? List.of() : List.of(new Evidence(evidenceDocumentId, "1", "연차", "내용")));
    }

    private long upload(String name, String text) {
        return Long.parseLong(uploads.upload(DocumentUploadRequest.of(List.of(file(name, text)), categoryOfAll, "ALL"))
                .documentIds().getFirst());
    }

    /** 문서 관리에서 하듯 공간을 정하지 않고 올립니다. */
    private long unclassified(String name, String text) {
        return Long.parseLong(uploads.upload(DocumentUploadRequest.of(List.of(file(name, text)), null, null))
                .documentIds().getFirst());
    }

    /** 문서 관리에서 하듯 공간을 정하지 않고 올린 뒤 공간을 정합니다. AI 작업은 아직 시작하지 않았다. */
    private long waitingForAi(String name, String text) {
        long id = Long.parseLong(uploads.upload(DocumentUploadRequest.of(List.of(file(name, text)), null, null))
                .documentIds().getFirst());
        management.update(id, new DocumentMetadataUpdateRequest(categoryOfAll, "ALL"));
        return id;
    }

    /** 올리고 AI 가 읽어 위키에 반영할 때까지 돌립니다. */
    private long processed(String name, String text) {
        long id = upload(name, text);
        runAll();
        assertThat(documents.findById(id).orElseThrow().status()).isEqualTo(DocumentStatus.COMPLETED);
        return id;
    }

    /** 작업자처럼 대기열이 빌 때까지 하나씩 집어 처리하고, 처리한 작업을 순서대로 돌려줍니다. */
    private List<AiJob> runAll() {
        List<AiJob> finished = new ArrayList<>();
        for (Optional<AiJob> next = queue.claimNext(); next.isPresent(); next = queue.claimNext()) {
            worker.parse(next.get());
            finished.add(jobs.findById(next.get().id()).orElseThrow());
        }
        return finished;
    }

    private static MockMultipartFile file(String name, String text) {
        return new MockMultipartFile("file", name, "text/markdown", text.getBytes(StandardCharsets.UTF_8));
    }
}
