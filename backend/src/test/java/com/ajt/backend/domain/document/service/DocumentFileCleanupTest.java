package com.ajt.backend.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import com.ajt.backend.domain.document.api.DocumentUploadRequest;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.SpaceService;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.SourceParseRequest;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
import com.ajt.backend.global.ai.client.WikiTransformationResponse;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.Evidence;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.WikiChange;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.support.PostgresTestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.FileSystemUtils;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 지운 자료와 옛 버전의 파일이 결국 지워지고, DB 가 아직 가리키는 파일은 지워지지 않는지 실제 PostgreSQL 로 확인합니다.
 *
 * <p>정리 작업은 한 시간을 기다렸다가 돈다. 시험에서는 정리 목록의 시각을 두 시간 앞으로 돌린 뒤 바로 부른다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Timeout(60)
@DisplayName("지운 자료의 파일 정리")
class DocumentFileCleanupTest {

    private static final AuthenticatedMember SUPER_ADMIN =
            new AuthenticatedMember(1L, "kim@example.test", Role.SUPER_ADMIN);

    private static Path root;

    @Autowired private DocumentUploadService uploads;
    @Autowired private DocumentManagementService management;
    @Autowired private DeletedDocumentService deletedDocuments;
    @Autowired private DocumentVersionService versions;
    @Autowired private VersionRetentionService retention;
    @Autowired private VersionFileCleanup versionCleanup;
    @Autowired private PublicationFileCleanup fileCleanup;
    @Autowired private DocumentEraser eraser;
    @Autowired private AiJobQueue queue;
    @Autowired private DocumentParseWorker worker;
    @Autowired private AiJobRepository jobs;
    @Autowired private DocumentRepository documents;
    @Autowired private DocumentCategoryRepository categories;
    @Autowired private WikiScopeRepository scopes;
    @Autowired private WikiRepository wikis;
    @Autowired private WikiCategoryRepository wikiCategories;
    @Autowired private SpaceService spaces;
    @Autowired private TransactionTemplate transaction;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private SpaceAccessPolicy scopePolicy;
    @MockitoBean private AiClient aiClient;
    @MockitoSpyBean private DocumentFileStorage fileStorage;
    @MockitoSpyBean private DocumentDuplicates duplicates;
    @MockitoSpyBean private WikiFileStorage wikiFiles;

