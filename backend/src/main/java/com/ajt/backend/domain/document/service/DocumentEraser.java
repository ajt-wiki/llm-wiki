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
 * 파일만 없는 상태가 된다. 커밋한 뒤 지우지 못하거나 그 사이 서버가 꺼져도 남지 않게, 지울 파일은 커밋 전에
 * 정리 목록({@link PublicationFileCleanup})에 먼저 적는다.
 */
@Component
public class DocumentEraser {

    private static final Logger log = LoggerFactory.getLogger(DocumentEraser.class);

    private final DocumentRepository documentRepository;
    private final DocumentVersionRepository versionRepository;
    private final DocumentFileStorage fileStorage;
    private final PublicationFileCleanup fileCleanup;

    public DocumentEraser(
            DocumentRepository documentRepository,
            DocumentVersionRepository versionRepository,
            DocumentFileStorage fileStorage,
            PublicationFileCleanup fileCleanup
    ) {
        this.documentRepository = documentRepository;
        this.versionRepository = versionRepository;
        this.fileStorage = fileStorage;
        this.fileCleanup = fileCleanup;
    }

    /** 문서 행과 옛 버전 행을 지우고, 파일은 커밋된 뒤에 지운다. 호출하는 쪽이 트랜잭션을 연다. */
    public void erase(Document document) {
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
        // 정리 작업은 DB 가 더는 가리키지 않는 파일만 지운다. 롤백되면 행이 그대로 가리키므로 남는다.
        fileCleanup.retireOrFail(existing);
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

    /**
     * 커밋되면 더는 가리키지 않을 파일을 정리 목록에 적습니다. 바로 지우지 않아 옛 경로를 읽던 요청은 끝까지 읽고,
     * 정리 작업이 한 시간 뒤 DB 가 가리키지 않을 때 지운다. 롤백되면 행이 그대로 가리키므로 남는다.
     */
    void retire(List<String> paths) {
        fileCleanup.retireOrFail(paths.stream().filter(Objects::nonNull).filter(path -> !path.isBlank()).toList());
    }

    private void deleteQuietly(String path) {
        try {
            fileStorage.delete(path);
        } catch (IOException exception) {
            log.warn("원본문서 파일 삭제 실패(정리 작업이 나중에 다시 지운다): {}", path);
        }
    }
}
