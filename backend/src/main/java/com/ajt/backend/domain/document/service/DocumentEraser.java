package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentVersion;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.DocumentVersionRepository;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 문서를 옛 버전까지 함께 지웁니다.
 *
 * <p>파일은 되돌릴 수 없으므로 행 삭제가 커밋된 뒤에 지운다. 먼저 지우면 롤백됐을 때 DB 에는 문서가 있는데
 * 파일만 없는 상태가 된다.
 */
@Component
public class DocumentEraser {

    private static final Logger log = LoggerFactory.getLogger(DocumentEraser.class);

    private final DocumentRepository documentRepository;
    private final DocumentVersionRepository versionRepository;
    private final DocumentFileStorage fileStorage;

    public DocumentEraser(
            DocumentRepository documentRepository,
            DocumentVersionRepository versionRepository,
            DocumentFileStorage fileStorage
    ) {
        this.documentRepository = documentRepository;
        this.versionRepository = versionRepository;
        this.fileStorage = fileStorage;
    }

    void erase(Document document) {
        List<String> paths = new ArrayList<>();
        paths.add(document.originalPath());
        paths.add(document.parsedPath());
        List<DocumentVersion> versions = versionRepository.findAllByDocumentIdOrderByVersionNoAsc(document.id());
        for (DocumentVersion version : versions) {
            paths.add(version.originalPath());
            paths.add(version.parsedPath());
        }
        versionRepository.deleteAllInBatch(versions);
        documentRepository.delete(document);
        documentRepository.flush();
        deleteFilesAfterCommit(paths);
    }

    void deleteFilesAfterCommit(List<String> paths) {
        List<String> existing = paths.stream().filter(Objects::nonNull).filter(path -> !path.isBlank()).toList();
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            existing.forEach(this::deleteQuietly);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                existing.forEach(DocumentEraser.this::deleteQuietly);
            }
        });
    }

    private void deleteQuietly(String path) {
        try {
            fileStorage.delete(path);
        } catch (IOException exception) {
            log.warn("원본문서 파일 삭제 실패(무시하고 진행): {}", path);
        }
    }
}