    private long categoryOfAll;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            root = Files.createTempDirectory("ajt-file-cleanup-test");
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
                truncate table activity_log, version_retention, wiki_chat_message, wiki_search_chunk, wiki,
                    wiki_category, ai_job, document_version, document, document_category, wiki_scope, member,
                    department restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('인사부')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'kim@example.test', '김관리', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE')
                """);
        scopes.save(WikiScope.all());
        categoryOfAll = categories.save(DocumentCategory.create("ALL", "규정", null)).id();
        when(currentMember.currentMember()).thenReturn(new CurrentMember(1L));
        when(scopePolicy.resolve(anyLong())).thenReturn(TestSpaces.superAdmin());
        when(aiClient.parseSource(any())).thenAnswer(invocation -> {
            SourceParseRequest request = invocation.getArgument(0);
            return new SourceParseResponse("parse", SourceType.WIKI, request.sourceId(),
                    "# " + request.file().getContentAsString(StandardCharsets.UTF_8), List.of());
        });
        when(aiClient.transformWiki(any())).thenReturn(
                new WikiTransformationResponse("반영했습니다", List.of(), List.of(), List.of(), List.of()));
    }

    @Test
    @DisplayName("지운 자료를 30일 뒤 지울 때 파일 삭제가 실패해도, 원본·본문·옛 버전 파일을 나중에 지운다")
    void removesDeletedDocumentFilesLaterWhenDeletingFails() throws Exception {
        long id = processed("취업규칙 1");
        replace(id, "취업규칙 2");
        doThrow(new IOException("디스크 오류")).when(fileStorage).delete(anyString());

        management.delete(id);
        runNext();
        cleanUpAsIfAnHourPassed();
        assertThat(storedFiles()).as("「지운 자료」에 있는 동안은 파일을 지우지 않는다").isNotEmpty();
        jdbc.update("update document set deleted_at = deleted_at - interval '31 days' where document_id = ?", id);
        deletedDocuments.purgeExpired();
        assertThat(documents.findById(id)).isEmpty();
        assertThat(storedFiles()).as("지금은 지우지 못했다").isNotEmpty();

        cleanUpAsIfAnHourPassed();

        assertThat(storedFiles()).isEmpty();
    }

    @Test
    @DisplayName("보관 설정으로 옛 버전 파일을 지우다 실패해도 나중에 지우고, 남길 버전은 건드리지 않는다")
    void removesExpiredVersionFilesLaterWhenDeletingFails() throws Exception {
        long id = processed("취업규칙 1");
        replace(id, "취업규칙 2");
        replace(id, "취업규칙 3");
        jdbc.update("update document_version set replaced_at = (now() at time zone 'UTC') - interval '31 days'");
        retention.change(SUPER_ADMIN, 1);
        doThrow(new IOException("디스크 오류")).when(fileStorage).delete(anyString());

        assertThat(versionCleanup.cleanUp()).isEqualTo(1);
        List<String> firstVersionFiles = List.of(
                root.resolve("wiki/ALL/sources/" + id + "/original.md").toString(),
                root.resolve("wiki/ALL/sources/" + id + "/parsed.md").toString());
        assertThat(storedFiles()).as("지금은 지우지 못했다").containsAll(firstVersionFiles);

        cleanUpAsIfAnHourPassed();

        assertThat(storedFiles()).doesNotContainAnyElementsOf(firstVersionFiles);
        assertThat(text(versions.downloadVersion(id, 2))).isEqualTo("취업규칙 2");
        assertThat(text(management.downloadFile(id))).isEqualTo("취업규칙 3");
    }

    @Test
    @DisplayName("자료를 지우던 일이 롤백되면 그 파일은 정리하지 않는다")
    void keepsFilesWhenDeletionRollsBack() throws Exception {
        long id = processed("취업규칙 1");
        replace(id, "취업규칙 2");

        transaction.executeWithoutResult(status -> {
            eraser.erase(documents.findById(id).orElseThrow());
            status.setRollbackOnly();
        });
        cleanUpAsIfAnHourPassed();

        assertThat(text(management.downloadFile(id))).isEqualTo("취업규칙 2");
        assertThat(text(versions.downloadVersion(id, 1))).isEqualTo("취업규칙 1");
    }

    @Test
    @DisplayName("실패해 다시 시도를 기다리는 교체 파일은, 그것을 버리려던 일이 롤백되면 정리하지 않는다")
    void keepsFailedReplacementWaitingForRetry() throws Exception {
        long id = processed("취업규칙 1");
        when(aiClient.transformWiki(any()))
                .thenThrow(new IllegalStateException("AI 서버 오류"))
                .thenReturn(new WikiTransformationResponse("반영했습니다", List.of(), List.of(), List.of(), List.of()));
        management.replaceFile(id, file("취업규칙.md", "취업규칙 2"));
        worker.parse(queue.claimNext().orElseThrow());

        transaction.executeWithoutResult(status -> {
            management.delete(id);
            status.setRollbackOnly();
        });
        cleanUpAsIfAnHourPassed();

        management.retry(id);
        runNext();
        assertThat(text(management.downloadFile(id))).isEqualTo("취업규칙 2");
    }

    @Test
    @DisplayName("교체를 반영한 직후 서버가 꺼져도, 바뀌기 전 위키 파일과 교체 안내를 나중에 지운다")
    void removesReplacedFilesLaterWhenServerStopsRightAfterPublishing() throws Exception {
        long id = processed("연차 3일 전 신청");
        Wiki wiki = wikiCiting(id);
        String oldWikiPath = wiki.wikiPath();
        when(aiClient.transformWiki(any())).thenReturn(new WikiTransformationResponse("연차 개정", List.of(),
                List.of(new WikiChange("update", wiki.id().toString(), null, null, null, "# 연차 규정\n5일 전 신청",
                        List.of(new Evidence(String.valueOf(id), "1", "연차", "5일 전 신청")))),
                List.of(), List.of()));
        management.replaceFile(id, file("취업규칙.md", "연차 5일 전 신청"));

        stopServerRightAfterCommittingReplacement();
        AiJob claimed = queue.claimNext().orElseThrow();
        catchThrowable(() -> worker.parse(claimed));
        assertThat(text(management.downloadFile(id))).as("반영은 커밋됐다").isEqualTo("연차 5일 전 신청");
        assertThat(wikis.findById(wiki.id()).orElseThrow().wikiPath()).isNotEqualTo(oldWikiPath);

        cleanUpAsIfAnHourPassed();

        assertThat(root.resolve(oldWikiPath)).doesNotExist();
        assertThat(storedFiles()).noneMatch(path -> path.endsWith(".properties"));
    }

    @Test
    @DisplayName("공간을 지운 뒤 위키 파일 삭제가 실패해도 위키 본문과 목차를 나중에 지운다")
    void removesDeletedSpaceWikiFilesLaterWhenDeletingFails() throws Exception {
        scopes.save(TestSpaces.space(1L));
        WikiCategory category = wikiCategories.save(WikiCategory.create("D1", "인사 규정", null));
        Wiki wiki = Wiki.create("D1", category.id(), "연차 신청 안내");
        wiki.assignStoragePath("wiki/D1/pages/leave.md");
        wiki.changeContentHash("0".repeat(64));
        wikiFiles.storeWikiMarkdown(wiki.wikiPath(), "# 연차 규정");
        wikis.save(wiki);
        wikiFiles.storeIndex("D1", "# 목차");
        doThrow(new IOException("디스크 오류")).when(wikiFiles).deleteWikiMarkdown(anyString());

        spaces.delete(SUPER_ADMIN, "D1");
        assertThat(root.resolve("wiki/D1/pages/leave.md")).as("지금은 지우지 못했다").exists();

        cleanUpAsIfAnHourPassed();

        assertThat(root.resolve("wiki/D1/pages/leave.md")).doesNotExist();
        assertThat(root.resolve("wiki/D1/index.md")).doesNotExist();
    }

    /**
     * 교체를 반영하는 트랜잭션이 커밋된 직후 서버가 꺼진 것처럼 만듭니다. 커밋 뒤에 하기로 한 일은 하나도 하지 않는다.
     */
    private void stopServerRightAfterCommittingReplacement() {
        doAnswer(invocation -> {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public int getOrder() {
                    return Ordered.HIGHEST_PRECEDENCE;
                }

                @Override public void afterCommit() {
                    throw new IllegalStateException("서버가 꺼졌습니다");
                }
            });
            return invocation.callRealMethod();
        }).when(duplicates).saveAndFlush(any());
    }

    private Wiki wikiCiting(long documentId) throws IOException {
        WikiCategory category = wikiCategories.save(WikiCategory.create("ALL", "인사 규정", null));
        Wiki wiki = Wiki.create("ALL", category.id(), "연차 신청 안내");
        wiki.assignStoragePath("wiki/ALL/pages/leave.md");
        wiki.changeContentHash("0".repeat(64));
        wiki.addDocumentRefs(List.of(documentId));
        wikiFiles.storeWikiMarkdown(wiki.wikiPath(), "# 연차 규정\n3일 전 신청");
        return wikis.save(wiki);
    }

    private long processed(String text) throws Exception {
        long id = Long.parseLong(uploads.upload(DocumentUploadRequest.of(
                List.of(file("취업규칙.md", text)), categoryOfAll, "ALL")).documentIds().getFirst());
        jobs.save(AiJob.waiting(1L, "ALL", "ALL/jobs/test", List.of(id)));
        runNext();
        return id;
    }

    private void replace(long documentId, String text) throws Exception {
        management.replaceFile(documentId, file("취업규칙.md", text));
        runNext();
    }

    private void runNext() {
        AiJob claimed = queue.claimNext().orElseThrow();
        worker.parse(claimed);
        assertThat(jobs.findById(claimed.id()).orElseThrow().failureReason()).isNull();
    }

    /** 정리 목록을 한 시간 넘게 묵힌 것처럼 만든 뒤 정리 작업을 돌립니다. */
    private void cleanUpAsIfAnHourPassed() throws IOException {
        Path queued = root.resolve(".retired-publications");
        if (Files.isDirectory(queued)) {
            try (var entries = Files.list(queued)) {
                for (Path entry : entries.toList()) {
                    Files.setLastModifiedTime(entry, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
                }
            }
        }
        fileCleanup.cleanupRetiredFiles();
    }

    private List<String> storedFiles() throws IOException {
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).map(Path::toString)
                    .filter(path -> path.contains("/sources/")).toList();
        }
    }

    private static String text(DocumentFileDownload download) throws IOException {
        return download.resource().getContentAsString(StandardCharsets.UTF_8);
    }

    private static MockMultipartFile file(String name, String text) {
        return new MockMultipartFile("file", name, "text/markdown", text.getBytes(StandardCharsets.UTF_8));
    }
}
