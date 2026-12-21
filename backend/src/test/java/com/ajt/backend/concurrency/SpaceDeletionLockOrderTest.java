package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.ajt.backend.domain.document.api.DocumentCategoryCreateRequest;
import com.ajt.backend.domain.document.api.DocumentMetadataUpdateRequest;
import com.ajt.backend.domain.document.api.DocumentUploadRequest;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.service.AiJobQueue;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.document.service.DocumentCategoryService;
import com.ajt.backend.domain.document.service.DocumentManagementService;
import com.ajt.backend.domain.document.service.DocumentParseWorker;
import com.ajt.backend.domain.document.service.DocumentUploadService;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.member.MemberService;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.member.dto.UserResponse;
import com.ajt.backend.domain.member.dto.UserUpdateRequest;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.domain.space.SpaceService;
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
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 공간 삭제와 같은 행을 잠그는 다른 일이 어느 쪽이 먼저 오든 서로 기다리다 멈추지 않는지 실제 PostgreSQL 로 확인합니다.
 *
 * <p>공간 삭제는 사람 → 일정 → 자료 → 카테고리 → 공간 순으로 잠근다. 다른 일도 같은 순서로 잠가야 한다. 순서를 매번 같게
 * 만들려고 따로 연 트랜잭션이 한 행을 붙잡아 한쪽을 세워 두고, 다른 쪽이 그 뒤에 오게 한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Timeout(120)
@DisplayName("공간·카테고리 삭제와 잠금 순서")
class SpaceDeletionLockOrderTest {

    private static final long KIM = 1L;
    private static final long LEE = 2L;
    private static final long PARK = 3L;
    private static final long CHOI = 4L;

    @Autowired private SpaceService spaces;
    @Autowired private MemberService members;
    @Autowired private DocumentUploadService uploads;
    @Autowired private DocumentCategoryService categories;
    @Autowired private DocumentManagementService documents;
    @Autowired private AiJobQueue queue;
    @Autowired private DocumentParseWorker worker;
    @Autowired private AiJobRepository jobs;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private AiClient aiClient;
    @MockitoSpyBean private DocumentFileStorage fileStorage;

