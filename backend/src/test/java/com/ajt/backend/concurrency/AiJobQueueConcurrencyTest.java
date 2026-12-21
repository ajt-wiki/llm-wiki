package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockStatic;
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
import com.ajt.backend.domain.document.service.AiJobQueue;
import com.ajt.backend.domain.document.service.AiJobQueueProperties;
import com.ajt.backend.domain.document.service.AiJobQueueRunner;
import com.ajt.backend.domain.document.service.AiJobTakenOverException;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.document.service.DocumentManagementService;
import com.ajt.backend.domain.document.service.DocumentParseWorker;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.SourceParseRequest;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
import com.ajt.backend.global.ai.client.WikiTransformationRequest;
import com.ajt.backend.global.ai.client.WikiTransformationResponse;
import com.ajt.backend.support.PostgresTestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 작업자가 여럿이거나 중간에 사라져도 AI 작업이 빠지거나 두 번 반영되지 않는지 실제 PostgreSQL 로 확인합니다.
 *
 * <p>서버가 죽은 상황은 임대 시각을 지난 시각으로 바꿔 만든다. 작업자가 갱신을 멈춘 것과 DB 에서 보이는
 * 모습이 같다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Timeout(60)
@DisplayName("AI 작업 대기열")
class AiJobQueueConcurrencyTest {

    /** 서버끼리 어긋난 시계. 임대 시간(2분)보다 크다. */
    private static final Duration SKEW = Duration.ofMinutes(10);

