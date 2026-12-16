package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.global.error.BusinessException;
import java.io.UncheckedIOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 내용 값을 기록하기 전에 올라온 자료의 값을 채웁니다. 다 채우면 할 일이 없으므로 켤 때마다 불러도 된다.
 *
 * <p>같은 파일이 이미 여러 개면 먼저 올린 것만 채운다. 어느 쪽을 지울지는 위키에 영향을 주므로 사람이 정한다.
 */
@Component
public class DocumentContentHashBackfill {

    private static final Logger log = LoggerFactory.getLogger(DocumentContentHashBackfill.class);

    private final DocumentRepository documentRepository;
    private final DocumentFileStorage fileStorage;
    private final DocumentDuplicates duplicates;
    private final TransactionTemplate transaction;

    public DocumentContentHashBackfill(
            DocumentRepository documentRepository,
            DocumentFileStorage fileStorage,
            DocumentDuplicates duplicates,
            PlatformTransactionManager transactionManager
    ) {
        this.documentRepository = documentRepository;
        this.fileStorage = fileStorage;
        this.duplicates = duplicates;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** @return 값을 채운 자료 수 */
    public int fillMissing() {
        int filled = 0;
        for (long documentId : documentRepository.findIdsWithoutContentHash()) {
            try {
                if (Boolean.TRUE.equals(transaction.execute(status -> fill(documentId)))) {
                    filled++;
                }
            } catch (BusinessException duplicate) {
                log.warn("같은 파일이 이미 있는 자료입니다: documentId={}, {}", documentId, duplicate.getMessage());
            } catch (UncheckedIOException exception) {
                log.warn("원본 파일을 읽지 못해 내용 값을 채우지 못했습니다: documentId={}", documentId);
            }
        }
        return filled;
    }

    private boolean fill(long documentId) {
        Document document = documentRepository.findByIdForUpdate(documentId).orElse(null);
        if (document == null || document.contentHash() != null) {
            return false;
        }
        String contentHash = ContentHash.of(fileStorage.load(document.originalPath()));
        if (document.isClassified()) {
            duplicates.requireAbsent(document.scopeKey(), document.originalFileName(), contentHash, documentId);
        }
        document.recordContentHash(contentHash);
        duplicates.saveAndFlush(document);
        return true;
    }
}
