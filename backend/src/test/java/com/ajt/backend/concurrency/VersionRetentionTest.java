package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.document.api.DocumentUploadRequest;
import com.ajt.backend.domain.document.api.DocumentVersionListResponse;
import com.ajt.backend.domain.document.api.VersionFilesSummary;
import com.ajt.backend.domain.document.api.VersionRetentionResponse;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.service.AiJobQueue;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.document.service.DocumentManagementService;
import com.ajt.backend.domain.document.service.DocumentParseWorker;
import com.ajt.backend.domain.document.service.DocumentUploadService;
import com.ajt.backend.domain.document.service.DocumentVersionService;
import com.ajt.backend.domain.document.service.VersionFileCleanup;
import com.ajt.backend.domain.document.service.VersionRetentionService;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.SpaceService;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.SourceParseRequest;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.FileSystemUtils;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 정한 개수를 넘고 오래된 옛 파일만 지우는지, 그사이 다른 일이 겹쳐도 안전한지 실제 PostgreSQL 로 확인합니다. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Timeout(60)
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("옛 버전 보관")
class VersionRetentionTest {

    private static final AuthenticatedMember SUPER_ADMIN =
            new AuthenticatedMember(1L, "kim@example.test", Role.SUPER_ADMIN);
    private static final Duration OLD = Duration.ofDays(31);

    private static Path root;

