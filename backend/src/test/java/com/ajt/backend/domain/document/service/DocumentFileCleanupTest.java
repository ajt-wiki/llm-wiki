package com.ajt.backend.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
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
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.SourceParseRequest;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
import com.ajt.backend.global.ai.client.WikiTransformationResponse;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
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
    @Autowired private TransactionTemplate transaction;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private SpaceAccessPolicy scopePolicy;
    @MockitoBean private AiClient aiClient;
    @MockitoSpyBean private DocumentFileStorage fileStorage;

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
    @DisplayName("자료를 지운 뒤 파일 삭제가 실패해도, 원본·본문·옛 버전 파일을 나중에 지운다")
    void removesDeletedDocumentFilesLaterWhenDeletingFails() throws Exception {
        long id = processed("취업규칙 1");
        replace(id, "취업규칙 2");
        doThrow(new IOException("디스크 오류")).when(fileStorage).delete(anyString());

        management.delete(id);
        runNext();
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
