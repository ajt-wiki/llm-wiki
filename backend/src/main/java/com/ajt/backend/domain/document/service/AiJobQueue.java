package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code ai_job} 테이블을 대기열로 씁니다. 별도 큐 서버 없이 서버를 껐다 켜도 작업이 이어지고, 작업자가 여럿이어도
 * 한 작업을 둘이 집지 않는다.
 *
 * <p>대기열은 서버가 여러 대여도 맞게 동작하지만, 지금은 서버 한 대로만 운영한다. 파일은 서버의 디스크에, Wiki 조회
 * 허가값과 로그인 시도 횟수는 서버의 메모리에 있어 늘리려면 이것부터 함께 쓰는 곳으로 옮겨야 한다.
 *
 * <ul>
 *   <li>집기: 잠긴 행을 건너뛰며 가장 오래된 작업을 집는다. 같은 공간의 작업은 하나씩만 처리한다.</li>
 *   <li>임대: 집은 작업은 정해진 시간 동안만 내 것이다. 처리하는 동안 {@link #renew} 로 계속 늘린다.</li>
 *   <li>이어받기: 임대가 끝난 작업은 작업자가 사라진 것이므로 다시 대기로 돌린다.</li>
 * </ul>
 *
 * <p>임대 시각은 DB 시계 하나로 정하고 비교한다. 서버 시계를 쓰면 서버끼리 시계가 임대 시간(기본 2분)보다 크게
 * 어긋났을 때, 시계가 빠른 서버는 살아 있는 작업을 이어받고 시계가 늦은 서버는 끝난 임대를 늦게 정리한다.
 */
@Component
@EnableConfigurationProperties(AiJobQueueProperties.class)
public class AiJobQueue {

    /** 처리하다 서버를 죽이는 작업이 끝없이 되살아나지 않게 이만큼만 다시 시도합니다. */
    static final int MAX_ATTEMPTS = 3;
    static final String ABANDONED_REASON = "처리하던 서버가 여러 번 중단되어 작업을 멈췄습니다. 다시 시도해주세요.";

    private static final Logger log = LoggerFactory.getLogger(AiJobQueue.class);
    private static final int RECOVERY_BATCH_SIZE = 20;
    private static final int MAX_CLAIM_CONFLICTS = 10;

    private final AiJobRepository aiJobRepository;
    private final DocumentRepository documentRepository;
    private final AiJobQueueProperties properties;
    private final TransactionTemplate transaction;

    public AiJobQueue(
            AiJobRepository aiJobRepository,
            DocumentRepository documentRepository,
            AiJobQueueProperties properties,
            PlatformTransactionManager transactionManager
    ) {
        this.aiJobRepository = aiJobRepository;
        this.documentRepository = documentRepository;
        this.properties = properties;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * 다음 작업을 집습니다. 처리할 수 있는 작업이 없으면 비어 있습니다.
     *
     * <p>두 작업자가 같은 공간의 서로 다른 작업을 동시에 집을 수 있다. 둘 다 "처리 중인 작업이 없다"고 읽은
     * 뒤이기 때문이다. 이때는 DB 의 부분 유니크 인덱스가 나중에 온 쪽을 거절하고, 거절된 쪽은 다른 공간을
     * 찾아 다시 집는다.
     */
    public Optional<AiJob> claimNext() {
        for (int conflicts = 0; conflicts < MAX_CLAIM_CONFLICTS; conflicts++) {
            try {
                return Optional.ofNullable(transaction.execute(status -> claimOldest()));
            } catch (DataIntegrityViolationException scopeTaken) {
                log.debug("같은 공간을 다른 작업자가 먼저 집어 다시 찾습니다");
            }
        }
        return Optional.empty();
    }

    private AiJob claimOldest() {
        List<AiJob> claimable = aiJobRepository.findClaimableForUpdate(Limit.of(1));
        if (claimable.isEmpty()) {
            return null;
        }
        AiJob job = claimable.getFirst();
        job.claim(leaseEnd());
        return aiJobRepository.saveAndFlush(job);
    }

    /**
     * 처리 중인 작업의 임대를 늘립니다.
     *
     * @return 늘리지 못했으면 {@code false}. 이제 내 작업이 아니다 — 임대가 끝나 정리됐거나, 다른 작업자가 이어받았거나,
     *         이미 손을 뗐다
     */
    public boolean renew(AiJob claimed) {
        Integer renewed = transaction.execute(status ->
                aiJobRepository.renewLease(claimed.id(), claimed.attempt(), leaseEnd()));
        return renewed != null && renewed > 0;
    }

    /**
     * 서버가 꺼지기 전에 처리하던 작업을 대기로 돌려놓습니다. 다시 켠 서버나 다른 서버가 임대를 기다리지 않고 바로
     * 이어받고, 시도 횟수에도 세지 않는다. 그 사이 손을 뗀 작업이면 아무것도 하지 않는다.
     *
     * <p>아직 AI 응답을 기다리던 작업자가 응답을 받아도 주인이 아니라서 반영하지 못한다(임대를 비운다).
     *
     * @return 돌려놓았으면 {@code true}
     */
    public boolean handBack(AiJob claimed) {
        return Boolean.TRUE.equals(transaction.execute(status -> aiJobRepository.findByIdForUpdate(claimed.id())
                .filter(job -> job.isHeldBy(claimed) && job.status() == AiJobStatus.PROCESSING)
                .map(job -> {
                    List<Document> documents = documentRepository.findAllById(job.documentIds()).stream()
                            .filter(document -> job.scopeKey().equals(document.scopeKey()))
                            .toList();
                    documents.forEach(Document::resetInterrupted);
                    job.handBack();
                    documentRepository.saveAll(documents);
                    aiJobRepository.save(job);
                    return true;
                })
                .orElse(false)));
    }

    /**
     * 임대가 끝난 작업을 정리합니다.
     *
     * @return 다시 대기로 돌리거나 실패로 마감한 작업 수
     */
    public int recoverAbandoned() {
        return transaction.execute(status -> {
            List<AiJob> abandoned =
                    aiJobRepository.findAbandonedForUpdate(aiJobRepository.databaseNow(), Limit.of(RECOVERY_BATCH_SIZE));
            abandoned.forEach(this::recover);
            return abandoned.size();
        });
    }

    private void recover(AiJob job) {
        List<Document> documents = documentRepository.findAllById(job.documentIds());
        if (job.status() == AiJobStatus.CANCELLED || job.abandonedAttempts() >= MAX_ATTEMPTS) {
            // 옛 공간에서 빼던 자료는 새 공간의 작업이 맡고 있다. 멈추면 빼지 못했다고 적고 상태는 그대로 둔다.
            documents = documents.stream()
                    .filter(document -> !PendingRemovals.recordIfMovedAway(documentRepository, job, document))
                    .toList();
        } else {
            // 다시 대기로 돌리는 작업이다. 옮겨 간 자료의 상태는 새 공간의 작업 것이라 되돌리지 않는다.
            documents = documents.stream()
                    .filter(document -> job.scopeKey().equals(document.scopeKey()))
                    .toList();
        }
        if (job.status() == AiJobStatus.CANCELLED) {
            // 취소한 뒤 마무리하던 문서만 남았다. 이어서 처리하지 않고 취소로 끝낸다.
            documents.stream().filter(AiJobQueue::isHalfDone).forEach(document -> {
                document.resetInterrupted();
                document.cancel();
            });
            documents.forEach(Document::stopDeleting);
            job.release();
        } else if (job.abandonedAttempts() >= MAX_ATTEMPTS) {
            documents.forEach(document -> failAbandoned(job, document));
            job.fail(ABANDONED_REASON);
            log.error("작업자가 {}번 사라져 AI 작업을 멈춥니다: jobId={}, scopeKey={}",
                    job.attempt(), job.id(), job.scopeKey());
        } else {
            documents.forEach(Document::resetInterrupted);
            job.requeue();
            log.warn("작업자가 사라진 AI 작업을 다시 대기로 돌립니다: jobId={}, scopeKey={}, {}번째 시도까지 함",
                    job.id(), job.scopeKey(), job.attempt());
        }
        documentRepository.saveAll(documents);
        aiJobRepository.save(job);
    }

    private static boolean isHalfDone(Document document) {
        return document.status() == DocumentStatus.PARSING || document.status() == DocumentStatus.PROCESSING;
    }

    private static void failAbandoned(AiJob job, Document document) {
        if (document.status() == DocumentStatus.UPLOADED && DocumentReplacement.isReplacement(job, document.id())) {
            document.failReplace(ABANDONED_REASON);
        } else {
            document.failInterrupted(ABANDONED_REASON);
        }
    }

    private Instant leaseEnd() {
        return aiJobRepository.databaseNow().plus(properties.lease());
    }
}
