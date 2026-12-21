package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 대기열의 작업을 꺼내 처리하는 작업자들을 돌립니다.
 *
 * <p>작업을 쌓은 서버는 커밋하자마자 작업자를 깨운다. 깨우는 신호는 잃어버려도 된다 — 주기적으로 대기열을
 * 다시 보므로 늦어질 뿐 사라지지 않는다.
 */
@Component
public class AiJobQueueRunner implements DocumentParseJobLauncher, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(AiJobQueueRunner.class);

    private final AiJobQueue queue;
    private final DocumentParseWorker worker;
    private final AiJobQueueProperties properties;
    private final Semaphore idleWorkers;
    private final Map<Long, AiJob> held = new ConcurrentHashMap<>();

    private volatile boolean running;
    private ExecutorService workers;
    private ScheduledExecutorService clock;

    public AiJobQueueRunner(AiJobQueue queue, DocumentParseWorker worker, AiJobQueueProperties properties) {
        this.queue = queue;
        this.worker = worker;
        this.properties = properties;
        this.idleWorkers = new Semaphore(properties.workers());
    }

    @Override
    public void launch(AiJob job) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            wake();
            return;
        }
        // 커밋하기 전에는 다른 작업자의 눈에 보이지 않는다.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                wake();
            }
        });
    }

    @Override
    public void start() {
        if (running || !properties.enabled()) {
            return;
        }
        workers = Executors.newFixedThreadPool(properties.workers(), daemon("ai-job-worker-"));
        clock = Executors.newSingleThreadScheduledExecutor(daemon("ai-job-clock-"));
        running = true;
        clock.scheduleWithFixedDelay(
                this::checkQueue, 0, properties.pollInterval().toMillis(), TimeUnit.MILLISECONDS);
        clock.scheduleWithFixedDelay(this::renewLeases,
                properties.renewInterval().toMillis(), properties.renewInterval().toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * 새 작업을 집지 않습니다. 처리 중인 작업은 AI 응답이 몇 분씩 걸려 기다리지 않고 대기로 돌려놓는다 — 다른 서버나
     * 다시 켜진 이 서버가 바로 이어받는다. 배포로 다시 켠 것은 시도 횟수에 세지 않는다. 돌려놓지 못한 작업은
     * 임대가 끝나면 이어받는다.
     */
    @Override
    public void stop() {
        if (!running) {
            return;
        }
        running = false;
        clock.shutdownNow();
        workers.shutdown();
        for (AiJob job : held.values()) {
            try {
                if (queue.handBack(job)) {
                    log.info("서버가 꺼져 처리하던 AI 작업을 대기로 돌려놓습니다: jobId={}", job.id());
                }
            } catch (RuntimeException exception) {
                log.warn("처리하던 AI 작업을 돌려놓지 못했습니다. 임대가 끝나면 이어받습니다: jobId={}", job.id(), exception);
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void wake() {
        if (!running || !idleWorkers.tryAcquire()) {
            return;
        }
        try {
            workers.execute(this::drain);
        } catch (RejectedExecutionException stopping) {
            // 서버가 꺼지는 중이다. 작업은 대기열에 남아 있으므로 요청까지 실패시키지 않는다.
            idleWorkers.release();
        }
    }

    private void drain() {
        try {
            while (running) {
                Optional<AiJob> next = queue.claimNext();
                if (next.isEmpty()) {
                    return;
                }
                run(next.get());
            }
        } catch (RuntimeException exception) {
            log.warn("AI 작업 대기열을 읽지 못했습니다. 잠시 뒤 다시 확인합니다", exception);
        } finally {
            idleWorkers.release();
        }
    }

    private void run(AiJob job) {
        held.put(job.id(), job);
        try {
            worker.parse(job);
        } catch (AiJobTakenOverException takenOver) {
            log.warn("다른 작업자가 이어받은 AI 작업이라 반영하지 않고 멈춥니다: jobId={}", job.id());
        } catch (RuntimeException exception) {
            // 상태를 남기지 못할 만큼 실패했다(예: DB 끊김). 임대가 끝나면 처음부터가 아니라 남은 문서부터 다시 한다.
            log.error("AI 작업을 마치지 못했습니다. 임대가 끝나면 다시 처리합니다: jobId={}", job.id(), exception);
        } finally {
            held.remove(job.id());
        }
    }

    private void checkQueue() {
        try {
            queue.recoverAbandoned();
            for (int i = 0; i < properties.workers(); i++) {
                wake();
            }
        } catch (RuntimeException exception) {
            log.warn("AI 작업 대기열을 확인하지 못했습니다. 잠시 뒤 다시 확인합니다", exception);
        }
    }

    private void renewLeases() {
        for (AiJob job : held.values()) {
            try {
                if (!queue.renew(job)) {
                    // 더 늘려도 소용없다. 작업자는 다음 AI 호출이나 파일 쓰기 전에 주인인지 다시 보고 멈춘다.
                    held.remove(job.id(), job);
                    log.warn("AI 작업의 임대를 늘리지 못했습니다. 끝났거나 다른 작업자가 이어받은 작업이라 더 늘리지 않습니다: jobId={}",
                            job.id());
                }
            } catch (RuntimeException exception) {
                log.warn("AI 작업의 임대를 늘리지 못했습니다: jobId={}", job.id(), exception);
            }
        }
    }

    private static ThreadFactory daemon(String prefix) {
        return Thread.ofPlatform().daemon().name(prefix, 1).factory();
    }
}
