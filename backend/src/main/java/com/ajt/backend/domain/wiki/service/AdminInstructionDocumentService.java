package com.ajt.backend.domain.wiki.service;

import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.service.DocumentEraser;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * AI 로 위키를 고칠 때 관리자의 지시를 근거 자료로 남깁니다.
 *
 * <p>AI 가 그 자료를 근거로 달아야 하므로 AI 를 부르기 전에 만들어 커밋한다. 고치지 못하고 끝나면
 * {@link #discard} 로 지운다 — 승인된 자료라 남겨 두면 모든 구성원의 자료 목록과 위키의 근거에 보인다.
 */
@Service
public class AdminInstructionDocumentService {

    private static final Logger log = LoggerFactory.getLogger(AdminInstructionDocumentService.class);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter FILE_TIMESTAMP_FORMATTER =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");
    private static final DateTimeFormatter MARKDOWN_TIMESTAMP_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final WikiRepository wikiRepository;
    private final DocumentRepository documentRepository;
    private final DocumentCategoryRepository documentCategoryRepository;
    private final DocumentFileStorage fileStorage;
    private final WikiScopeRepository wikiScopeRepository;
    private final DocumentEraser documentEraser;

    public AdminInstructionDocumentService(
            WikiRepository wikiRepository,
            DocumentRepository documentRepository,
            DocumentCategoryRepository documentCategoryRepository,
            DocumentFileStorage fileStorage,
            WikiScopeRepository wikiScopeRepository,
            DocumentEraser documentEraser
    ) {
        this.wikiRepository = wikiRepository;
        this.documentRepository = documentRepository;
        this.documentCategoryRepository = documentCategoryRepository;
        this.fileStorage = fileStorage;
        this.wikiScopeRepository = wikiScopeRepository;
        this.documentEraser = documentEraser;
    }

    /**
     * 지시를 자료로 만들어 위키의 근거에 답니다.
     *
     * <p>위키는 공간 행을 잠근 뒤에 읽는다. 위키 행을 통째로 다시 쓰므로, 읽고 쓰는 사이 다른 관리자의 채팅이 반영되면
     * 고친 본문의 경로와 제목이 옛것으로 되돌아간다. 카테고리를 먼저 잠그는 것은 공간 삭제와 순서(카테고리 → 공간)를
     * 맞춰 서로 기다리다 멈추지 않게 하기 위해서다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public long create(long wikiId, String scopeKey, long adminMemberId, String instruction) {
        DocumentCategory category = documentCategoryRepository
                .findByScopeKeyAndName(scopeKey, DocumentCategory.ADMIN_INSTRUCTION)
                .flatMap(found -> documentCategoryRepository.findByIdForShare(found.id()))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        wikiScopeRepository.findCurrentVersionForUpdate(scopeKey);
        Wiki wiki = wikiRepository.findById(wikiId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));

        var timestamp = Instant.now().atZone(KST);
        String markdownTimestamp = MARKDOWN_TIMESTAMP_FORMATTER.format(timestamp);
        String fileName = "관리자지시-" + FILE_TIMESTAMP_FORMATTER.format(timestamp) + "-w" + wikiId + ".md";
        String markdown = """
                # 관리자 지시

                - 일시: %s (KST)
                - 지시자: member_id=%d
                - 대상 위키: %s (wiki_id=%d)

                ## 지시 내용

                > %s
                """.formatted(markdownTimestamp, adminMemberId, wiki.title(), wikiId, instruction);

        Document uploaded = Document.uploaded(
                adminMemberId,
                category.id(),
                wiki.scopeKey(),
                fileName,
                "pending",
                "text/markdown",
                markdown.getBytes(StandardCharsets.UTF_8).length
        );
        // 지시한 공간 관리자가 곧 확인한 사람이다.
        uploaded.approveOnUpload();
        Document document = documentRepository.save(uploaded);

        List<String> storedPaths = List.of(
                "wiki/" + wiki.scopeKey() + "/sources/" + document.id() + "/original.md",
                "wiki/" + wiki.scopeKey() + "/sources/" + document.id() + "/parsed.md"
        );
        boolean rollbackCleanupRegistered = registerRollbackCleanup(storedPaths);

        try {
            String originalPath = fileStorage.storeSynthesizedOriginal(wiki.scopeKey(), document.id(), markdown);
            String parsedPath = fileStorage.storeParsedMarkdown(wiki.scopeKey(), document.id(), markdown);
            document.changeOriginalPath(originalPath);
            document.startParsing();
            document.completeParsing(parsedPath);
            document.completeProcessing(List.of(wiki.id()));
            wiki.addDocumentRefs(List.of(document.id()));
            return document.id();
        } catch (IOException exception) {
            if (!rollbackCleanupRegistered) {
                deleteQuietly(storedPaths);
            }
            throw new UncheckedIOException(exception);
        } catch (RuntimeException exception) {
            if (!rollbackCleanupRegistered) {
                deleteQuietly(storedPaths);
            }
            throw exception;
        }
    }

    /**
     * 고치지 못한 지시의 자료를 지웁니다. 위키의 근거 목록에서 걷어내고 행을 지우며, 파일은 정리 목록에 적은 뒤
     * 커밋되면 지운다. 이미 지워졌으면 아무것도 하지 않는다.
     *
     * <p>지울 문서 행을 먼저, 공간 행을 나중에 잠근다. 공간 삭제와 같은 순서(문서 → 카테고리 → 공간)다. 거꾸로 잠그면
     * 공간 삭제가 이 문서를 잠근 채 공간을 기다리고 이쪽은 공간을 잠근 채 문서를 기다려 둘 다 멈춘다.
     *
     * <p>공간 행은 잠가야 한다. 지시 자료는 AI 를 부르기 전에 이미 위키 근거 목록에 들어가 있어({@link #create}) 걷어내야
     * 하는데, 근거 목록을 통째로 다시 쓰므로 위키 반영이 그사이 더한 근거를 덮어쓰지 않게 반영과 같은 공간 행을 잠근다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void discard(long documentId) {
        if (documentRepository.lockForDeletion(documentId).isEmpty()) {
            return;
        }
        Document document = documentRepository.findById(documentId).orElseThrow();
        wikiScopeRepository.findCurrentVersionForUpdate(document.scopeKey());
        wikiRepository.findAllByScopeKey(document.scopeKey()).stream()
                .filter(wiki -> wiki.documentRefs().contains(documentId))
                .forEach(wiki -> wiki.removeDocumentRef(documentId));
        documentEraser.erase(document);
    }

    private boolean registerRollbackCleanup(List<String> storedPaths) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return false;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    deleteQuietly(storedPaths);
                }
            }
        });
        return true;
    }

    private void deleteQuietly(List<String> storedPaths) {
        for (String storedPath : storedPaths) {
            try {
                fileStorage.delete(storedPath);
            } catch (IOException cleanupException) {
                log.warn("롤백된 관리자 지시 파일을 정리하지 못했습니다: {}", storedPath, cleanupException);
            }
        }
    }
}