    @Autowired private DocumentUploadService uploads;
    @Autowired private DocumentManagementService management;
    @Autowired private DocumentVersionService versions;
    @Autowired private VersionRetentionService retention;
    @Autowired private VersionFileCleanup cleanup;
    @Autowired private AiJobQueue queue;
    @Autowired private DocumentParseWorker worker;
    @Autowired private AiJobRepository jobs;
    @Autowired private DocumentRepository documents;
    @Autowired private DocumentCategoryRepository categories;
    @Autowired private WikiScopeRepository scopes;
    @Autowired private SpaceService spaces;
    @Autowired private TransactionTemplate transaction;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private SpaceAccessPolicy scopePolicy;
    @MockitoBean private AiClient aiClient;
    @MockitoSpyBean private DocumentFileStorage fileStorage;
    @MockitoSpyBean private ActivityLogService activityLog;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private long categoryOfAll;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            root = Files.createTempDirectory("ajt-retention-test");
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
                values (1, 'kim@example.test', '김관리', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE'),
                       (1, 'lee@example.test', '이사원', 'x', 'MEMBER', 'APPROVED', 'ACTIVE')
                """);
        scopes.save(WikiScope.all());
        categoryOfAll = categories.save(DocumentCategory.create("ALL", "규정", null)).id();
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
    @DisplayName("남길 개수를 정하지 않으면 아무리 오래돼도 지우지 않는다")
    void keepsEverythingByDefault() throws Exception {
        long id = documentWithOldVersions("취업규칙", 3);
        replacedAgo(id, 1, Duration.ofDays(1000));

        assertThat(retention.find(SUPER_ADMIN).keepCount()).isNull();
        assertThat(cleanup.cleanUp()).isZero();
        assertThat(versionText(id, 1)).isEqualTo("취업규칙 1");
    }

    @Test
    @DisplayName("정한 개수를 넘는 오래된 파일만 지우고, 누가 언제 올렸는지는 남긴다")
    void removesOnlyFilesBeyondKeepCount() throws Exception {
        actAs(2);
        long id = processed("취업규칙 1");
        actAs(1);
        for (int version = 2; version <= 5; version++) {
            replace(id, "취업규칙 " + version);
        }
        allReplacedAgo(OLD);
        int filesBefore = storedFiles().size();

        retention.change(SUPER_ADMIN, 2);
        assertThat(cleanup.cleanUp()).isEqualTo(2);

        List<DocumentVersionListResponse.Item> items = versions.findVersions(id).items();
        assertThat(items).extracting(DocumentVersionListResponse.Item::versionNo).containsExactly(5, 4, 3, 2, 1);
        assertThat(items).extracting(DocumentVersionListResponse.Item::fileRemoved)
                .containsExactly(false, false, false, true, true);
        assertThat(items).extracting(item -> item.uploadedBy().name())
                .containsExactly("김관리", "김관리", "김관리", "김관리", "이사원");
        assertThat(items.getLast().downloadUrl()).isNull();
        assertThat(versionText(id, 3)).isEqualTo("취업규칙 3");
        assertThat(versionText(id, 4)).isEqualTo("취업규칙 4");
        assertThat(storedFiles()).as("원본과 읽어 둔 본문을 함께 지운다").hasSize(filesBefore - 4);
        assertThat(cleanup.cleanUp()).as("두 번째에는 지울 것이 없다").isZero();
    }

    @Test
    @DisplayName("저장한 뒤의 정리는 저장하기 전에 보여 준 것보다 더 지우지 않는다")
    void cleanupAfterSavingRemovesNoMoreThanPreview() throws Exception {
        long id = documentWithOldVersions("취업규칙", 3);
        allReplacedAgo(Duration.ZERO);
        replacedAgo(id, 1, OLD);
        // 남길 개수를 넘었지만 미리 볼 때는 아직 30일이 안 됐다가, 저장한 직후 30일을 넘기는 버전
        replacedAt(id, 2, Instant.now().minus(Duration.ofDays(30)).plusMillis(300));

        VersionFilesSummary preview = retention.preview(SUPER_ADMIN, 1);
        assertThat(preview.count()).isEqualTo(1);
        retention.change(SUPER_ADMIN, 1);
        Thread.sleep(1000);

        assertThat(cleanup.cleanUp()).as("보여 준 만큼만 지운다").isEqualTo(preview.count());
        assertThat(versions.findVersions(id).items()).extracting(DocumentVersionListResponse.Item::fileRemoved)
                .containsExactly(false, false, false, true);
    }

    @Test
    @DisplayName("받으려는 사이 그 버전이 정리되면, 파일이 없다고 하지 않고 보관 기간이 지나 정리됐다고 알린다")
    void downloadRacingCleanupSaysVersionWasCleaned() throws Exception {
        long id = documentWithOldVersions("취업규칙", 2);
        allReplacedAgo(OLD);
        retention.change(SUPER_ADMIN, 1);
        // 버전을 찾은 뒤 파일을 열기 직전에 정리가 끝난다.
        doAnswer(invocation -> {
            assertThat(threads.submit(cleanup::cleanUp).get(10, TimeUnit.SECONDS)).isEqualTo(1);
            return invocation.callRealMethod();
        }).when(fileStorage).load(anyString());

        assertThatThrownBy(() -> versions.downloadVersion(id, 1))
                .isInstanceOfSatisfying(BusinessException.class, VersionRetentionTest::assertRemoved);
    }

    @Test
    @DisplayName("정리된 버전은 받을 수도 되돌릴 수도 없다고 알려 준다")
    void removedVersionIsGone() throws Exception {
        long id = documentWithOldVersions("취업규칙", 2);
        allReplacedAgo(OLD);
        retention.change(SUPER_ADMIN, 1);
        cleanup.cleanUp();

        assertThatThrownBy(() -> versions.downloadVersion(id, 1))
                .isInstanceOfSatisfying(BusinessException.class, VersionRetentionTest::assertRemoved);
        assertThatThrownBy(() -> versions.restore(id, 1))
                .isInstanceOfSatisfying(BusinessException.class, VersionRetentionTest::assertRemoved);
    }

    @Test
    @DisplayName("바뀐 지 30일이 안 된 파일은 개수를 넘어도 남긴다")
    void keepsRecentlyReplacedFiles() throws Exception {
        long id = documentWithOldVersions("취업규칙", 3);
        // 30일은 날짜로 센다. 오늘 0시(회사 시간)에서 30일 전보다 먼저 바뀐 파일만 지운다.
        replacedAgo(id, 1, OLD);
        replacedAgo(id, 2, Duration.ofDays(30).minusHours(1));
        replacedAgo(id, 3, Duration.ZERO);
        retention.change(SUPER_ADMIN, 1);

        assertThat(cleanup.cleanUp()).isEqualTo(1);
        assertThat(versionText(id, 2)).isEqualTo("취업규칙 2");
    }

    @Test
    @DisplayName("모든 버전 보관을 켠 자료는 건드리지 않는다")
    void keepsDocumentsMarkedToKeepAll() throws Exception {
        long contract = documentWithOldVersions("계약서", 3);
        long notice = documentWithOldVersions("안내문", 3);
        allReplacedAgo(OLD);
        retention.change(SUPER_ADMIN, 1);

        versions.changeKeepAll(contract, true);
        assertThat(versions.findVersions(contract).keepAllVersions()).isTrue();
        assertThat(versions.findVersions(contract).keepCount()).isEqualTo(1);
        assertThat(cleanup.cleanUp()).isEqualTo(2);
        assertThat(versionText(contract, 1)).isEqualTo("계약서 1");
        assertThatThrownBy(() -> versions.downloadVersion(notice, 1)).isInstanceOf(BusinessException.class);

        versions.changeKeepAll(contract, false);
        assertThat(cleanup.cleanUp()).isEqualTo(2);
    }

    @Test
    @DisplayName("저장하기 전에 보여 준 개수와 용량만큼 지운다")
    void previewMatchesWhatIsRemoved() throws Exception {
        documentWithOldVersions("취업규칙", 4);
        versions.changeKeepAll(documentWithOldVersions("계약서", 4), true);
        long notice = documentWithOldVersions("공지", 4);
        allReplacedAgo(OLD);
        replacedAgo(notice, 1, Duration.ZERO);
        VersionFilesSummary before = retention.find(SUPER_ADMIN).stored();
        assertThat(before.count()).isEqualTo(12);

        VersionFilesSummary preview = retention.preview(SUPER_ADMIN, 2);
        assertThat(preview.count()).isEqualTo(3);
        assertThat(preview.bytes()).isEqualTo(bytes("취업규칙 1") + bytes("취업규칙 2") + bytes("공지 2"));
        assertThat(retention.find(SUPER_ADMIN).stored()).as("미리보기는 아무것도 바꾸지 않는다").isEqualTo(before);

        retention.change(SUPER_ADMIN, 2);
        assertThat(cleanup.cleanUp()).isEqualTo(3);
        VersionFilesSummary after = retention.find(SUPER_ADMIN).stored();
        assertThat(after.count()).isEqualTo(before.count() - preview.count());
        assertThat(after.bytes()).isEqualTo(before.bytes() - preview.bytes());
    }

    @Test
    @DisplayName("보관 설정은 최고관리자만 보고 바꾸고, 자료별 예외는 그 공간의 관리자만 바꾼다")
    void onlyResponsiblePeopleMayChange() throws Exception {
        long id = documentWithOldVersions("취업규칙", 1);
        when(scopePolicy.resolve(anyLong())).thenReturn(TestSpaces.managerOf("D1"));

        assertThatThrownBy(() -> retention.find(SUPER_ADMIN)).isInstanceOfSatisfying(
                BusinessException.class, error -> assertCode(error, ErrorCode.ADMIN_PERMISSION_REQUIRED));
        assertThatThrownBy(() -> retention.preview(SUPER_ADMIN, 1)).isInstanceOfSatisfying(
                BusinessException.class, error -> assertCode(error, ErrorCode.ADMIN_PERMISSION_REQUIRED));
        assertThatThrownBy(() -> retention.change(SUPER_ADMIN, 1)).isInstanceOfSatisfying(
                BusinessException.class, error -> assertCode(error, ErrorCode.ADMIN_PERMISSION_REQUIRED));
        assertThatThrownBy(() -> versions.changeKeepAll(id, true)).isInstanceOfSatisfying(
                BusinessException.class, error -> assertCode(error, ErrorCode.FORBIDDEN));
        assertThat(versions.findVersions(id).keepAllVersions()).isFalse();
    }

    @Test
    @DisplayName("남길 개수는 1개에서 100개까지만 받는다")
    void rejectsKeepCountOutOfRange() {
        for (int keepCount : new int[] {-1, 0, 101}) {
            assertThatThrownBy(() -> retention.change(SUPER_ADMIN, keepCount)).isInstanceOfSatisfying(
                    BusinessException.class, error -> assertCode(error, ErrorCode.INVALID_REQUEST));
            assertThatThrownBy(() -> retention.preview(SUPER_ADMIN, keepCount)).isInstanceOfSatisfying(
                    BusinessException.class, error -> assertCode(error, ErrorCode.INVALID_REQUEST));
        }
        assertThat(retention.change(SUPER_ADMIN, 100).keepCount()).isEqualTo(100);
    }

    @Test
    @DisplayName("설정을 바꾼 일과 자동으로 지운 일이 활동 기록에 남는다")
    void recordsChangesAndCleanup() throws Exception {
        long id = documentWithOldVersions("취업규칙", 3);
        allReplacedAgo(OLD);

        VersionRetentionResponse changed = retention.change(SUPER_ADMIN, 1);
        assertThat(changed.updatedByName()).isEqualTo("김관리");
        retention.change(SUPER_ADMIN, 1);  // 바뀐 것이 없으면 기록도 없다.
        versions.changeKeepAll(id, true);
        versions.changeKeepAll(id, false);
        cleanup.cleanUp();
        retention.change(SUPER_ADMIN, null);

        // 옛 버전을 만들며 파일을 바꾼 기록은 다른 시험이 본다.
        assertThat(jdbc.queryForList("select action || ' | ' || coalesce(scope_key, '-') || ' | ' || target || ' | '"
                + " || detail from activity_log where action <> 'DOCUMENT_REPLACED' order by activity_log_id",
                String.class)).containsExactly(
                "VERSION_RETENTION_CHANGED | - | 옛 버전 보관 | 모두 보관 → 최근 1개만 남기기",
                "DOCUMENT_RETENTION_CHANGED | ALL | 취업규칙.md | 모든 버전 보관 켬",
                "DOCUMENT_RETENTION_CHANGED | ALL | 취업규칙.md | 모든 버전 보관 끔",
                "DOCUMENT_VERSIONS_CLEANED | ALL | 취업규칙.md | 자동 정리: 1~2번째 버전의 파일 2개를 지움",
                "VERSION_RETENTION_CHANGED | - | 옛 버전 보관 | 최근 1개만 남기기 → 모두 보관");
    }

    @Test
    @DisplayName("위키에 반영된 자료를 새 파일로 바꾸거나 옛 버전으로 되돌린 일이 활동 기록에 남는다")
    void recordsReplacementsAndRestores() throws Exception {
        long id = processed("취업규칙 1");
        replace(id, "취업규칙 2");
        management.replaceFile(id, file("취업규칙_개정.md", "취업규칙 3"));
        runNext();
        versions.restore(id, 1);
        runNext();

        assertThat(jdbc.queryForList("select action || ' | ' || scope_key || ' | ' || target || ' | ' || detail"
                + " from activity_log order by activity_log_id", String.class)).containsExactly(
                "DOCUMENT_REPLACED | ALL | 취업규칙.md | 1번째 → 2번째 버전",
                "DOCUMENT_REPLACED | ALL | 취업규칙.md | 2번째 → 3번째 버전, 새 이름: 취업규칙_개정.md",
                "DOCUMENT_RESTORED | ALL | 취업규칙_개정.md | 1번째 버전으로 되돌림 (3번째 → 4번째 버전)");
    }

    @Test
    @DisplayName("AI 반영이 실패해 파일이 그대로면 바꾼 기록도 남지 않는다")
    void failedReplacementLeavesNoRecord() throws Exception {
        long id = processed("취업규칙 1");
        when(aiClient.transformWiki(any())).thenThrow(new IllegalStateException("AI 서버 오류"));

        management.replaceFile(id, file("취업규칙.md", "취업규칙 2"));
        worker.parse(queue.claimNext().orElseThrow());

        assertThat(documents.findById(id).orElseThrow().versionNo()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from activity_log", Integer.class)).isZero();
    }

    @Test
    @DisplayName("따로 올린 자료를 합친 일은 합친 기록 하나만 남는다")
    void mergeLeavesOnlyMergeRecord() throws Exception {
        long id = processed("취업규칙 1");
        // 문서 관리에서 하듯 공간을 정하지 않고 올렸다. 공간을 정해 올리면 AI 가 바로 읽어 합칠 수 없다.
        long uploaded = Long.parseLong(uploads.upload(DocumentUploadRequest.of(
                List.of(file("취업규칙_최종.md", "취업규칙 2")), null, null)).documentIds().getFirst());

        versions.mergeAsNewVersion(id, uploaded, null);
        runNext();

        assertThat(documents.findById(id).orElseThrow().versionNo()).isEqualTo(2);
        assertThat(jdbc.queryForList("select action from activity_log", String.class))
                .containsExactly("DOCUMENT_MERGED");
    }

    @Test
    @DisplayName("처음 정하는 남길 개수를 두 사람이 함께 저장해도 둘 다 저장되고 나중에 저장한 값이 남는다")
    void concurrentFirstSavesBothSucceed() throws Exception {
        for (int round = 0; round < 10; round++) {
            jdbc.execute("truncate table version_retention, activity_log");

            List<Object> results = together(() -> retention.change(SUPER_ADMIN, 3), () -> retention.change(SUPER_ADMIN, 5));

            assertThat(results).as("%d번째", round).allMatch(VersionRetentionResponse.class::isInstance);
            int last = retention.find(SUPER_ADMIN).keepCount();
            int first = last == 3 ? 5 : 3;
            assertThat(jdbc.queryForList("select detail from activity_log order by activity_log_id", String.class))
                    .as("%d번째: 하나씩 차례로 바꾼다", round)
                    .containsExactly(
                            "모두 보관 → 최근 %d개만 남기기".formatted(first),
                            "최근 %d개만 남기기 → 최근 %d개만 남기기".formatted(first, last));
        }
    }

    @Test
    @DisplayName("처음 저장하는 사이 다른 사람이 먼저 저장을 마쳤으면, 그 값에서 바꾼 것으로 기록한다")
    void firstSaveNoticesValueSavedMeanwhile() throws Exception {
        AtomicBoolean interrupted = new AtomicBoolean();
        // 기록은 트랜잭션 안에서만 부를 수 있어, 바꿔치기도 트랜잭션 안에서 한다.
        transaction.executeWithoutResult(status -> doAnswer(invocation -> {
            // 행이 없는 것을 본 뒤, 새로 만들기 전이다.
            if (interrupted.compareAndSet(false, true)) {
                threads.submit(() -> retention.change(SUPER_ADMIN, 5)).get(10, TimeUnit.SECONDS);
            }
            return invocation.callRealMethod();
        }).when(activityLog).record(anyLong(), any(), any(), any(), any()));

        retention.change(SUPER_ADMIN, 3);

        assertThat(retention.find(SUPER_ADMIN).keepCount()).isEqualTo(3);
        assertThat(jdbc.queryForList("select detail from activity_log order by activity_log_id", String.class))
                .containsExactly("모두 보관 → 최근 5개만 남기기", "최근 5개만 남기기 → 최근 3개만 남기기");
    }

    @Test
    @DisplayName("모두 보관으로 바꾼 뒤에는 돌고 있던 정리도 더 지우지 않는다")
    void changingBackStopsRunningCleanup() throws Exception {
        documentWithOldVersions("가", 2);
        long blocked = documentWithOldVersions("나", 2);
        documentWithOldVersions("다", 2);
        allReplacedAgo(OLD);
        retention.change(SUPER_ADMIN, 1);

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> holder = threads.submit(() -> transaction.executeWithoutResult(status -> {
            documents.findByIdForUpdate(blocked);
            locked.countDown();
            await(release);
        }));
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
        Future<Integer> cleaning = threads.submit(cleanup::cleanUp);
        while (removedFiles() < 1) {
            Thread.sleep(20);
        }
        Thread.sleep(200);  // 두 번째 자료의 잠금을 기다리기 시작할 시간

        Future<Integer> removedWhenChanged = threads.submit(() -> {
            retention.change(SUPER_ADMIN, null);
            return removedFiles();
        });
        try {
            removedWhenChanged.get(1, TimeUnit.SECONDS);
        } catch (TimeoutException waiting) {
            // 지우는 중인 자료가 끝나기를 기다리는 것이 맞다.
        }
        release.countDown();
        holder.get(10, TimeUnit.SECONDS);
        cleaning.get(10, TimeUnit.SECONDS);

        assertThat(removedFiles()).as("바꾸기가 끝난 뒤로는 하나도 더 지우지 않는다")
                .isEqualTo(removedWhenChanged.get(10, TimeUnit.SECONDS));
    }

    @Test
    @DisplayName("되돌리려고 파일을 복사하는 동안에는 그 파일을 지우지 않는다")
    void cleanupWaitsForRestoreToCopyFile() throws Exception {
        long id = documentWithOldVersions("취업규칙", 2);
        allReplacedAgo(OLD);
        retention.change(SUPER_ADMIN, 1);
        CountDownLatch copying = new CountDownLatch(1);
        CountDownLatch cleaned = new CountDownLatch(1);
        doAnswer(invocation -> {
            copying.countDown();
            // 정리가 기다리지 않는다면 이 사이에 파일이 사라진다.
            cleaned.await(1, TimeUnit.SECONDS);
            return invocation.callRealMethod();
        }).when(fileStorage).copyAsReplacement(any(), anyLong(), any());

        Future<?> restoring = threads.submit(() -> versions.restore(id, 1));
        assertThat(copying.await(10, TimeUnit.SECONDS)).isTrue();
        Future<Integer> cleaning = threads.submit(() -> {
            int removed = cleanup.cleanUp();
            cleaned.countDown();
            return removed;
        });

        restoring.get(10, TimeUnit.SECONDS);
        assertThat(cleaning.get(10, TimeUnit.SECONDS)).isEqualTo(1);
        runNext();
        assertThat(management.downloadFile(id).resource().getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo("취업규칙 1");
    }

    @Test
    @DisplayName("정리와 되돌리기가 겹쳐도 되돌렸으면 그 내용이 있고, 아니면 정리됐다고 알린다")
    void cleanupAndRestoreDoNotBreakEachOther() throws Exception {
        retention.change(SUPER_ADMIN, 1);
        for (int round = 0; round < 10; round++) {
            String name = "안내" + round;
            long id = documentWithOldVersions(name, 2);
            allReplacedAgo(OLD);

            List<Object> results = together(() -> versions.restore(id, 1), cleanup::cleanUp);

            assertThat(results.get(1)).as("%d번째", round).isEqualTo(1);
            if (results.get(0) instanceof BusinessException error) {
                assertRemoved(error);
            } else {
                assertThat(results.get(0)).isNotInstanceOf(Throwable.class);
                runNext();
                assertThat(management.downloadFile(id).resource().getContentAsString(StandardCharsets.UTF_8))
                        .isEqualTo(name + " 1");
            }
            jdbc.execute("truncate table ai_job, document_version, document cascade");
        }
    }

    @Test
    @DisplayName("정리하는 사이 공간을 지워도 서로 기다리다 멈추지 않는다")
    void cleanupAndSpaceDeletionDoNotDeadlock(CapturedOutput output) throws Exception {
        retention.change(SUPER_ADMIN, 1);
        for (int round = 0; round < 5; round++) {
            scopes.save(TestSpaces.space(1L));
            long category = categories.save(DocumentCategory.create("D1", "규정", null)).id();
            for (int i = 0; i < 4; i++) {
                documentWithOldVersions("D1", category, "자료%d-%d".formatted(round, i), 3);
            }
            allReplacedAgo(OLD);

            List<Object> results = together(() -> {
                spaces.delete(SUPER_ADMIN, "D1");
                return "지움";
            }, cleanup::cleanUp);

            assertThat(results).as("%d번째", round).noneMatch(Throwable.class::isInstance);
            // 정리는 한 자료가 실패해도 넘어가므로, 교착으로 실패한 것은 로그에만 남는다.
            assertThat(output.getAll()).as("%d번째", round).doesNotContain("정리하지 못했습니다");
            assertThat(documents.count()).isZero();
            assertThat(storedFiles()).as("%d번째", round).isEmpty();
        }
    }

    private void actAs(long memberId) {
        when(currentMember.currentMember()).thenReturn(new CurrentMember(memberId));
    }

    /** 내용이 "이름 1", "이름 2" … 인 옛 버전을 {@code oldVersions}개 가진 자료입니다. 파일 이름은 그대로다. */
    private long documentWithOldVersions(String name, int oldVersions) throws Exception {
        return documentWithOldVersions("ALL", categoryOfAll, name, oldVersions);
    }

    private long documentWithOldVersions(String scopeKey, long category, String name, int oldVersions)
            throws Exception {
        long id = processed(scopeKey, category, name + ".md", name + " 1");
        for (int version = 2; version <= oldVersions + 1; version++) {
            management.replaceFile(id, file(name + ".md", name + " " + version));
            runNext();
        }
        return id;
    }

    private long processed(String text) throws Exception {
        return processed("ALL", categoryOfAll, "취업규칙.md", text);
    }

    private long processed(String scopeKey, long category, String name, String text) throws Exception {
        long id = Long.parseLong(uploads.upload(DocumentUploadRequest.of(List.of(file(name, text)), category, scopeKey))
                .documentIds().getFirst());
        runNext();  // 공간 관리자가 공간을 정해 올리면 AI 가 바로 읽는다.
        return id;
    }

    private void replace(long documentId, String text) throws Exception {
        management.replaceFile(documentId, file("취업규칙.md", text));
        runNext();
    }

    private void runNext() throws Exception {
        AiJob claimed = queue.claimNext().orElseThrow();
        worker.parse(claimed);
        assertThat(jobs.findById(claimed.id()).orElseThrow().failureReason()).isNull();
    }

    private void allReplacedAgo(Duration ago) {
        jdbc.update("update document_version set replaced_at = (now() at time zone 'UTC') - make_interval(secs => ?)",
                ago.toSeconds());
    }

    private void replacedAt(long documentId, int versionNo, Instant at) {
        jdbc.update("update document_version set replaced_at = ? where document_id = ? and version_no = ?",
                LocalDateTime.ofInstant(at, ZoneOffset.UTC), documentId, versionNo);
    }

    private void replacedAgo(long documentId, int versionNo, Duration ago) {
        jdbc.update("""
                update document_version set replaced_at = (now() at time zone 'UTC') - make_interval(secs => ?)
                where document_id = ? and version_no = ?
                """, ago.toSeconds(), documentId, versionNo);
    }

    private int removedFiles() {
        return jdbc.queryForObject(
                "select count(*) from document_version where file_removed_at is not null", Integer.class);
    }

    /** 동시에 시작해서 각자의 결과나 예외를 순서대로 모읍니다. */
    private List<Object> together(
            Callable<Object> first, Callable<Object> second
    ) throws Exception {
        CyclicBarrier start = new CyclicBarrier(2);
        List<Future<Object>> running = List.of(first, second).stream().map(action -> threads.submit(() -> {
            start.await(10, TimeUnit.SECONDS);
            return action.call();
        })).toList();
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

    private static void await(CountDownLatch latch) {
        try {
            latch.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static void assertRemoved(BusinessException error) {
        assertCode(error, ErrorCode.VERSION_FILE_REMOVED);
    }

    private static void assertCode(BusinessException error, ErrorCode expected) {
        assertThat(error.errorCode()).isEqualTo(expected);
    }

    private String versionText(long documentId, int versionNo) throws IOException {
        return versions.downloadVersion(documentId, versionNo).resource().getContentAsString(StandardCharsets.UTF_8);
    }

    private List<String> storedFiles() throws IOException {
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).map(Path::toString)
                    .filter(path -> path.contains("/sources/")).toList();
        }
    }

    private static long bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    private static MockMultipartFile file(String name, String text) {
        return new MockMultipartFile("file", name, "text/markdown", text.getBytes(StandardCharsets.UTF_8));
    }
}
