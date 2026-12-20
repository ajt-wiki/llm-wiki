package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ajt.backend.domain.document.api.DocumentMetadataUpdateRequest;
import com.ajt.backend.domain.document.api.DocumentSummaryResponse;
import com.ajt.backend.domain.document.api.DocumentUploadRequest;
import com.ajt.backend.domain.document.api.DocumentVersionListResponse;
import com.ajt.backend.domain.document.api.SimilarDocumentListResponse;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.model.DocumentVersion;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.DocumentVersionRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.service.AiJobQueue;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.document.service.DeletedDocumentService;
import com.ajt.backend.domain.document.service.DocumentContentHashBackfill;
import com.ajt.backend.domain.document.service.DocumentManagementService;
import com.ajt.backend.domain.document.service.DocumentParseWorker;
import com.ajt.backend.domain.document.service.DocumentUploadService;
import com.ajt.backend.domain.document.service.DocumentVersionService;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.SpaceService;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.SourceParseRequest;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
import com.ajt.backend.global.ai.client.WikiTransformationRequest;
import com.ajt.backend.global.ai.client.WikiTransformationResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.support.PostgresTestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.FileSystemUtils;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 같은 파일이 두 번 등록되지 않고, 교체해도 옛 버전이 남는지 실제 PostgreSQL 로 확인합니다. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Timeout(60)
@DisplayName("자료 중복과 버전")
class DocumentVersionConcurrencyTest {

    private static Path root;