    @Autowired private AiJobQueue queue;
    @Autowired private DocumentParseWorker worker;
    @Autowired private DocumentManagementService management;
    @Autowired private AiJobCancelService cancelService;
    @Autowired private AiJobRepository jobs;
    @Autowired private DocumentRepository documents;
    @Autowired private DocumentCategoryRepository documentCategories;
    @Autowired private WikiScopeRepository scopes;
    @Autowired private DocumentFileStorage sourceFiles;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private SpaceAccessPolicy scopePolicy;
    @MockitoBean private AiClient aiClient;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final List<String> transformedDocuments = Collections.synchronizedList(new ArrayList<>());

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
        try {
            String root = Files.createTempDirectory("ajt-queue-test").toString();
            registry.add("ajt.document.storage.root-path", () -> root);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @BeforeEach
    void seed() {
        jdbc.execute("""
                truncate table wiki_chat_message, wiki_search_chunk, wiki, wiki_category, ai_job, document,
                    document_category, wiki_scope, member, department restart identity cascade
                """);
        jdbc.update("insert into department (name) values ('인사부'), ('영업부')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, role, signup_status, account_status)
                values (1, 'admin@example.test', '관리자', 'x', 'SUPER_ADMIN', 'APPROVED', 'ACTIVE')
                """);
        scopes.save(WikiScope.all());
        scopes.save(TestSpaces.space(1L));
        scopes.save(TestSpaces.space(2L));
        when(currentMember.currentMember()).thenReturn(new CurrentMember(1L));
        when(scopePolicy.resolve(anyLong())).thenReturn(TestSpaces.superAdmin());
        when(aiClient.parseSource(any())).thenAnswer(invocation -> parsed(invocation.getArgument(0)));
        when(aiClient.transformWiki(any())).thenAnswer(invocation -> transformed(invocation.getArgument(0)));
    }

    @AfterEach
    void stop() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("작업자 여덟이 한꺼번에 집어도 공간마다 하나씩, 먼저 쌓인 것부터 가져간다")
    void claimsOneJobPerScopeInOrder() throws Exception {
        for (int round = 0; round < 20; round++) {
            jdbc.update("delete from ai_job");
            List<Long> oldest = List.of(waiting("ALL").id(), waiting("D1").id(), waiting("D2").id());
            for (int i = 0; i < 4; i++) {
                waiting("ALL");
                waiting("D1");
                waiting("D2");
            }
            int workers = 8;
            CyclicBarrier together = new CyclicBarrier(workers);
            List<Future<Optional<AiJob>>> claims = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                claims.add(threads.submit(() -> {
                    together.await(10, TimeUnit.SECONDS);
                    return queue.claimNext();
                }));
            }
            List<Long> claimed = new ArrayList<>();
            for (Future<Optional<AiJob>> claim : claims) {
                claim.get(20, TimeUnit.SECONDS).ifPresent(job -> claimed.add(job.id()));
            }
            assertThat(claimed).as("%d번째", round).containsExactlyInAnyOrderElementsOf(oldest);
        }
    }

    @Test
    @DisplayName("같은 공간의 작업 두 개를 함께 처리 중으로 두는 것은 DB 가 막는다")
    void databaseRejectsSecondRunningJobInScope() {
        waiting("ALL");
        AiJob second = waiting("ALL");
        queue.claimNext().orElseThrow();
        assertThatThrownBy(() -> jdbc.update("update ai_job set status = 'PROCESSING' where job_id = ?", second.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("처리하던 서버가 죽으면 끝낸 문서는 건너뛰고 남은 문서부터 이어간다")
    void resumesFromUnfinishedDocument() throws Exception {
        Document first = uploaded("첫째.md");
        Document second = uploaded("둘째.md");
        waiting("ALL", first, second);
        AiJob claimed = queue.claimNext().orElseThrow();
        doAnswer(invocation -> {
            WikiTransformationRequest request = invocation.getArgument(0);
            if (request.documentId().equals(second.id().toString())) {
                throw new ServerDied();
            }
            return transformed(request);
        }).when(aiClient).transformWiki(any());
        assertThatThrownBy(() -> worker.parse(claimed)).isInstanceOf(ServerDied.class);
        assertThat(documents.findById(second.id()).orElseThrow().status()).isEqualTo(DocumentStatus.PROCESSING);
        assertThat(queue.recoverAbandoned()).as("임대가 남은 작업은 건드리지 않는다").isZero();

        doAnswer(invocation -> transformed(invocation.getArgument(0))).when(aiClient).transformWiki(any());
        letLeaseExpire(claimed);
        assertThat(queue.recoverAbandoned()).isEqualTo(1);
        worker.parse(queue.claimNext().orElseThrow());

        AiJob finished = jobs.findById(claimed.id()).orElseThrow();
        assertThat(finished.status()).isEqualTo(AiJobStatus.COMPLETED);
        assertThat(finished.attempt()).isEqualTo(2);
        assertThat(finished.documentResults()).extracting(AiJob.DocumentParseResult::success).containsExactly(true, true);
        assertThat(transformedDocuments).as("위키에 반영된 문서")
                .containsExactly(first.id().toString(), second.id().toString());
    }

    @Test
    @DisplayName("오래 멈췄다 깨어난 작업자는 다른 작업자가 처리 중인 작업에 끼어들어 반영하지 못한다")
    void lateWorkerCannotPublish() throws Exception {
        Document document = uploaded("규정.md");
        waiting("ALL", document);
        CountDownLatch slowIsWaiting = new CountDownLatch(1);
        CountDownLatch wakeSlow = new CountDownLatch(1);
        CountDownLatch newIsWaiting = new CountDownLatch(1);
        CountDownLatch finishNew = new CountDownLatch(1);
        doAnswer(invocation -> answerWhen("늦은 작업자", slowIsWaiting, wakeSlow))
                .doAnswer(invocation -> answerWhen("이어받은 작업자", newIsWaiting, finishNew))
                .when(aiClient).transformWiki(any());
        AiJob slow = queue.claimNext().orElseThrow();
        Future<?> slowRun = threads.submit(() -> worker.parse(slow));
        assertThat(slowIsWaiting.await(10, TimeUnit.SECONDS)).isTrue();

        letLeaseExpire(slow);
        queue.recoverAbandoned();
        AiJob takenOver = queue.claimNext().orElseThrow();
        Future<?> newRun = threads.submit(() -> worker.parse(takenOver));
        assertThat(newIsWaiting.await(10, TimeUnit.SECONDS)).isTrue();

        // 둘 다 자기가 주인이라고 믿는 순간에 늦은 작업자가 먼저 반영하려 한다.
        wakeSlow.countDown();
        assertThatThrownBy(() -> slowRun.get(20, TimeUnit.SECONDS)).hasCauseInstanceOf(AiJobTakenOverException.class);
        assertThat(jobs.findById(slow.id()).orElseThrow().documentResults()).isEmpty();

        finishNew.countDown();
        newRun.get(20, TimeUnit.SECONDS);
        AiJob finished = jobs.findById(slow.id()).orElseThrow();
        assertThat(finished.status()).isEqualTo(AiJobStatus.COMPLETED);
        assertThat(finished.documentResults()).singleElement()
                .satisfies(result -> assertThat(result.summary()).isEqualTo("이어받은 작업자"));
        assertThat(documents.findById(document.id()).orElseThrow().status()).isEqualTo(DocumentStatus.COMPLETED);
    }

    @Test
    @DisplayName("작업을 빼앗긴 작업자는 이어받은 작업자의 임대를 늘리지 못하고, 빼앗긴 것을 안다")
    void lateWorkerCannotRenewLease() throws Exception {
        waiting("ALL", uploaded("규정.md"));
        AiJob slow = queue.claimNext().orElseThrow();
        letLeaseExpire(slow);
        queue.recoverAbandoned();
        assertThat(queue.renew(slow)).as("정리된 뒤 늦은 작업자의 갱신").isFalse();
        AiJob takenOver = queue.claimNext().orElseThrow();
        assertThat(queue.renew(takenOver)).as("이어받은 작업자의 갱신").isTrue();
        letLeaseExpire(takenOver);

        assertThat(queue.renew(slow)).as("이어받은 뒤 늦은 작업자의 갱신").isFalse();
        assertThat(queue.recoverAbandoned()).as("늦은 작업자의 갱신은 무시된다").isEqualTo(1);
    }

    @Test
    @DisplayName("작업을 빼앗긴 작업자는 이어받은 작업자가 쓴 본문 파일을 덮어쓰지 못한다")
    void lateWorkerCannotOverwriteParsedFile() throws Exception {
        Document document = uploaded("규정.md");
        waiting("ALL", document);
        CountDownLatch slowIsParsing = new CountDownLatch(1);
        CountDownLatch wakeSlow = new CountDownLatch(1);
        doAnswer(invocation -> parsedWhen("# 늦은 작업자가 읽은 본문", slowIsParsing, wakeSlow))
                .doAnswer(invocation -> parsedAs("# 이어받은 작업자가 읽은 본문"))
                .when(aiClient).parseSource(any());
        AiJob slow = queue.claimNext().orElseThrow();
        Future<?> slowRun = threads.submit(() -> worker.parse(slow));
        assertThat(slowIsParsing.await(10, TimeUnit.SECONDS)).isTrue();

        letLeaseExpire(slow);
        queue.recoverAbandoned();
        worker.parse(queue.claimNext().orElseThrow());
        assertThat(parsedText(document)).isEqualTo("# 이어받은 작업자가 읽은 본문");

        wakeSlow.countDown();
        assertThatThrownBy(() -> slowRun.get(20, TimeUnit.SECONDS)).hasCauseInstanceOf(AiJobTakenOverException.class);
        assertThat(parsedText(document)).as("위키에 반영된 본문 파일").isEqualTo("# 이어받은 작업자가 읽은 본문");
        assertThat(documents.findById(document.id()).orElseThrow().status()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(transformedDocuments).hasSize(1);
    }

    @Test
    @DisplayName("작업을 빼앗긴 작업자는 이어받은 작업자가 쓴 교체 파일의 본문을 덮어쓰지 못한다")
    void lateWorkerCannotOverwriteReplacementParsedFile() throws Exception {
        Document document = processed("규정.md");
        management.replaceFile(document.id(), new MockMultipartFile(
                "file", "규정_v2.md", "text/markdown", "바뀐 본문".getBytes(StandardCharsets.UTF_8)));
        CountDownLatch slowIsParsing = new CountDownLatch(1);
        CountDownLatch wakeSlow = new CountDownLatch(1);
        doAnswer(invocation -> parsedWhen("# 늦은 작업자가 읽은 본문", slowIsParsing, wakeSlow))
                .doAnswer(invocation -> parsedAs("# 이어받은 작업자가 읽은 본문"))
                .when(aiClient).parseSource(any());
        AiJob slow = queue.claimNext().orElseThrow();
        Future<?> slowRun = threads.submit(() -> worker.parse(slow));
        assertThat(slowIsParsing.await(10, TimeUnit.SECONDS)).isTrue();

        letLeaseExpire(slow);
        queue.recoverAbandoned();
        worker.parse(queue.claimNext().orElseThrow());
        assertThat(documents.findById(document.id()).orElseThrow().originalFileName()).isEqualTo("규정_v2.md");
        assertThat(parsedText(document)).isEqualTo("# 이어받은 작업자가 읽은 본문");

        wakeSlow.countDown();
        assertThatThrownBy(() -> slowRun.get(20, TimeUnit.SECONDS)).hasCauseInstanceOf(AiJobTakenOverException.class);
        assertThat(parsedText(document)).as("위키에 반영된 본문 파일").isEqualTo("# 이어받은 작업자가 읽은 본문");
    }

    @Test
    @DisplayName("취소한 작업을 마무리하다 임대를 잃은 작업자는, 작업이 정리된 뒤에 반영하거나 문서 상태를 바꾸지 못한다")
    void lateWorkerOfCancelledJobCannotPublishAfterRecovery() throws Exception {
        Document document = uploaded("규정.md");
        AiJob cancelled = waiting("ALL", document);
        AiJob next = waiting("ALL", uploaded("공지.md"));
        CountDownLatch slowIsWaiting = new CountDownLatch(1);
        CountDownLatch wakeSlow = new CountDownLatch(1);
        doAnswer(invocation -> {
            cancelService.cancel(cancelled.id());
            return answerWhen("늦은 작업자", slowIsWaiting, wakeSlow);
        }).when(aiClient).transformWiki(any());
        AiJob slow = queue.claimNext().orElseThrow();
        Future<?> slowRun = threads.submit(() -> worker.parse(slow));
        assertThat(slowIsWaiting.await(10, TimeUnit.SECONDS)).isTrue();

        letLeaseExpire(slow);
        queue.recoverAbandoned();
        assertThat(documents.findById(document.id()).orElseThrow().status()).isEqualTo(DocumentStatus.CANCELLED);
        assertThat(queue.claimNext()).as("정리돼 같은 공간의 다음 작업을 집는다").map(AiJob::id).contains(next.id());

        wakeSlow.countDown();
        assertThatThrownBy(() -> slowRun.get(20, TimeUnit.SECONDS)).hasCauseInstanceOf(AiJobTakenOverException.class);
        assertThat(jobs.findById(cancelled.id()).orElseThrow().documentResults()).isEmpty();
        assertThat(documents.findById(document.id()).orElseThrow().status()).isEqualTo(DocumentStatus.CANCELLED);
    }

    @Test
    @DisplayName("처리할 때마다 서버를 죽이는 작업은 세 번 만에 멈추고 문서를 다시 다룰 수 있게 한다")
    void stopsJobThatKeepsKillingWorkers() throws Exception {
        Document document = processed("지울문서.md");
        management.delete(document.id());
        for (int attempt = 1; attempt <= 3; attempt++) {
            AiJob claimed = queue.claimNext().orElseThrow();
            assertThat(claimed.attempt()).isEqualTo(attempt);
            letLeaseExpire(claimed);
            queue.recoverAbandoned();
        }

        AiJob stopped = jobs.findAll().getFirst();
        assertThat(stopped.status()).isEqualTo(AiJobStatus.FAILED);
        assertThat(stopped.removedMarkdown()).as("끝난 작업에 옛 본문을 남기지 않는다").isNull();
        assertThat(queue.claimNext()).isEmpty();
        assertThat(documents.findById(document.id()).orElseThrow().status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(management.delete(document.id()).status()).as("다시 지울 수 있다").isEqualTo("deleting");
    }

    @Test
    @DisplayName("취소한 작업을 마무리하던 서버가 죽어도 문서가 처리 중으로 굳지 않는다")
    void releasesDocumentsOfCancelledJob() throws Exception {
        Document document = uploaded("규정.md");
        waiting("ALL", document);
        AiJob claimed = queue.claimNext().orElseThrow();
        doAnswer(invocation -> {
            cancelService.cancel(claimed.id());
            throw new ServerDied();
        }).when(aiClient).transformWiki(any());
        assertThatThrownBy(() -> worker.parse(claimed)).isInstanceOf(ServerDied.class);

        letLeaseExpire(claimed);
        queue.recoverAbandoned();

        assertThat(jobs.findById(claimed.id()).orElseThrow().status()).isEqualTo(AiJobStatus.CANCELLED);
        assertThat(documents.findById(document.id()).orElseThrow().status()).isEqualTo(DocumentStatus.CANCELLED);
        assertThat(queue.recoverAbandoned()).as("한 번 정리한 작업은 다시 보지 않는다").isZero();
    }

    @Test
    @DisplayName("서버를 다시 켜면 남아 있던 삭제 작업과 처리 중이던 작업을 끝까지 처리하고, 공간이 다르면 함께 처리한다")
    void runnerFinishesLeftoversAndRunsScopesTogether() throws Exception {
        // 이 기능이 생기기 전에 남은 작업: 삭제는 대기로, 추가는 임대 시각 없이 처리 중으로 멈춰 있다.
        Document deleting = processed("지울문서.md");
        management.delete(deleting.id());
        jdbc.update("update ai_job set removed_markdown = null");
        Document interrupted = uploaded("D1", "멈춘문서.md");
        AiJob stuck = waiting("D1", interrupted);
        jdbc.update("update ai_job set status = 'PROCESSING' where job_id = ?", stuck.id());
        Document other = uploaded("D2", "다른공간.md");
        CountDownLatch bothRunning = new CountDownLatch(2);
        doAnswer(invocation -> {
            bothRunning.countDown();
            assertThat(bothRunning.await(10, TimeUnit.SECONDS)).as("두 공간의 작업이 함께 돈다").isTrue();
            return transformed(invocation.getArgument(0));
        }).when(aiClient).transformWiki(any());

        AiJobQueueRunner runner = new AiJobQueueRunner(queue, worker,
                new AiJobQueueProperties(true, 2, Duration.ofMillis(200), Duration.ofMinutes(2)));
        runner.start();
        try {
            runner.launch(waiting("D2", other));
            waitUntil(() -> jobs.findAll().stream().allMatch(job -> job.status() == AiJobStatus.COMPLETED));
        } finally {
            runner.stop();
        }
        assertThat(documents.findById(deleting.id()).orElseThrow().isDeleted()).as("지우기로 한 문서는 「지운 자료」로 간다")
                .isTrue();
        assertThat(documents.findById(interrupted.id()).orElseThrow().status()).isEqualTo(DocumentStatus.COMPLETED);
        assertThat(documents.findById(other.id()).orElseThrow().status()).isEqualTo(DocumentStatus.COMPLETED);
    }

    @Test
    @DisplayName("배포로 서버를 여러 번 다시 켜도 처리하던 작업은 실패로 끝나지 않고 다시 켠 서버가 이어서 처리한다")
    void restartsDoNotUseUpAttempts() throws Exception {
        Document document = uploaded("규정.md");
        waiting("ALL", document);
        AtomicReference<CountDownLatch> release = new AtomicReference<>();
        AtomicReference<CountDownLatch> started = new AtomicReference<>();
        AtomicInteger answered = new AtomicInteger();
        AtomicBoolean dying = new AtomicBoolean(true);
        doAnswer(invocation -> {
            started.get().countDown();
            try {
                assertThat(release.get().await(20, TimeUnit.SECONDS)).isTrue();
                if (dying.get()) {
                    throw new ServerDied();
                }
                return transformed(invocation.getArgument(0));
            } finally {
                answered.incrementAndGet();
            }
        }).when(aiClient).transformWiki(any());

        for (int restart = 1; restart <= AiJobQueueConcurrencyTest.RESTARTS; restart++) {
            started.set(new CountDownLatch(1));
            release.set(new CountDownLatch(1));
            AiJobQueueRunner runner = new AiJobQueueRunner(queue, worker,
                    new AiJobQueueProperties(true, 1, Duration.ofMillis(100), Duration.ofMinutes(2)));
            runner.start();
            assertThat(started.get().await(20, TimeUnit.SECONDS)).as("%d번째 켬", restart).isTrue();
            runner.stop();
            // 꺼지는 서버는 AI 응답을 받기 전에 사라진다.
            int before = answered.get();
            release.get().countDown();
            waitUntil(() -> answered.get() > before);
            TimeUnit.MILLISECONDS.sleep(300);
            // 꺼진 서버가 돌려놓지 못했다면 다음 서버는 임대가 끝난 뒤에 이어받는다.
            letLeaseExpire(jobs.findAll().getFirst());
        }

        dying.set(false);
        started.set(new CountDownLatch(1));
        release.set(new CountDownLatch(0));
        AiJobQueueRunner runner = new AiJobQueueRunner(queue, worker,
                new AiJobQueueProperties(true, 1, Duration.ofMillis(100), Duration.ofMinutes(2)));
        runner.start();
        try {
            waitUntil(() -> jobs.findAll().getFirst().status() != AiJobStatus.WAITING
                    && jobs.findAll().getFirst().status() != AiJobStatus.PROCESSING);
        } finally {
            runner.stop();
        }
        assertThat(jobs.findAll().getFirst().status()).isEqualTo(AiJobStatus.COMPLETED);
        assertThat(documents.findById(document.id()).orElseThrow().status()).isEqualTo(DocumentStatus.COMPLETED);
    }

    private static final int RESTARTS = 3;

    @Test
    @DisplayName("AI 응답이 임대 시간보다 오래 걸려도 살아 있는 작업자의 작업은 빼앗기지 않는다")
    void livingWorkerKeepsItsJob() throws Exception {
        waiting("ALL", uploaded("긴문서.md"));
        doAnswer(invocation -> {
            TimeUnit.SECONDS.sleep(3);
            return transformed(invocation.getArgument(0));
        }).when(aiClient).transformWiki(any());
        AiJobQueueRunner runner = new AiJobQueueRunner(
                new AiJobQueue(jobs, documents, shortLease(), transactionManager), worker, shortLease());
        runner.start();
        try {
            waitUntil(() -> jobs.findAll().getFirst().status() == AiJobStatus.COMPLETED);
        } finally {
            runner.stop();
        }
        assertThat(jobs.findAll().getFirst().attempt()).isEqualTo(1);
        assertThat(transformedDocuments).hasSize(1);
    }

    @Test
    @DisplayName("서버끼리 시계가 임대 시간보다 크게 어긋나도 살아 있는 작업자의 작업을 빼앗지 않는다")
    void clockSkewDoesNotTakeOverLiveJob() throws Exception {
        waiting("ALL", uploaded("규정.md"));

        AiJob claimed = onServerClockOff(SKEW.negated(), queue::claimNext).orElseThrow();
        assertThat(leaseSecondsLeft(claimed)).as("DB 시계로 2분").isBetween(110.0, 120.0);
        assertThat(queue.recoverAbandoned()).as("시계가 늦은 서버가 집은 작업").isZero();

        onServerClockOff(SKEW.negated(), () -> {
            queue.renew(claimed);
            return null;
        });
        assertThat(leaseSecondsLeft(claimed)).as("DB 시계로 2분").isBetween(110.0, 120.0);
        assertThat(queue.recoverAbandoned()).as("시계가 늦은 서버가 늘린 임대").isZero();

        assertThat(onServerClockOff(SKEW, queue::recoverAbandoned)).as("시계가 빠른 서버의 정리").isZero();
        AiJob running = jobs.findById(claimed.id()).orElseThrow();
        assertThat(running.status()).isEqualTo(AiJobStatus.PROCESSING);
        assertThat(running.attempt()).isEqualTo(1);
    }

    @Test
    @DisplayName("시계가 늦은 서버도 임대가 끝난 작업은 바로 이어받는다")
    void slowClockServerRecoversExpiredLease() throws Exception {
        waiting("ALL", uploaded("규정.md"));
        AiJob claimed = queue.claimNext().orElseThrow();
        jdbc.update("""
                update ai_job set lease_expires_at = (clock_timestamp() at time zone 'UTC') - interval '1 minute'
                where job_id = ?
                """, claimed.id());

        assertThat(onServerClockOff(SKEW.negated(), queue::recoverAbandoned)).isEqualTo(1);
        assertThat(jobs.findById(claimed.id()).orElseThrow().status()).isEqualTo(AiJobStatus.WAITING);
    }

    @Test
    @DisplayName("처리 중에 취소한 작업을 작업자가 마무리하는 동안에는 같은 공간의 다음 작업을 집지 않는다")
    void cancelledJobKeepsScopeBusyUntilWorkerLetsGo() throws Exception {
        waiting("ALL", uploaded("규정.md"));
        AiJob next = waiting("ALL", uploaded("공지.md"));
        AiJob claimed = queue.claimNext().orElseThrow();
        List<Optional<AiJob>> claimedWhileFinishing = new ArrayList<>();
        doAnswer(invocation -> {
            cancelService.cancel(claimed.id());
            claimedWhileFinishing.add(queue.claimNext());
            return transformed(invocation.getArgument(0));
        }).when(aiClient).transformWiki(any());

        worker.parse(claimed);

        assertThat(claimedWhileFinishing).as("취소한 작업을 마무리하는 동안").containsExactly(Optional.empty());
        assertThat(queue.claimNext()).as("작업자가 손을 뗀 뒤").map(AiJob::id).contains(next.id());
    }

    @Test
    @DisplayName("취소한 작업을 마무리하던 서버가 죽으면, 정리한 뒤에야 같은 공간의 다음 작업을 집는다")
    void cancelledJobOfDeadWorkerFreesScopeAfterRecovery() throws Exception {
        waiting("ALL", uploaded("규정.md"));
        AiJob next = waiting("ALL", uploaded("공지.md"));
        AiJob claimed = queue.claimNext().orElseThrow();
        doAnswer(invocation -> {
            cancelService.cancel(claimed.id());
            throw new ServerDied();
        }).when(aiClient).transformWiki(any());
        assertThatThrownBy(() -> worker.parse(claimed)).isInstanceOf(ServerDied.class);

        assertThat(queue.claimNext()).as("죽은 작업자의 임대가 남아 있는 동안").isEmpty();

        letLeaseExpire(claimed);
        queue.recoverAbandoned();

        assertThat(queue.claimNext()).as("정리한 뒤").map(AiJob::id).contains(next.id());
    }

    /**
     * 시계가 {@code offset} 만큼 어긋난 서버에서 합니다. 이 스레드에서만 JVM 시계({@link Instant#now()})가 어긋나고
     * DB 시계는 그대로다.
     */
    private static <T> T onServerClockOff(Duration offset, Supplier<T> action) {
        try (MockedStatic<Instant> clock = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
            clock.when(Instant::now).thenAnswer(invocation -> Clock.offset(Clock.systemUTC(), offset).instant());
            return action.get();
        }
    }

    private static AiJobQueueProperties shortLease() {
        return new AiJobQueueProperties(true, 2, Duration.ofMillis(100), Duration.ofSeconds(1));
    }

    /** JVM 이 갑자기 꺼진 것을 흉내 냅니다. 작업자가 실패로 기록할 틈이 없도록 Exception 이 아니라 Error 로 던진다. */
    private static final class ServerDied extends Error {
    }

    private double leaseSecondsLeft(AiJob job) {
        return jdbc.queryForObject("""
                select extract(epoch from lease_expires_at - (clock_timestamp() at time zone 'UTC'))
                from ai_job where job_id = ?
                """, Double.class, job.id());
    }

    private void letLeaseExpire(AiJob job) {
        jdbc.update("update ai_job set lease_expires_at = lease_expires_at - interval '1 day' where job_id = ?", job.id());
    }

    private SourceParseResponse parsed(SourceParseRequest request) {
        return new SourceParseResponse("parse", SourceType.WIKI, request.sourceId(), "# 본문", List.of());
    }

    private WikiTransformationResponse transformed(WikiTransformationRequest request) {
        transformedDocuments.add(request.documentId());
        return new WikiTransformationResponse("반영했습니다", List.of(), List.of(), List.of(), List.of());
    }

    private static SourceParseResponse parsedAs(String markdown) {
        return new SourceParseResponse("parse", SourceType.WIKI, "source", markdown, List.of());
    }

    private static SourceParseResponse parsedWhen(String markdown, CountDownLatch waiting, CountDownLatch go)
            throws InterruptedException {
        waiting.countDown();
        assertThat(go.await(20, TimeUnit.SECONDS)).isTrue();
        return parsedAs(markdown);
    }

    private String parsedText(Document document) throws IOException {
        return sourceFiles.readText(documents.findById(document.id()).orElseThrow().parsedPath());
    }

    private static WikiTransformationResponse answerWhen(String summary, CountDownLatch waiting, CountDownLatch go)
            throws InterruptedException {
        waiting.countDown();
        assertThat(go.await(20, TimeUnit.SECONDS)).isTrue();
        return new WikiTransformationResponse(summary, List.of(), List.of(), List.of(), List.of());
    }

    private Document uploaded(String name) throws IOException {
        return uploaded("ALL", name);
    }

    private Document uploaded(String scopeKey, String name) throws IOException {
        long categoryId = documentCategories.findAllByScopeKeyOrderByNameAsc(scopeKey).stream().findFirst()
                .orElseGet(() -> documentCategories.save(DocumentCategory.create(scopeKey, "규정", null))).id();
        Document document = documents.save(
                Document.uploaded(1L, categoryId, scopeKey, name, "pending", "text/markdown", 20).approveOnUpload());
        document.changeOriginalPath(sourceFiles.storeOriginal(scopeKey, document.id(), new MockMultipartFile(
                "file", name, "text/markdown", "본문".getBytes(StandardCharsets.UTF_8))));
        return documents.save(document);
    }

    private Document processed(String name) throws IOException {
        Document document = uploaded(name);
        document.startParsing();
        document.completeParsing(sourceFiles.storeParsedMarkdown("ALL", document.id(), "# 본문"));
        document.completeProcessing(List.of());
        return documents.save(document);
    }

    private AiJob waiting(String scopeKey, Document... targets) {
        return jobs.save(AiJob.waiting(1L, scopeKey, scopeKey + "/jobs/test",
                Arrays.stream(targets).map(Document::id).toList()));
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            if (condition.getAsBoolean()) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(100);
        }
        throw new AssertionError("20초 안에 끝나지 않았습니다");
    }
}
