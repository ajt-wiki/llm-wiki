package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ajt.backend.domain.activity.ActivityLogListResponse;
import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.document.api.DocumentDetailResponse;
import com.ajt.backend.domain.document.api.DocumentMetadataUpdateRequest;
import com.ajt.backend.domain.document.api.DocumentReviewResponse;
import com.ajt.backend.domain.document.api.DocumentSummaryResponse;
import com.ajt.backend.domain.document.api.DocumentUploadRequest;
import com.ajt.backend.domain.document.api.DocumentUploadResponse;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.service.AiJobCreateService;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.document.service.DocumentManagementService;
import com.ajt.backend.domain.document.service.DocumentReviewService;
import com.ajt.backend.domain.document.service.DocumentUploadService;
import com.ajt.backend.domain.document.service.DocumentVersionService;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.domain.space.SpaceService;
import com.ajt.backend.global.ai.client.AiClient;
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
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.FileSystemUtils;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 구성원이 올린 자료가 승인 전에 새지 않고, 승인·반려·수정이 겹쳐도 하나만 되는지 실제 PostgreSQL 로 확인합니다. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Timeout(120)
@DisplayName("자료 승인")
class DocumentReviewConcurrencyTest {

    private static final int ROUNDS = 20;
    private static final long ADMIN = 1L;
    private static final long KIM_MANAGER = 2L;
    private static final long LEE_MANAGER = 3L;
    private static final long PARK_MEMBER = 4L;
    private static final long CHOI_MEMBER = 5L;

    private static Path root;

    @Autowired private DocumentUploadService uploads;
    @Autowired private DocumentManagementService management;
    @Autowired private DocumentReviewService reviews;
    @Autowired private DocumentVersionService versions;
    @Autowired private AiJobCreateService jobCreation;
    @Autowired private SpaceService spaces;
    @Autowired private ActivityLogService activityLogs;
    @Autowired private DocumentCategoryRepository categories;
    @Autowired private WikiScopeRepository scopes;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private AiClient aiClient;