    @Autowired private DocumentUploadService uploads;
    @Autowired private DocumentManagementService management;
    @Autowired private DeletedDocumentService deletedDocuments;
    @Autowired private DocumentVersionService versions;
    @Autowired private DocumentContentHashBackfill backfill;
    @Autowired private AiJobQueue queue;
    @Autowired private DocumentParseWorker worker;
    @Autowired private AiJobRepository jobs;
    @Autowired private DocumentRepository documents;
    @Autowired private DocumentVersionRepository versionRows;
    @Autowired private DocumentCategoryRepository categories;
    @Autowired private WikiScopeRepository scopes;
    @Autowired private SpaceService spaces;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private SpaceAccessPolicy scopePolicy;
    @MockitoBean private AiClient aiClient;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private long categoryOfAll;
    private long categoryOfD1;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            root = Files.createTempDirectory("ajt-version-test");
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
                values (1, 'kim@example.test', '김관리', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE'),
                       (1, 'lee@example.test', '이관리', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE')
                """);
        scopes.save(WikiScope.all());
        scopes.save(TestSpaces.space(1L));
        categoryOfAll = categories.save(DocumentCategory.create("ALL", "규정", null)).id();
        categoryOfD1 = categories.save(DocumentCategory.create("D1", "규정", null)).id();
        actAs(1);
        when(scopePolicy.resolve(anyLong())).thenReturn(TestSpaces.superAdmin());
        when(aiClient.parseSource(any())).thenAnswer(invocation -> {
            SourceParseRequest request = invocation.getArgument(0);
            return new SourceParseResponse("parse", SourceType.WIKI, request.sourceId(),
                    "# " + request.file().getContentAsString(StandardCharsets.UTF_8), List.of());
        });
        when(aiClient.transformWiki(any())).thenReturn(
                new WikiTransformationResponse("반영했습니다", List.of(), List.of(), List.of(), List.of()));
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("여덟 명이 이름만 다른 같은 파일을 한꺼번에 올려도 하나만 등록된다")
    void concurrentUploadsOfSameFileKeepOne() throws Exception {
        for (int round = 0; round < 10; round++) {
            String text = "본문 " + round;
            List<Object> results = together(IntStream.range(0, 8)
                    .<Callable<Object>>mapToObj(i -> () -> uploadedId(DocumentUploadRequest.of(
                            List.of(file("취업규칙_" + i + ".md", text)), categoryOfAll, "ALL"))).toList());

            assertThat(results).filteredOn(Long.class::isInstance).as("%d번째", round).hasSize(1);
            assertThat(results).filteredOn(BusinessException.class::isInstance).hasSize(7)
                    .allSatisfy(error -> assertDuplicate((BusinessException) error));
            assertThat(documents.count()).isEqualTo(round + 1);
        }
        assertThat(storedFiles()).as("거절된 파일은 저장소에도 남지 않는다").hasSize(10);
    }

    @Test
    @DisplayName("분류하기 전 자료는 겹쳐도 올릴 수 있고, 같은 공간으로 함께 분류하면 하나만 통과한다")
    void concurrentClassificationKeepsOne() throws Exception {
        long first = uploadUnclassified("취업규칙.md", "같은 본문");
        long second = uploadUnclassified("취업규칙_최종.md", "같은 본문");

        List<Object> results = together(List.of(() -> classify(first), () -> classify(second)));

        assertThat(results).filteredOn(BusinessException.class::isInstance).singleElement()
                .satisfies(error -> assertDuplicate((BusinessException) error));
        assertThat(documents.findAll()).filteredOn(Document::isClassified).hasSize(1);
    }

    @Test
    @DisplayName("공간이 다르면 같은 파일을 둘 수 있지만 그 공간으로 옮길 수는 없다")
    void sameFileMayLiveInAnotherScope() {
        upload("취업규칙.md", "본문");
        long inDepartment = upload(categoryOfD1, "D1", "취업규칙.md", "본문");

        assertThatThrownBy(() -> classify(inDepartment))
                .isInstanceOfSatisfying(BusinessException.class, DocumentVersionConcurrencyTest::assertDuplicate);
        assertThat(documents.findById(inDepartment).orElseThrow().scopeKey()).isEqualTo("D1");
    }

    @Test
    @DisplayName("여러 번 교체해도 옛 파일을 모두 받을 수 있고 누가 올렸는지 남는다")
    void replacementKeepsEveryOldFile() throws Exception {
        long id = processed("취업규칙.md", "연차 3일 전 신청");
        actAs(2);
        management.replaceFile(id, file("취업규칙_v2.md", "연차 5일 전 신청"));
        assertThat(versions.findVersions(id).items()).as("위키까지 반영되기 전에는 아직 새 버전이 아니다").hasSize(1);
        runNext();
        actAs(1);
        management.replaceFile(id, file("취업규칙_v3.md", "연차 7일 전 신청"));
        runNext();

        List<DocumentVersionListResponse.Item> items = versions.findVersions(id).items();
        assertThat(items).extracting(DocumentVersionListResponse.Item::versionNo).containsExactly(3, 2, 1);
        assertThat(items).extracting(DocumentVersionListResponse.Item::current).containsExactly(true, false, false);
        assertThat(items).extracting(item -> item.uploadedBy().name()).containsExactly("김관리", "이관리", "김관리");
        assertThat(items).extracting(DocumentVersionListResponse.Item::originalFileName)
                .containsExactly("취업규칙_v3.md", "취업규칙_v2.md", "취업규칙.md");
        assertThat(versionText(id, 1)).isEqualTo("연차 3일 전 신청");
        assertThat(versionText(id, 2)).isEqualTo("연차 5일 전 신청");
        assertThat(currentText(id)).isEqualTo("연차 7일 전 신청");
    }

    @Test
    @DisplayName("지난 버전으로 되돌리면 새 버전이 되고, 위키는 그 내용으로 다시 맞춘다")
    void restoringCreatesNewVersion() throws Exception {
        long id = processed("취업규칙.md", "연차 3일 전 신청");
        management.replaceFile(id, file("취업규칙_v2.md", "연차 5일 전 신청"));
        runNext();

        versions.restore(id, 1);
        runNext();

        assertThat(currentText(id)).isEqualTo("연차 3일 전 신청");
        assertThat(versions.findVersions(id).items()).extracting(DocumentVersionListResponse.Item::versionNo)
                .containsExactly(3, 2, 1);
        assertThat(versionText(id, 1)).isEqualTo("연차 3일 전 신청");
        assertThat(versionText(id, 2)).isEqualTo("연차 5일 전 신청");
        ArgumentCaptor<WikiTransformationRequest> requests = ArgumentCaptor.forClass(WikiTransformationRequest.class);
        verify(aiClient, times(3)).transformWiki(requests.capture());
        assertThat(requests.getValue().parsedMarkdown()).contains("3일 전");
        assertThat(requests.getValue().removedParsedMarkdown()).contains("5일 전");
        verify(aiClient, times(2)).parseSource(any());  // 되돌릴 때는 읽어 둔 본문을 다시 쓴다.
    }

    @Test
    @DisplayName("교체를 반영하는 사이 같은 파일이 따로 등록되면 교체를 실패로 남기고 지금 파일을 지킨다")
    void replacementLosesToConcurrentUpload() throws Exception {
        long id = processed("취업규칙.md", "연차 3일 전 신청");
        management.replaceFile(id, file("취업규칙_v2.md", "연차 5일 전 신청"));
        upload("새 취업규칙.md", "연차 5일 전 신청");

        AiJob job = runNext();

        assertThat(job.status()).isEqualTo(AiJobStatus.FAILED);
        assertThat(job.failureReason()).contains("같은 파일");
        assertThat(currentText(id)).isEqualTo("연차 3일 전 신청");
        assertThat(versionRows.count()).isZero();
    }

    @Test
    @DisplayName("같은 파일이 따로 등록돼 실패한 교체는 다시 시도해도 AI 작업 없이 같은 파일이 있다고 알린다")
    void retryOfReplacementLostToUploadIsRejectedFirst() throws Exception {
        long id = processed("취업규칙.md", "연차 3일 전 신청");
        management.replaceFile(id, file("취업규칙_v2.md", "연차 5일 전 신청"));
        long other = upload("새 취업규칙.md", "연차 5일 전 신청");
        assertThat(runNext().status()).isEqualTo(AiJobStatus.FAILED);
        long jobsBefore = jobs.count();

        assertThatThrownBy(() -> management.retry(id)).isInstanceOfSatisfying(BusinessException.class, error -> {
            assertDuplicate(error);
            assertThat(error.getMessage()).contains("취업규칙_v2.md", "새 취업규칙.md");
        });
        assertThat(jobs.count()).as("AI 작업을 만들지 않는다").isEqualTo(jobsBefore);

        management.delete(other);
        management.retry(id);
        assertThat(runNext().status()).as("겹치던 자료를 지우면 다시 시도할 수 있다").isEqualTo(AiJobStatus.COMPLETED);
        assertThat(currentText(id)).isEqualTo("연차 5일 전 신청");
    }

    @Test
    @DisplayName("지금 파일이나 같은 공간의 다른 자료와 내용이 같은 파일로는 교체할 수 없다")
    void rejectsReplacementWithExistingContent() throws Exception {
        long id = processed("취업규칙.md", "본문 가");
        upload("보안규정.md", "본문 나");

        assertThatThrownBy(() -> management.replaceFile(id, file("새이름.md", "본문 가")))
                .isInstanceOfSatisfying(BusinessException.class, DocumentVersionConcurrencyTest::assertDuplicate);
        assertThatThrownBy(() -> management.replaceFile(id, file("새이름.md", "본문 나")))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertDuplicate(error);
                    assertThat(error.getMessage()).contains("새이름.md", "보안규정.md");
                });
    }

    @Test
    @DisplayName("따로 올린 자료를 기존 자료의 새 버전으로 합치면 자료는 하나만 남는다")
    void mergesUploadIntoExistingDocument() throws Exception {
        long id = processed("취업규칙.md", "연차 3일 전 신청");
        upload("보안규정.md", "다른 자료");
        actAs(2);
        long uploaded = uploadUnclassified("취업규칙_최종(1).md", "연차 5일 전 신청");

        List<SimilarDocumentListResponse.Item> similar = versions.findSimilar(uploaded, null).items();
        assertThat(similar).singleElement().satisfies(item -> {
            assertThat(item.documentId()).isEqualTo(String.valueOf(id));
            assertThat(item.match()).isEqualTo("same_name");
        });

        versions.mergeAsNewVersion(id, uploaded, null);
        assertThat(documents.findById(uploaded)).isEmpty();
        runNext();

        assertThat(currentText(id)).isEqualTo("연차 5일 전 신청");
        assertThat(versionText(id, 1)).isEqualTo("연차 3일 전 신청");
        assertThat(documents.count()).isEqualTo(2);
        assertThat(storedFiles()).noneMatch(path -> path.contains("/sources/" + uploaded + "/"));
    }

    @Test
    @DisplayName("관리자가 합쳐도 새 버전을 올린 사람은 파일을 올린 사람이고, 그 사람의 내 자료에 남는다")
    void mergedVersionBelongsToUploader() throws Exception {
        long id = processed("취업규칙.md", "연차 3일 전 신청");
        actAs(2);
        long uploaded = upload("취업규칙_최종.md", "연차 5일 전 신청");
        actAs(1);

        versions.mergeAsNewVersion(id, uploaded, documents.findById(uploaded).orElseThrow().contentHash());
        runNext();

        assertThat(versions.findVersions(id).items()).extracting(item -> item.uploadedBy().name())
                .containsExactly("이관리", "김관리");
        assertThat(uploadedBy(1)).containsExactly(String.valueOf(id));
        assertThat(uploadedBy(2)).containsExactly(String.valueOf(id));
    }

    private List<String> uploadedBy(long memberId) {
        return management.findDocuments(1, 100, null, null, null, null, null, null, null, null, null, memberId, null)
                .items().stream().map(DocumentSummaryResponse::documentId).toList();
    }

    @Test
    @DisplayName("두 사람이 서로 반대로 합쳐도 멈추지 않고 한쪽만 된다")
    void oppositeMergesDoNotDeadlock() throws Exception {
        for (int round = 0; round < 10; round++) {
            long first = upload("안내.md", "본문 가 " + round);
            long second = upload("안내_최종.md", "본문 나 " + round);

            List<Object> results = together(List.of(
                    () -> versions.mergeAsNewVersion(first, second, null),
                    () -> versions.mergeAsNewVersion(second, first, null)));

            assertThat(results).filteredOn(BusinessException.class::isInstance).as("%d번째", round).singleElement()
                    .satisfies(error -> assertThat(((BusinessException) error).errorCode())
                            .isEqualTo(ErrorCode.NOT_FOUND));
            assertThat(documents.count()).isEqualTo(1);
            jdbc.execute("truncate table ai_job, document_version, document cascade");
        }
    }

    @Test
    @DisplayName("이미 위키에 반영한 자료는 다른 자료에 합칠 수 없다")
    void rejectsMergingProcessedDocument() throws Exception {
        long id = processed("취업규칙.md", "본문 가");
        long other = processed("취업규칙_최종.md", "본문 나");

        assertThatThrownBy(() -> versions.mergeAsNewVersion(id, other, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.INVALID_DOCUMENT_STATUS));
        assertThat(documents.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("지운 자료는 옛 버전과 함께 「지운 자료」에 남고, 완전히 지울 때 옛 버전의 기록과 파일도 함께 지운다")
    void deletingRemovesOldVersions() throws Exception {
        long id = processed("취업규칙.md", "본문 가");
        management.replaceFile(id, file("취업규칙_v2.md", "본문 나"));
        runNext();

        management.delete(id);
        runNext();
        assertThat(versionRows.count()).as("되살리면 옛 버전도 그대로 있다").isNotZero();
        deletedDocuments.erase(id);

        assertThat(documents.findById(id)).isEmpty();
        assertThat(versionRows.count()).isZero();
        // 교체 안내(.properties)는 정리 작업이 나중에 지운다.
        assertThat(storedFiles()).allMatch(path -> path.endsWith(".properties"));
    }

    @Test
    @DisplayName("공간을 지우면 그 자료의 옛 버전 기록도 함께 지운다")
    void deletingSpaceRemovesOldVersions() throws Exception {
        long kept = processed("취업규칙.md", "본문 가");
        management.replaceFile(kept, file("취업규칙_v2.md", "본문 나"));
        runNext();
        long inDepartment = upload(categoryOfD1, "D1", "인사 안내.md", "본문 다");
        management.replaceFile(inDepartment, file("인사 안내_v2.md", "본문 라"));
        runNext();
        assertThat(versionRows.count()).isEqualTo(2);

        spaces.delete(new AuthenticatedMember(1L, "kim@example.test", Role.SUPER_ADMIN), "D1");

        assertThat(documents.findAll()).extracting(Document::id).containsExactly(kept);
        assertThat(versionRows.findAll()).extracting(DocumentVersion::documentId).containsExactly(kept);
    }

    @Test
    @DisplayName("공간을 지우면 실패해 다시 시도를 기다리던 교체 파일도 지운다")
    void deletingSpaceRemovesFailedReplacement() throws Exception {
        long inDepartment = upload(categoryOfD1, "D1", "인사 안내.md", "본문 다");
        jobs.save(AiJob.waiting(1L, "D1", "D1/jobs/test", List.of(inDepartment)));
        runNext();
        when(aiClient.transformWiki(any())).thenThrow(new IllegalStateException("AI 서버 오류"));
        management.replaceFile(inDepartment, file("인사 안내_v2.md", "본문 라"));
        assertThat(runNext().status()).isEqualTo(AiJobStatus.FAILED);
        assertThat(storedFiles()).as("다시 시도를 기다리는 교체 파일").anyMatch(path -> path.contains("/versions/"));

        spaces.delete(new AuthenticatedMember(1L, "kim@example.test", Role.SUPER_ADMIN), "D1");

        assertThat(storedFiles()).noneMatch(path -> path.contains("/wiki/D1/"));
    }

    @Test
    @DisplayName("옛 자료의 내용 값을 채울 때 같은 파일이 여러 개면 먼저 올린 것만 채우고 지우지 않는다")
    void backfillKeepsExistingDuplicates() {
        long first = upload("취업규칙.md", "본문 가");
        long second = upload("취업규칙_최종.md", "본문 나");
        long third = upload("보안규정.md", "본문 다");
        jdbc.update("update document set content_hash = null");
        overwrite(second, "본문 가");

        assertThat(backfill.fillMissing()).isEqualTo(2);
        assertThat(documents.findById(first).orElseThrow().contentHash()).isNotNull();
        assertThat(documents.findById(second).orElseThrow().contentHash()).isNull();
        assertThat(documents.findById(third).orElseThrow().contentHash()).isNotNull();
        assertThat(backfill.fillMissing()).isZero();
        assertThat(documents.count()).isEqualTo(3);
    }

    private void actAs(long memberId) {
        when(currentMember.currentMember()).thenReturn(new CurrentMember(memberId));
    }

    private long upload(String name, String text) {
        return upload(categoryOfAll, "ALL", name, text);
    }

    /**
     * 문서 관리에서 하듯 공간을 정하지 않고 올린 뒤 공간을 정합니다. AI 작업은 아직 시작하지 않았다.
     * 공간을 정해 바로 올리면 AI 가 바로 읽기 시작해, 올린 채로 기다리는 자료를 만들 수 없다.
     */
    private long upload(long categoryId, String scopeKey, String name, String text) {
        long id = uploadUnclassified(name, text);
        management.update(id, new DocumentMetadataUpdateRequest(categoryId, scopeKey));
        return id;
    }

    private long uploadUnclassified(String name, String text) {
        return uploadedId(DocumentUploadRequest.of(List.of(file(name, text)), null, null));
    }

    private long uploadedId(DocumentUploadRequest request) {
        return Long.parseLong(uploads.upload(request).documentIds().getFirst());
    }

    private Object classify(long documentId) {
        return management.update(documentId, new DocumentMetadataUpdateRequest(categoryOfAll, "ALL"));
    }

    private long processed(String name, String text) throws Exception {
        long id = upload(name, text);
        jobs.save(AiJob.waiting(1L, "ALL", "ALL/jobs/test", List.of(id)));
        runNext();
        assertThat(documents.findById(id).orElseThrow().status()).isEqualTo(DocumentStatus.COMPLETED);
        return id;
    }

    /** 작업자처럼 대기열에서 하나를 집어 처리합니다. */
    private AiJob runNext() {
        AiJob claimed = queue.claimNext().orElseThrow();
        worker.parse(claimed);
        return jobs.findById(claimed.id()).orElseThrow();
    }

    /** 동시에 시작해서 각자의 결과나 예외를 모읍니다. */
    private List<Object> together(List<Callable<Object>> actions) throws Exception {
        CyclicBarrier start = new CyclicBarrier(actions.size());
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
                results.add(future.get(20, TimeUnit.SECONDS));
            } catch (ExecutionException exception) {
                results.add(exception.getCause());
            }
        }
        return results;
    }

    private static void assertDuplicate(BusinessException error) {
        assertThat(error.errorCode()).isEqualTo(ErrorCode.DUPLICATE_DOCUMENT);
    }

    private String currentText(long documentId) throws IOException {
        return management.downloadFile(documentId).resource().getContentAsString(StandardCharsets.UTF_8);
    }

    private String versionText(long documentId, int versionNo) throws IOException {
        return versions.downloadVersion(documentId, versionNo).resource().getContentAsString(StandardCharsets.UTF_8);
    }

    private void overwrite(long documentId, String text) {
        try {
            Files.writeString(root.resolve(documents.findById(documentId).orElseThrow().originalPath()), text);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** 저장소에 남아 있는 원본·본문 파일입니다. */
    private List<String> storedFiles() throws IOException {
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).map(Path::toString)
                    .filter(path -> path.contains("/sources/")).toList();
        }
    }

    private static MockMultipartFile file(String name, String text) {
        return new MockMultipartFile("file", name, "text/markdown", text.getBytes(StandardCharsets.UTF_8));
    }
}