    private final ExecutorService threads = Executors.newCachedThreadPool();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            String root = Files.createTempDirectory("ajt-lock-order-test").toString();
            registry.add("ajt.document.storage.root-path", () -> root);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @BeforeEach
    void seed() {
        jdbc.execute("""
                truncate table activity_log, inquiry_reply, inquiry, wiki_chat_message, wiki_search_chunk, wiki,
                    wiki_category, ai_job, document_version, document, document_category, space_member, wiki_scope,
                    member, department restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('본사')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'kim@example.test', '김최고', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE'),
                       (1, 'lee@example.test', '이최고', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE'),
                       (1, 'park@example.test', '박사원', 'x', 'MEMBER', 'APPROVED', 'ACTIVE'),
                       (1, 'choi@example.test', '최최고', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE')
                """);
        when(currentMember.currentMember()).thenReturn(new CurrentMember(KIM));
        when(aiClient.parseSource(any())).thenAnswer(invocation -> {
            SourceParseRequest request = invocation.getArgument(0);
            return new SourceParseResponse("parse", SourceType.WIKI, request.sourceId(), "# 본문", List.of());
        });
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("공간 삭제가 자료를 잠근 뒤 AI 결과를 반영하러 와도, 삭제는 작업 중이라 멈추고 반영은 끝난다")
    void aiPublicationArrivingAfterDeletionLockedDocuments() throws Exception {
        String scopeKey = spaceWithTwoUploads();
        AiJob claimed = queue.claimNext().orElseThrow();
        CountDownLatch release = new CountDownLatch(1);
        Future<Object>[] started = startOnFirstTransform(() -> {
            // 공간 행을 약하게 붙잡는다. 공간을 지우려면 기다려야 하지만 AI 반영은 지나간다.
            Future<Object> holder = hold("select scope_key from wiki_scope where scope_key = ? for key share",
                    scopeKey, release);
            Future<Object> deletion = threads.submit(() -> deleteSpace(scopeKey));
            awaitWaiting(1);
            return new Future[] {holder, deletion};
        });

        Future<Object> publishing = threads.submit(() -> {
            worker.parse(claimed);
            return "반영 끝";
        });
        Future<Object>[] running = started(started);
        awaitWaiting(2);
        release.countDown();

        assertThat(resultOf(running[0])).isEqualTo("놓음");
        assertThat(resultOf(running[1])).as("공간 삭제").isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.WIKI_EDIT_IN_PROGRESS));
        assertThat(resultOf(publishing)).isEqualTo("반영 끝");
        assertPublished(claimed);
    }

    @Test
    @DisplayName("AI 결과를 반영하는 사이 공간을 지우러 와도, 반영이 끝난 뒤 삭제는 작업 중이라 멈춘다")
    void deletionArrivingWhileAiPublicationWaits() throws Exception {
        String scopeKey = spaceWithTwoUploads();
        AiJob claimed = queue.claimNext().orElseThrow();
        CountDownLatch release = new CountDownLatch(1);
        Future<Object>[] started = startOnFirstTransform(() -> new Future[] {
                // 공간 행을 읽기 잠금으로 붙잡는다. AI 반영은 공간 앞에서 선다.
                hold("select scope_key from wiki_scope where scope_key = ? for share", scopeKey, release)});

        Future<Object> publishing = threads.submit(() -> {
            worker.parse(claimed);
            return "반영 끝";
        });
        Future<Object>[] running = started(started);
        awaitWaiting(1);
        Future<Object> deletion = threads.submit(() -> deleteSpace(scopeKey));
        awaitWaiting(2);
        release.countDown();

        assertThat(resultOf(running[0])).isEqualTo("놓음");
        assertThat(resultOf(deletion)).as("공간 삭제").isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.WIKI_EDIT_IN_PROGRESS));
        assertThat(resultOf(publishing)).isEqualTo("반영 끝");
        assertPublished(claimed);
    }

    @Test
    @DisplayName("공간 삭제가 관리자를 잠그는 사이 그 관리자 계정을 비활성화해도 둘 다 끝난다")
    void userUpdateArrivingAfterDeletionStarted() throws Exception {
        String scopeKey = spaceManagedByParkAndChoi();
        CountDownLatch release = new CountDownLatch(1);
        // 박사원 행을 붙잡아 공간 삭제를 첫 관리자 앞에서 세운다.
        Future<Object> holder = hold("select member_id from member where member_id = ? for share", PARK, release);

        Future<Object> deletion = threads.submit(() -> deleteSpace(scopeKey));
        awaitWaiting(1);
        Future<Object> update = threads.submit(() -> members.updateUser(admin(LEE), PARK, deactivate()));
        awaitWaiting(2);
        release.countDown();

        assertThat(resultOf(holder)).isEqualTo("놓음");
        assertThat(resultOf(deletion)).isEqualTo("공간 지움");
        assertThat(resultOf(update)).isInstanceOf(UserResponse.class);
        assertThat(count("member where member_id = 3 and account_status = 'INACTIVE'")).isEqualTo(1);
        assertThat(count("wiki_scope where scope_key = '" + scopeKey + "'")).isZero();
    }

    @Test
    @DisplayName("관리자 계정을 비활성화하는 사이 그 관리자의 공간을 지워도 둘 다 끝난다")
    void deletionArrivingAfterUserUpdateStarted() throws Exception {
        String scopeKey = spaceManagedByParkAndChoi();
        CountDownLatch release = new CountDownLatch(1);
        Future<Object> holder = hold("select member_id from member where member_id = ? for share", PARK, release);

        Future<Object> update = threads.submit(() -> members.updateUser(admin(LEE), PARK, deactivate()));
        awaitWaiting(1);
        Future<Object> deletion = threads.submit(() -> deleteSpace(scopeKey));
        awaitWaiting(2);
        release.countDown();

        assertThat(resultOf(holder)).isEqualTo("놓음");
        assertThat(resultOf(update)).isInstanceOf(UserResponse.class);
        assertThat(resultOf(deletion)).isEqualTo("공간 지움");
        assertThat(count("member where member_id = 3 and account_status = 'INACTIVE'")).isEqualTo(1);
        assertThat(count("wiki_scope where scope_key = '" + scopeKey + "'")).isZero();
    }

    @Test
    @DisplayName("공간 삭제가 카테고리를 잠근 뒤 자료를 올리면, 삭제가 끝나길 기다렸다가 공간이 없다고 알린다")
    void uploadArrivingAfterDeletionLockedCategories() throws Exception {
        String scopeKey = spaces.create(admin(KIM), "영업").scopeKey();
        long categoryId = category(scopeKey, "규정");
        CountDownLatch release = new CountDownLatch(1);
        // 공간 행을 약하게 붙잡아 삭제를 카테고리까지 잠근 뒤 공간 앞에서 세운다.
        Future<Object> holder = hold("select scope_key from wiki_scope where scope_key = ? for key share",
                scopeKey, release);
        Future<Object> deletion = threads.submit(() -> deleteSpace(scopeKey));
        awaitWaiting(1);

        Future<Object> upload = threads.submit(() ->
                uploads.upload(DocumentUploadRequest.of(List.of(file("규정.md")), categoryId, scopeKey)));
        awaitWaiting(2);
        release.countDown();

        assertThat(resultOf(holder)).isEqualTo("놓음");
        assertThat(resultOf(deletion)).isEqualTo("공간 지움");
        assertThat(resultOf(upload)).as("올리기").isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.WIKI_SCOPE_NOT_FOUND));
        assertThat(count("document")).isZero();
    }

    @Test
    @DisplayName("자료를 올리는 사이 그 카테고리를 지우면, 올리기가 끝나길 기다렸다가 자료가 있어 못 지운다고 알린다")
    void categoryDeletionArrivingWhileUploadStoresFile() throws Exception {
        String scopeKey = spaces.create(admin(KIM), "영업").scopeKey();
        long categoryId = category(scopeKey, "규정");
        CountDownLatch storing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // 올리기는 자료 행을 넣은 뒤 파일을 저장한다. 거기서 세워 둔다.
        doAnswer(invocation -> {
            storing.countDown();
            await(release);
            return invocation.callRealMethod();
        }).when(fileStorage).storeOriginal(anyString(), anyLong(), any());

        Future<Object> upload = threads.submit(() ->
                uploads.upload(DocumentUploadRequest.of(List.of(file("규정.md")), categoryId, scopeKey)));
        await(storing);
        Future<Object> deletion = threads.submit(() -> {
            categories.deleteCategory(admin(KIM), categoryId);
            return "카테고리 지움";
        });
        awaitWaiting(1);
        release.countDown();

        assertThat(resultOf(upload)).as("올리기").isNotInstanceOf(Throwable.class);
        assertThat(resultOf(deletion)).as("카테고리 삭제").isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.DOCUMENT_CATEGORY_IN_USE));
        assertThat(count("document where document_category_id = " + categoryId)).isEqualTo(1);
    }

    @Test
    @DisplayName("카테고리를 지우는 사이 자료를 그 카테고리로 옮기면, 삭제가 끝나길 기다렸다가 카테고리가 없다고 알린다")
    void moveArrivingWhileCategoryDeletionWaits() throws Exception {
        String scopeKey = spaces.create(admin(KIM), "영업").scopeKey();
        long categoryId = category(scopeKey, "규정");
        long documentId = unclassifiedUpload("규정.md");
        CountDownLatch release = new CountDownLatch(1);
        // 카테고리 행을 약하게 붙잡는다. 삭제는 카테고리를 잠그고 자료가 없는 것까지 본 뒤 지우는 데서 선다.
        Future<Object> holder = hold("select document_category_id from document_category where document_category_id = ? "
                + "for key share", categoryId, release);
        Future<Object> deletion = threads.submit(() -> deleteCategory(categoryId));
        awaitWaiting(1);

        Future<Object> move = threads.submit(() ->
                documents.update(documentId, new DocumentMetadataUpdateRequest(categoryId, scopeKey)));
        awaitWaitingOrDone(2, move);
        release.countDown();

        assertThat(resultOf(holder)).isEqualTo("놓음");
        assertThat(resultOf(deletion)).as("카테고리 삭제").isEqualTo("카테고리 지움");
        assertThat(resultOf(move)).as("옮기기").isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.DOCUMENT_CATEGORY_NOT_FOUND));
        assertThat(count("document_category where document_category_id = " + categoryId)).isZero();
        assertThat(count("document where document_id = " + documentId + " and document_category_id is null"))
                .as("자료는 옮기기 전 자리에 남는다").isEqualTo(1);
    }

    @Test
    @DisplayName("자료를 카테고리로 옮기는 사이 그 카테고리를 지우면, 옮기기가 끝나길 기다렸다가 자료가 있어 못 지운다고 알린다")
    void categoryDeletionArrivingWhileMoveCopiesFile() throws Exception {
        String scopeKey = spaces.create(admin(KIM), "영업").scopeKey();
        long categoryId = category(scopeKey, "규정");
        long documentId = unclassifiedUpload("규정.md");
        CountDownLatch copying = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // 옮기기는 카테고리를 확인한 뒤 파일을 새 공간으로 복사한다. 거기서 세워 둔다.
        doAnswer(invocation -> {
            copying.countDown();
            await(release);
            return invocation.callRealMethod();
        }).when(fileStorage).copyAsReplacement(anyString(), anyLong(), anyString());

        Future<Object> move = threads.submit(() ->
                documents.update(documentId, new DocumentMetadataUpdateRequest(categoryId, scopeKey)));
        await(copying);
        Future<Object> deletion = threads.submit(() -> deleteCategory(categoryId));
        awaitWaitingOrDone(1, deletion);
        release.countDown();

        assertThat(resultOf(move)).as("옮기기").isNotInstanceOf(Throwable.class);
        assertThat(resultOf(deletion)).as("카테고리 삭제").isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.DOCUMENT_CATEGORY_IN_USE));
        assertThat(count("document where document_category_id = " + categoryId)).isEqualTo(1);
    }

    /** 김최고가 공간을 정하지 않고 올린 자료입니다. 옮기면 카테고리와 공간을 처음 정한다. */
    private long unclassifiedUpload(String name) {
        uploads.upload(DocumentUploadRequest.of(List.of(file(name)), null, null));
        return jdbc.queryForObject("select max(document_id) from document", Long.class);
    }

    private Object deleteCategory(long categoryId) {
        categories.deleteCategory(admin(KIM), categoryId);
        return "카테고리 지움";
    }

    /**
     * 요청이 잠금을 기다리기 시작하거나 끝날 때까지 기다립니다. 고치기 전 코드는 기다리지 않고 지나가므로, 그때도 시험이
     * 멈추지 않고 잘못된 결과를 보여 주게 한다.
     */
    private void awaitWaitingOrDone(int waiting, Future<?> request) {
        for (int attempt = 0; attempt < 400; attempt++) {
            if (request.isDone() || count("pg_locks where not granted") >= waiting) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(25));
        }
        throw new AssertionError("요청이 잠금을 기다리지도 끝나지도 않았습니다.");
    }

    /** 공간 관리자(김최고)가 파일 두 개를 함께 올린 공간입니다. 두 파일은 작업 하나로 AI 가 읽는다. */
    private String spaceWithTwoUploads() {
        String scopeKey = spaces.create(admin(KIM), "영업").scopeKey();
        long categoryId = jdbc.queryForObject(
                "select min(document_category_id) from document_category where scope_key = ?", Long.class, scopeKey);
        uploads.upload(DocumentUploadRequest.of(List.of(file("규정.md"), file("안내.md")), categoryId, scopeKey));
        return scopeKey;
    }

    private long category(String scopeKey, String name) {
        return Long.parseLong(categories.createCategory(
                admin(KIM), new DocumentCategoryCreateRequest(scopeKey, name, null)).categoryId());
    }

    /**
     * 박사원과 최최고만 관리하는 공간입니다. 공간 삭제는 둘을 번호순(박사원 → 최최고)으로 잠그고, 사용자 수정은 최고관리자
     * (김최고 · 이최고 · 최최고)와 고칠 사람(박사원)을 잠근다.
     */
    private String spaceManagedByParkAndChoi() {
        String scopeKey = spaces.create(admin(KIM), "영업").scopeKey();
        spaces.putMember(admin(KIM), scopeKey, PARK, SpaceRole.MANAGER);
        spaces.putMember(admin(KIM), scopeKey, CHOI, SpaceRole.MANAGER);
        spaces.removeMember(admin(KIM), scopeKey, KIM);
        return scopeKey;
    }

    /**
     * 첫 문서의 AI 변환을 기다리는 사이 {@code setUp} 을 부릅니다. 작업자는 이미 문서를 읽기 시작해 자료 행을 고쳤고, 이제
     * 결과를 반영할 차례다.
     */
    @SuppressWarnings("unchecked")
    private Future<Object>[] startOnFirstTransform(java.util.concurrent.Callable<Future<Object>[]> setUp) {
        Future<Object>[][] started = new Future[1][];
        CountDownLatch ready = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        when(aiClient.transformWiki(any())).thenAnswer(invocation -> {
            if (first.getAndSet(false)) {
                started[0] = setUp.call();
                ready.countDown();
            }
            return new WikiTransformationResponse("반영했습니다", List.of(), List.of(), List.of(), List.of());
        });
        return new Future[] {threads.submit(() -> {
            await(ready);
            return started[0];
        })};
    }

    @SuppressWarnings("unchecked")
    private static Future<Object>[] started(Future<Object>[] started) throws Exception {
        return (Future<Object>[]) started[0].get(30, TimeUnit.SECONDS);
    }

    private void assertPublished(AiJob claimed) {
        AiJob job = jobs.findById(claimed.id()).orElseThrow();
        assertThat(job.documentResults()).allSatisfy(result -> assertThat(result.failureReason()).isNull());
        assertThat(count("document where status = 'COMPLETED'")).isEqualTo(2);
    }

    /** 따로 연 트랜잭션에서 한 행을 붙잡고 {@code release} 를 기다립니다. */
    private Future<Object> hold(String lockingQuery, Object key, CountDownLatch release) {
        CountDownLatch held = new CountDownLatch(1);
        Future<Object> holder = threads.submit(() -> transactions.execute(status -> {
            jdbc.queryForList(lockingQuery, key);
            held.countDown();
            await(release);
            return "놓음";
        }));
        await(held);
        return holder;
    }

    private Object deleteSpace(String scopeKey) {
        spaces.delete(admin(KIM), scopeKey);
        return "공간 지움";
    }

    private static UserUpdateRequest deactivate() {
        UserUpdateRequest request = new UserUpdateRequest();
        request.setAccountStatus("inactive");
        return request;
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

    private static AuthenticatedMember admin(long memberId) {
        return new AuthenticatedMember(memberId, "admin@example.test", Role.SUPER_ADMIN);
    }

    private static MockMultipartFile file(String name) {
        return new MockMultipartFile("file", name, "text/markdown", name.getBytes(StandardCharsets.UTF_8));
    }
}
