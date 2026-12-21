package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.activity.ActivityAction;
import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentVersion;
import com.ajt.backend.domain.document.model.VersionRetention;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.DocumentVersionRepository;
import com.ajt.backend.domain.document.repository.VersionRetentionRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 보관 설정을 넘긴 옛 버전의 파일을 하루에 한 번 지웁니다. 누가 언제 올렸는지는 남는다.
 *
 * <p>자료 하나씩 따로 커밋한다. 하나가 실패해도 나머지는 정리하고, 문서를 오래 잠그지 않는다.
 */
@Component
public class VersionFileCleanup {

    private static final Logger log = LoggerFactory.getLogger(VersionFileCleanup.class);

    private final VersionRetentionRepository retentionRepository;
    private final DocumentRepository documentRepository;
    private final DocumentVersionRepository versionRepository;
    private final DocumentEraser eraser;
    private final ActivityLogService activityLog;
    private final TransactionTemplate transaction;

    public VersionFileCleanup(
            VersionRetentionRepository retentionRepository,
            DocumentRepository documentRepository,
            DocumentVersionRepository versionRepository,
            DocumentEraser eraser,
            ActivityLogService activityLog,
            PlatformTransactionManager transactionManager
    ) {
        this.retentionRepository = retentionRepository;
        this.documentRepository = documentRepository;
        this.versionRepository = versionRepository;
        this.eraser = eraser;
        this.activityLog = activityLog;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    // 새벽 시각으로 정하면 밤에 꺼 두는 서버에서는 한 번도 돌지 않는다. 켜진 뒤로 센다.
    @Scheduled(initialDelayString = "PT1H", fixedDelayString = "PT24H")
    void cleanUpDaily() {
        int removed = cleanUp();
        if (removed > 0) {
            log.info("보관 설정에 따라 옛 버전 파일 {}개를 지웠습니다", removed);
        }
    }

    /** @return 지운 버전의 수 */
    public int cleanUp() {
        VersionRetention retention = retentionRepository.find().orElse(null);
        if (retention == null || retention.keepCount() == null) {
            return 0;
        }
        int removed = 0;
        for (long documentId : versionRepository.findDocumentIdsWithExpiredFiles(
                retention.keepCount(), VersionRetentionService.cleanupCutoff(retention, Instant.now()))) {
            try {
                removed += transaction.execute(status -> cleanUp(documentId));
            } catch (RuntimeException exception) {
                log.warn("문서 {}의 옛 버전을 정리하지 못했습니다. 다음에 다시 합니다", documentId, exception);
            }
        }
        return removed;
    }

    /**
     * 설정 → 문서 → 버전 순서로 잠급니다. 설정을 다시 읽어, 그사이 「모두 보관」으로 바뀌었으면 지우지 않는다.
     * 문서를 먼저 잠그므로 되돌리기나 공간 삭제와 겹쳐도 한 쪽씩 처리된다.
     */
    private int cleanUp(long documentId) {
        VersionRetention retention = retentionRepository.findForShare().orElse(null);
        if (retention == null || retention.keepCount() == null) {
            return 0;
        }
        Document document = documentRepository.findByIdForUpdate(documentId).orElse(null);
        if (document == null) {
            return 0;
        }
        List<DocumentVersion> expired = versionRepository.findAllById(versionRepository.findExpiredIds(
                        documentId, retention.keepCount(), VersionRetentionService.cleanupCutoff(retention, Instant.now())))
                .stream()
                .sorted(Comparator.comparingInt(DocumentVersion::versionNo))
                .toList();
        if (expired.isEmpty()) {
            return 0;
        }
        List<String> paths = new ArrayList<>();
        for (DocumentVersion version : expired) {
            version.markFileRemoved();
            paths.add(version.originalPath());
            paths.add(version.parsedPath());
        }
        activityLog.record(retention.updatedBy(), ActivityAction.DOCUMENT_VERSIONS_CLEANED,
                document.scopeKey(), document.originalFileName(), describe(expired));
        eraser.deleteFilesAfterCommit(paths);
        return expired.size();
    }

    private static String describe(List<DocumentVersion> removed) {
        int first = removed.getFirst().versionNo();
        int last = removed.getLast().versionNo();
        return first == last
                ? "자동 정리: %d번째 버전의 파일을 지움".formatted(first)
                : "자동 정리: %d~%d번째 버전의 파일 %d개를 지움".formatted(first, last, removed.size());
    }
}
