package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentVersion;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.DocumentVersionRepository;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import java.io.IOException;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 공간에 든 자료와 위키를 모두 지웁니다. 파일은 DB 삭제가 확정된 뒤에 지운다. */
@Component
public class SpaceContentEraser {

    private static final Logger log = LoggerFactory.getLogger(SpaceContentEraser.class);

    private final DocumentRepository documentRepository;
    private final DocumentVersionRepository documentVersionRepository;
    private final DocumentCategoryRepository documentCategoryRepository;
    private final DocumentEraser documentEraser;
    private final AiJobRepository aiJobRepository;
    private final WikiRepository wikiRepository;
    private final WikiCategoryRepository wikiCategoryRepository;
    private final WikiFileStorage wikiFileStorage;
    private final PublicationFileCleanup fileCleanup;

    public SpaceContentEraser(
            DocumentRepository documentRepository,
            DocumentVersionRepository documentVersionRepository,
            DocumentCategoryRepository documentCategoryRepository,
            DocumentEraser documentEraser,
            AiJobRepository aiJobRepository,
            WikiRepository wikiRepository,
            WikiCategoryRepository wikiCategoryRepository,
            WikiFileStorage wikiFileStorage,
            PublicationFileCleanup fileCleanup
    ) {
        this.documentRepository = documentRepository;
        this.documentVersionRepository = documentVersionRepository;
        this.documentCategoryRepository = documentCategoryRepository;
        this.documentEraser = documentEraser;
        this.aiJobRepository = aiJobRepository;
        this.wikiRepository = wikiRepository;
        this.wikiCategoryRepository = wikiCategoryRepository;
        this.wikiFileStorage = wikiFileStorage;
        this.fileCleanup = fileCleanup;
    }

    /** 외래 키가 있는 자식부터 지우고 단계마다 flush 해 실제 DB 삭제 순서를 고정합니다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void eraseAll(WikiScope scope) {
        String scopeKey = scope.scopeKey();
        documentEraser.deleteFilesAfterCommit(Stream.of(
                documentRepository.findByScopeKey(scopeKey).stream().flatMap(SpaceContentEraser::pathsOf),
                documentVersionRepository.findAllInScope(scopeKey).stream().flatMap(SpaceContentEraser::pathsOf),
                replacementFilesOf(scopeKey)
        ).flatMap(paths -> paths).distinct().toList());
        deleteWikiFilesAfterCommit(Stream.concat(
                wikiRepository.findAllByScopeKey(scopeKey).stream().map(Wiki::wikiPath),
                Stream.of(scope.indexPath())
        ).toList());

        documentVersionRepository.deleteAllInScope(scopeKey);
        documentRepository.deleteAllByScopeKey(scopeKey);
        // 이 공간에서 빼지 못했다고 적어 둔 다른 공간의 자료. 뺄 위키도 없어지므로 적어 둔 본문까지 비운다.
        documentRepository.forgetRemovalsPendingIn(scopeKey);
        documentRepository.flush();
        documentCategoryRepository.deleteAllByScopeKey(scopeKey);
        documentCategoryRepository.flush();
        aiJobRepository.deleteAllByScopeKey(scopeKey);
        aiJobRepository.flush();
        wikiRepository.deleteAllByScopeKey(scopeKey);
        wikiRepository.flush();
        wikiCategoryRepository.deleteAllByScopeKey(scopeKey);
        wikiCategoryRepository.flush();
    }

    /**
     * 교체 작업이 만든 후보 파일입니다. 실패해 다시 시도를 기다리던 후보는 자료·버전 행에 없고 작업만 가리킨다.
     * 반영된 후보의 교체 안내(.properties)도 함께 지운다.
     */
    private Stream<String> replacementFilesOf(String scopeKey) {
        return aiJobRepository.findAllByScopeKey(scopeKey).stream()
                .filter(job -> job.documentIds().size() == 1
                        && DocumentReplacement.isReplacement(job, job.documentIds().getFirst()))
                .map(AiJob::workspacePath)
                .flatMap(path -> Stream.of(
                        path, DocumentReplacement.parsedPathOf(path), DocumentReplacement.manifestPathOf(path)));
    }

    private static Stream<String> pathsOf(Document document) {
        return Stream.of(document.originalPath(), document.parsedPath() == null ? "" : document.parsedPath());
    }

    private static Stream<String> pathsOf(DocumentVersion version) {
        return Stream.of(version.originalPath(), version.parsedPath() == null ? "" : version.parsedPath());
    }

    private void deleteWikiFilesAfterCommit(List<String> paths) {
        // 자료 파일처럼 커밋 전에 정리 목록에 적어, 커밋 뒤 지우지 못하거나 서버가 꺼져도 남지 않게 한다.
        fileCleanup.retireOrFail(paths);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (String path : paths) {
                    try {
                        wikiFileStorage.deleteWikiMarkdown(path);
                    } catch (IOException | RuntimeException exception) {
                        log.warn("위키 파일 삭제 실패(정리 작업이 나중에 다시 지운다): {}", path);
                    }
                }
            }
        });
    }
}