    private final ThreadLocal<Long> actor = new ThreadLocal<>();
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private String space;
    private long categoryId;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            root = Files.createTempDirectory("ajt-review-test");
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
                truncate table activity_log, ai_job, document_version, document, document_category, space_member,
                    wiki_scope, member, department restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('본사')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'admin@example.test', '최고관리자', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE'),
                       (1, 'kim@example.test', '김관리', 'x', 'MEMBER', 'APPROVED', 'ACTIVE'),
                       (1, 'lee@example.test', '이관리', 'x', 'MEMBER', 'APPROVED', 'ACTIVE'),
                       (1, 'park@example.test', '박사원', 'x', 'MEMBER', 'APPROVED', 'ACTIVE'),
                       (1, 'choi@example.test', '최사원', 'x', 'MEMBER', 'APPROVED', 'ACTIVE')
                """);
        scopes.save(WikiScope.all());
        when(currentMember.currentMember()).thenAnswer(invocation -> new CurrentMember(actor.get()));
        openSpace("영업");
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("구성원이 올린 자료는 올린 사람과 공간 관리자만 보고, 승인하면 모두가 보고 위키 반영이 시작된다")
    void approvalOpensDocument() {
        long id = upload(PARK_MEMBER, "견적 규정.md", "본문");

        assertThat(detail(PARK_MEMBER, id).approvalStatus()).isEqualTo("pending");
        assertThat(listed(KIM_MANAGER, "pending")).containsExactly("견적 규정.md");
        assertThat(listed(CHOI_MEMBER, null)).isEmpty();
        assertError(CHOI_MEMBER, ErrorCode.NOT_FOUND, () -> management.getDocument(id));
        assertError(CHOI_MEMBER, ErrorCode.NOT_FOUND, () -> management.downloadFile(id));
        assertError(ADMIN, ErrorCode.NOT_FOUND, () -> management.getDocument(id));
        assertError(KIM_MANAGER, ErrorCode.INVALID_DOCUMENT_STATUS, () -> jobCreation.create(List.of(id)));
        assertThat(count("ai_job")).isZero();

        DocumentReviewResponse approved = approve(KIM_MANAGER, id);

        assertThat(approved.approvalStatus()).isEqualTo("approved");
        assertThat(approved.jobId()).isNotNull();
        assertThat(count("ai_job where status = 'WAITING'")).isEqualTo(1);
        assertThat(listed(CHOI_MEMBER, null)).containsExactly("견적 규정.md");
        assertThat(detail(CHOI_MEMBER, id).reviewedBy().name()).isEqualTo("김관리");
        verifyNoInteractions(aiClient);
    }

    @Test
    @DisplayName("승인과 반려는 그 공간의 관리자만 한다")
    void onlyManagerReviews() {
        long id = upload(PARK_MEMBER, "견적 규정.md", "본문");
        String hash = detail(PARK_MEMBER, id).contentHash();

        assertError(PARK_MEMBER, ErrorCode.FORBIDDEN, () -> reviews.approve(id, hash));
        assertError(PARK_MEMBER, ErrorCode.FORBIDDEN, () -> reviews.reject(id, "이유"));
        assertError(CHOI_MEMBER, ErrorCode.NOT_FOUND, () -> reviews.approve(id, hash));
        assertError(ADMIN, ErrorCode.NOT_FOUND, () -> reviews.approve(id, hash));
        assertThat(approvalOf(id)).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("관리자가 올린 자료는 바로 승인되고, 전체 공개 공간에 올린 자료는 최고관리자가 승인한다")
    void managersUploadIsApproved() {
        assertThat(approvalOf(upload(KIM_MANAGER, "영업 규정.md", "본문"))).isEqualTo("APPROVED");

        long allCategory = categories.save(DocumentCategory.create(WikiScope.ALL_KEY, "규정", null)).id();
        long shared = as(KIM_MANAGER, () -> uploadedId(uploads.upload(
                DocumentUploadRequest.of(List.of(file("전사 안내.md", "안내")), allCategory, WikiScope.ALL_KEY))));

        assertError(KIM_MANAGER, ErrorCode.FORBIDDEN, () -> reviews.reject(shared, "이유"));
        assertThat(approve(ADMIN, shared).approvalStatus()).isEqualTo("approved");
    }

    @Test
    @DisplayName("반려된 자료를 올린 사람이 새 파일로 바꾸면 이유가 지워지고 다시 승인을 기다린다")
    void rejectedDocumentCanBeResubmitted() throws IOException {
        long id = upload(PARK_MEMBER, "견적 규정.md", "작년 내용");
        as(KIM_MANAGER, () -> reviews.reject(id, "올해 파일로 바꿔 주세요."));
        assertThat(detail(PARK_MEMBER, id).rejectionReason()).isEqualTo("올해 파일로 바꿔 주세요.");

        as(PARK_MEMBER, () -> management.replaceFile(id, file("견적 규정 2026.md", "올해 내용")));

        DocumentDetailResponse detail = detail(PARK_MEMBER, id);
        assertThat(detail.approvalStatus()).isEqualTo("pending");
        assertThat(detail.rejectionReason()).isNull();
        assertThat(detail.originalFileName()).isEqualTo("견적 규정 2026.md");
        assertThat(count("ai_job")).as("승인 전에는 파일을 바꿔도 AI 를 부르지 않는다").isZero();
        assertThat(storedFiles()).as("바꾸기 전 파일은 남지 않는다").hasSize(1);
    }

    @Test
    @DisplayName("올린 사람은 승인 전 자기 자료를 지우고 옮길 수 있지만, 승인된 뒤에는 관리자만 한다")
    void uploaderEditsOnlyBeforeApproval() {
        long removed = upload(PARK_MEMBER, "잘못 올림.md", "잘못");
        as(PARK_MEMBER, () -> management.delete(removed));
        assertThat(count("document")).isZero();

        long id = upload(PARK_MEMBER, "견적 규정.md", "본문");
        String oldSpace = space;
        openSpace("신제품");
        as(PARK_MEMBER, () -> management.update(id, new DocumentMetadataUpdateRequest(categoryId, space)));
        assertThat(detail(PARK_MEMBER, id).scopeKey()).isEqualTo(space).isNotEqualTo(oldSpace);
        assertThat(approvalOf(id)).isEqualTo("PENDING");

        approve(KIM_MANAGER, id);
        jdbc.update("delete from ai_job");
        assertError(PARK_MEMBER, ErrorCode.FORBIDDEN, () -> management.delete(id));
        assertError(PARK_MEMBER, ErrorCode.FORBIDDEN, () -> management.replaceFile(id, file("a.md", "새 내용")));
        assertError(PARK_MEMBER, ErrorCode.FORBIDDEN,
                () -> management.update(id, new DocumentMetadataUpdateRequest(categoryId, space)));
    }

    @Test
    @DisplayName("반려된 파일은 다시 올릴 수 있지만, 승인을 기다리는 파일과 같으면 이름을 밝히지 않고 거절한다")
    void duplicateOfPendingIsRejectedWithoutName() {
        long id = upload(PARK_MEMBER, "비밀 견적.md", "본문");

        assertThatThrownBy(() -> upload(CHOI_MEMBER, "견적.md", "본문"))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo(ErrorCode.DUPLICATE_DOCUMENT);
                    assertThat(error.getMessage()).doesNotContain("비밀 견적");
                });

        as(KIM_MANAGER, () -> reviews.reject(id, "출처가 없습니다."));
        assertThat(approvalOf(upload(CHOI_MEMBER, "견적.md", "본문"))).isEqualTo("PENDING");
        assertError(PARK_MEMBER, ErrorCode.DUPLICATE_DOCUMENT,
                () -> management.update(id, new DocumentMetadataUpdateRequest(categoryId, space)));
    }

    @Test
    @DisplayName("비슷한 자료를 찾을 때 남이 올린 승인 전 자료는 구성원에게 알리지 않는다")
    void similarHidesUnapproved() {
        long approved = upload(KIM_MANAGER, "견적 규정.md", "처음");
        upload(PARK_MEMBER, "견적 규정 v2.md", "둘째");
        long mine = upload(CHOI_MEMBER, "견적 규정 최종.md", "셋째");

        assertThat(as(CHOI_MEMBER, () -> versions.findSimilar(mine, null)).items())
                .extracting("documentId").containsExactly(String.valueOf(approved));
        assertThat(as(KIM_MANAGER, () -> versions.findSimilar(mine, null)).items()).hasSize(2);
    }

    @Test
    @DisplayName("두 관리자가 동시에 승인하고 반려하면 먼저 한 쪽만 되고, 작업도 많아야 하나 생긴다")
    void approveAndRejectTogether() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            long id = upload(PARK_MEMBER, "규정 " + round + ".md", "본문 " + round);
            String hash = detail(PARK_MEMBER, id).contentHash();
            jdbc.update("delete from ai_job");

            List<Object> results = together(
                    () -> as(KIM_MANAGER, () -> reviews.approve(id, hash)),
                    () -> as(LEE_MANAGER, () -> reviews.reject(id, "이유")),
                    () -> as(LEE_MANAGER, () -> reviews.approve(id, hash)));

            assertThat(results).as("%d번째", round).filteredOn(DocumentReviewResponse.class::isInstance).hasSize(1);
            assertThat(results).filteredOn(BusinessException.class::isInstance).hasSize(2).allSatisfy(error ->
                    assertThat(((BusinessException) error).errorCode()).isEqualTo(ErrorCode.INVALID_DOCUMENT_STATUS));
            assertThat(count("ai_job")).isEqualTo(approvalOf(id).equals("APPROVED") ? 1 : 0);
        }
    }

    @Test
    @DisplayName("관리자가 확인하는 사이 올린 사람이 파일을 바꾸면, 보지 않은 파일이 승인되지 않는다")
    void neverApprovesUnseenFile() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String newText = "바꾼 본문 " + round;
            long id = upload(PARK_MEMBER, "규정 " + round + ".md", "본문 " + round);
            String seen = detail(KIM_MANAGER, id).contentHash();
            jdbc.update("delete from ai_job");

            List<Object> results = together(
                    () -> as(KIM_MANAGER, () -> reviews.approve(id, seen)),
                    () -> as(PARK_MEMBER, () -> management.replaceFile(id, file("새 규정.md", newText))));

            assertThat(results).as("%d번째", round).filteredOn(BusinessException.class::isInstance).hasSize(1);
            if (approvalOf(id).equals("APPROVED")) {
                assertThat(detail(KIM_MANAGER, id).contentHash()).isEqualTo(seen);
            }
        }
    }

    @Test
    @DisplayName("관리자가 본 뒤 올린 사람이 파일을 바꾸면, 보지 않은 파일이 새 버전으로 합쳐지지 않는다")
    void neverMergesUnseenFile() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String newText = "바꾼 본문 " + round;
            long kept = upload(KIM_MANAGER, "규정 " + round + ".md", "본문 " + round);
            jdbc.update("delete from ai_job");
            long uploaded = upload(PARK_MEMBER, "규정 " + round + " v2.md", "새 본문 " + round);
            assertError(KIM_MANAGER, ErrorCode.DOCUMENT_CHANGED,
                    () -> versions.mergeAsNewVersion(kept, uploaded, null));
            String seen = detail(KIM_MANAGER, uploaded).contentHash();

            List<Object> results = together(
                    () -> as(KIM_MANAGER, () -> versions.mergeAsNewVersion(kept, uploaded, seen)),
                    () -> as(PARK_MEMBER, () -> management.replaceFile(uploaded, file("새 규정.md", newText))));

            assertThat(results).as("%d번째", round).filteredOn(BusinessException.class::isInstance).hasSize(1);
            boolean merged = count("document where document_id = " + uploaded) == 0;
            assertThat(results.getFirst() instanceof BusinessException).isEqualTo(!merged);
        }
    }

    @Test
    @DisplayName("승인 전 자료에는 합칠 수 없고, 합치려다 만든 파일도 남지 않는다")
    void mergingIntoUnapprovedLeavesNoFile() throws IOException {
        long target = upload(PARK_MEMBER, "견적 규정.md", "작년 내용");
        long uploaded = upload(CHOI_MEMBER, "견적 규정 v2.md", "올해 내용");
        String seen = detail(KIM_MANAGER, uploaded).contentHash();
        List<String> before = storedFiles();

        assertError(KIM_MANAGER, ErrorCode.INVALID_DOCUMENT_STATUS,
                () -> versions.mergeAsNewVersion(target, uploaded, seen));

        assertThat(storedFiles()).containsExactlyInAnyOrderElementsOf(before);
    }

    @Test
    @DisplayName("공간을 지우는 동안 승인·수정이 겹쳐도 서로 기다리다 멈추지 않는다")
    void spaceDeletionDoesNotDeadlockWithReview() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            openSpace("공간 " + round);
            long first = upload(PARK_MEMBER, "첫째.md", "첫째");
            long second = upload(KIM_MANAGER, "둘째.md", "둘째");
            String scopeKey = space;
            String hash = detail(PARK_MEMBER, first).contentHash();

            List<Object> results = together(
                    () -> {
                        spaces.delete(login(ADMIN), scopeKey);
                        return "지움";
                    },
                    () -> as(KIM_MANAGER, () -> reviews.approve(first, hash)),
                    () -> as(LEE_MANAGER, () -> jobCreation.create(List.of(second))));

            // 승인이 먼저면 진행 중인 작업이 있어 삭제가 거절되고, 삭제가 먼저면 자료가 없다고 나온다.
            assertThat(results).as("%d번째", round).filteredOn(Throwable.class::isInstance).allSatisfy(error ->
                    assertThat(error).isInstanceOfAny(BusinessException.class, DataIntegrityViolationException.class));
        }
    }

    @Test
    @DisplayName("승인 전 자료가 AI 처리로 넘어가는 것은 DB 가 막는다")
    void databaseRejectsProcessingUnapproved() {
        long id = upload(PARK_MEMBER, "견적 규정.md", "본문");

        assertThatThrownBy(() -> jdbc.update("update document set status = 'PARSING' where document_id = ?", id))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("chk_document_unapproved_unprocessed");
    }

    @Test
    @DisplayName("승인·반려·합치기·삭제가 남고, 최고관리자라도 들어가지 않은 공간의 자료 이름은 보지 못한다")
    void recordsReviewsWithoutLeakingNames() {
        long kept = upload(PARK_MEMBER, "견적 규정.md", "본문");
        approve(KIM_MANAGER, kept);
        jdbc.update("delete from ai_job");
        long merged = upload(CHOI_MEMBER, "견적 규정 v2.md", "새 본문");
        String seenHash = detail(KIM_MANAGER, merged).contentHash();
        as(KIM_MANAGER, () -> versions.mergeAsNewVersion(kept, merged, seenHash));
        long rejected = upload(PARK_MEMBER, "메모.md", "메모");
        as(KIM_MANAGER, () -> reviews.reject(rejected, "회의 메모는 올리지 않습니다."));
        as(PARK_MEMBER, () -> management.delete(rejected));

        ActivityLogListResponse seenByManager = activityLogs.find(login(KIM_MANAGER), 1, 20, space);
        assertThat(seenByManager.items()).extracting("action").startsWith(
                "document_deleted", "document_rejected", "document_merged", "document_approved", "space_member_removed");
        assertThat(seenByManager.items().get(0).detail()).isEqualTo("반려된 자료");
        assertThat(seenByManager.items().get(2).detail()).contains("최사원", "견적 규정 v2.md");

        assertThat(activityLogs.find(login(ADMIN), 1, 100, null).items())
                .extracting("action").contains("space_created", "space_member_added")
                .noneMatch(action -> action.toString().startsWith("document_"));
        assertError(PARK_MEMBER, ErrorCode.FORBIDDEN, () -> activityLogs.find(login(PARK_MEMBER), 1, 20, null));
    }

    @Test
    @DisplayName("관리자가 구성원의 승인 전 자료를 지우거나 다른 공간으로 옮기면, 승인 전이었다는 것과 함께 양쪽 공간에 남는다")
    void recordsChangesToPendingDocuments() {
        long deleted = upload(PARK_MEMBER, "견적 초안.md", "초안");
        long moved = upload(PARK_MEMBER, "영업 메모.md", "메모");
        String sales = space;
        openSpace("신제품");

        as(KIM_MANAGER, () -> management.delete(deleted));
        as(KIM_MANAGER, () -> management.update(moved, new DocumentMetadataUpdateRequest(categoryId, space)));

        assertThat(documentLogs(sales)).containsExactly(
                "DOCUMENT_DELETED 김관리 견적 초안.md 승인 전 자료",
                "DOCUMENT_MOVED 김관리 영업 메모.md 옮긴 곳: 신제품 (승인 전 자료)");
        assertThat(documentLogs(space)).containsExactly(
                "DOCUMENT_MOVED 김관리 영업 메모.md 옮기기 전: 영업 (승인 전 자료)");
        assertThat(approvalOf(moved)).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("승인된 자료를 다른 공간으로 옮기면 옮기기 전 공간의 관리자도 어디로 갔는지 본다")
    void movedDocumentIsRecordedInBothSpaces() {
        long id = upload(KIM_MANAGER, "영업 규정.md", "본문");
        // 관리자가 올린 자료는 AI 가 바로 읽는다. 다 읽은 뒤에 옮긴다.
        jdbc.update("update ai_job set status = 'COMPLETED', finished_at = now()");
        String sales = space;
        openSpace("신제품");

        as(KIM_MANAGER, () -> management.update(id, new DocumentMetadataUpdateRequest(categoryId, space)));

        assertThat(activityLogs.find(login(LEE_MANAGER), 1, 20, sales).items())
                .extracting("action", "target", "detail")
                .first().isEqualTo(tuple("document_moved", "영업 규정.md", "옮긴 곳: 신제품"));
        assertThat(documentLogs(space)).containsExactly("DOCUMENT_MOVED 김관리 영업 규정.md 옮기기 전: 영업");
    }

    @Test
    @DisplayName("구성원일 때 올려 반려된 자료를 관리자가 된 뒤 고쳐 스스로 승인하면, 승인으로 남는다")
    void selfApprovalIsRecorded() {
        long id = upload(PARK_MEMBER, "견적 규정.md", "작년 내용");
        as(KIM_MANAGER, () -> reviews.reject(id, "올해 파일로 바꿔 주세요."));
        spaces.putMember(login(ADMIN), space, PARK_MEMBER, SpaceRole.MANAGER);

        as(PARK_MEMBER, () -> management.replaceFile(id, file("견적 규정 2026.md", "올해 내용")));

        assertThat(approvalOf(id)).isEqualTo("APPROVED");
        assertThat(documentLogs(space)).containsExactly(
                "DOCUMENT_REJECTED 김관리 견적 규정.md 올해 파일로 바꿔 주세요.",
                "DOCUMENT_APPROVED 박사원 견적 규정 2026.md 스스로 승인");
    }

    @Test
    @DisplayName("공간을 정하기 전 자료는 올린 사람만 보므로, 지우거나 처음 공간을 정하는 것은 남기지 않는다")
    void unclassifiedDocumentsLeaveNoRecord() {
        long dropped = as(PARK_MEMBER, () -> uploadedId(uploads.upload(
                DocumentUploadRequest.of(List.of(file("개인 메모.md", "메모")), null, null))));
        long placed = as(KIM_MANAGER, () -> uploadedId(uploads.upload(
                DocumentUploadRequest.of(List.of(file("영업 규정.md", "본문")), null, null))));

        as(PARK_MEMBER, () -> management.delete(dropped));
        // 관리자가 공간을 골라 올린 것과 같다. 공간을 골라 바로 올릴 때도 승인으로 남기지 않는다.
        as(KIM_MANAGER, () -> management.update(placed, new DocumentMetadataUpdateRequest(categoryId, space)));

        assertThat(approvalOf(placed)).isEqualTo("APPROVED");
        assertThat(count("activity_log where action like 'DOCUMENT_%'")).isZero();
    }

    /** 관리자 둘과 구성원 둘이 있고, 만든 최고관리자는 들어가 있지 않은 공간입니다. */
    private void openSpace(String name) {
        space = spaces.create(login(ADMIN), name).scopeKey();
        categoryId = categories.findAllByScopeKeyOrderByNameAsc(space).getFirst().id();
        spaces.putMember(login(ADMIN), space, KIM_MANAGER, SpaceRole.MANAGER);
        spaces.putMember(login(ADMIN), space, LEE_MANAGER, SpaceRole.MANAGER);
        spaces.putMember(login(ADMIN), space, PARK_MEMBER, SpaceRole.MEMBER);
        spaces.putMember(login(ADMIN), space, CHOI_MEMBER, SpaceRole.MEMBER);
        spaces.removeMember(login(ADMIN), space, ADMIN);
    }

    private long upload(long memberId, String name, String text) {
        return as(memberId, () -> uploadedId(uploads.upload(
                DocumentUploadRequest.of(List.of(file(name, text)), categoryId, space))));
    }

    private static long uploadedId(DocumentUploadResponse response) {
        return Long.parseLong(response.documentIds().getFirst());
    }

    private DocumentReviewResponse approve(long memberId, long documentId) {
        return as(memberId, () -> reviews.approve(documentId, management.getDocument(documentId).contentHash()));
    }

    private DocumentDetailResponse detail(long memberId, long documentId) {
        return as(memberId, () -> management.getDocument(documentId));
    }

    private List<String> listed(long memberId, String approvalStatus) {
        return as(memberId, () -> management.findDocuments(
                1, 100, space, null, null, null, null, null, null, null, approvalStatus, null, null))
                .items().stream().map(DocumentSummaryResponse::originalFileName).toList();
    }

    private String approvalOf(long documentId) {
        return jdbc.queryForObject(
                "select approval_status from document where document_id = ?", String.class, documentId);
    }

    private long count(String target) {
        return jdbc.queryForObject("select count(*) from " + target, Long.class);
    }

    /** 그 공간에 남은 자료 기록을 남은 차례대로 「무엇 누가 대상 설명」으로 읽습니다. */
    private List<String> documentLogs(String scopeKey) {
        return jdbc.queryForList("""
                select concat_ws(' ', action, actor_name, target, detail) from activity_log
                where scope_key = ? and action like 'DOCUMENT_%' order by activity_log_id
                """, String.class, scopeKey);
    }

    private static AuthenticatedMember login(long memberId) {
        return new AuthenticatedMember(
                memberId, "login@example.test", memberId == ADMIN ? Role.SUPER_ADMIN : Role.MEMBER);
    }

    private <T> T as(long memberId, Callable<T> action) {
        actor.set(memberId);
        try {
            return action.call();
        } catch (RuntimeException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        } finally {
            actor.remove();
        }
    }

    private void assertError(long memberId, ErrorCode code, ThrowingCallable call) {
        actor.set(memberId);
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(code));
        actor.remove();
    }

    /** 저장소에 남아 있는 원본·본문 파일입니다. 나중에 지울 파일을 적어 둔 정리 목록은 세지 않는다. */
    private List<String> storedFiles() throws IOException {
        try (var paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile).map(Path::toString)
                    .filter(path -> path.contains("/sources/")).toList();
        }
    }

    private static MockMultipartFile file(String name, String text) {
        return new MockMultipartFile("file", name, "text/markdown", text.getBytes(StandardCharsets.UTF_8));
    }

    /** 동시에 시작해서 각자의 결과나 예외를 모읍니다. */
    @SafeVarargs
    private List<Object> together(Callable<Object>... actions) throws Exception {
        CyclicBarrier start = new CyclicBarrier(actions.length);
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
                results.add(future.get(30, TimeUnit.SECONDS));
            } catch (ExecutionException exception) {
                results.add(exception.getCause());
            }
        }
        return results;
    }
}
