package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.activity.ActivityAction;
import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.model.DocumentVersion;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.DocumentVersionRepository;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.service.WikiTransformationApplier.PreparedPublication;
import com.ajt.backend.domain.wiki.service.WikiTransformationApplier;
import com.ajt.backend.domain.wiki.service.WikiTransformationService.VersionedTransformation;
import com.ajt.backend.global.ai.client.WikiTransformationResponse;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class DocumentWikiTransformationTransactionService {

    private final DocumentRepository documentRepository;
    private final WikiTransformationApplier applier;
    private final WikiRepository wikiRepository;
    private final PublicationFileCleanup fileCleanup;
    private final AiJobProgressRecorder progress;
    private final DocumentVersionRepository versions;
    private final DocumentDuplicates duplicates;
    private final ActivityLogService activityLog;

    @Autowired
    public DocumentWikiTransformationTransactionService(
            DocumentRepository documentRepository,
            WikiTransformationApplier applier,
            WikiRepository wikiRepository,
            PublicationFileCleanup fileCleanup,
            AiJobProgressRecorder progress,
            DocumentVersionRepository versions,
            DocumentDuplicates duplicates,
            ActivityLogService activityLog
    ) {
        this.documentRepository = documentRepository;
        this.applier = applier;
        this.wikiRepository = wikiRepository;
        this.fileCleanup = fileCleanup;
        this.progress = progress;
        this.versions = versions;
        this.duplicates = duplicates;
        this.activityLog = activityLog;
    }

    DocumentWikiTransformationTransactionService(
            DocumentRepository documentRepository,
            WikiTransformationApplier applier
    ) {
        this(documentRepository, applier, null, null, null, null, null, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<Document> startReplacement(AiJob claimed) {
        AiJob job = progress.lockHeld(claimed);
        if (job.status() != AiJobStatus.PROCESSING) {
            job.release();
            return Optional.empty();
        }
        Document document = documentRepository.findByIdForUpdate(job.documentIds().getFirst()).orElse(null);
        if (document == null || document.status() != DocumentStatus.UPLOADED) {
            job.fail("교체 작업을 시작할 수 없는 원본문서 상태입니다.");
            return Optional.empty();
        }
        document.startParsing();
        return Optional.of(document);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean startReplacementTransformation(AiJob claimed, long documentId) {
        AiJob job = progress.lockHeld(claimed);
        if (job.status() != AiJobStatus.PROCESSING) {
            job.release();
            return false;
        }
        documentRepository.findByIdForUpdate(documentId).orElseThrow().startWikiProcessing();
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void failReplacement(AiJob claimed, long documentId, String reason, String stage) {
        String failure = reason == null || reason.isBlank() ? "원본 교체 처리에 실패했습니다." : reason;
        if (failure.codePointCount(0, failure.length()) > 1000) {
            failure = failure.substring(0, failure.offsetByCodePoints(0, 1000));
        }
        AiJob job = progress.lockHeld(claimed);
        if (job.status() != AiJobStatus.PROCESSING) {
            job.release();
            return;
        }
        Document document = documentRepository.findByIdForUpdate(documentId).orElseThrow();
        if (document.status() == DocumentStatus.PARSING) {
            document.failParsing(failure);
        } else if (document.status() == DocumentStatus.PROCESSING) {
            document.failProcessing(failure);
        }
        job.finish(List.of(AiJob.DocumentParseResult.failed(documentId, document.originalFileName(), failure, stage)));
    }

    public PreparedPublication prepareReplacement(String scopeKey, VersionedTransformation transformation) {
        // 준비한 파일은 쓰기 전에 정리 대기열에 적힌다. 대기열은 DB 가 가리키지 않을 때만 지운다.
        return applier.prepareReplacement(scopeKey, transformation.scopeVersion(), transformation.response());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void publishReplacement(
            AiJob claimed, long documentId, String scopeKey, DocumentReplacement replacement, VersionedTransformation transformation,
            PreparedPublication publication
    ) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    applier.discardPreparedReplacement(publication);
                }
            }
        });
        AiJob job = progress.lockHeld(claimed);
        if (job.status() != AiJobStatus.PROCESSING) {
            throw new IllegalStateException("공개할 수 없는 교체 작업 상태입니다.");
        }
        Document document = documentRepository.findByIdForUpdate(documentId).orElseThrow();
        if (!scopeKey.equals(document.scopeKey())
                || !replacement.previousOriginalPath().equals(document.originalPath())
                || !Objects.equals(replacement.previousParsedPath(), document.parsedPath())) {
            throw new IllegalStateException("교체를 준비하는 동안 원본문서가 변경되었습니다.");
        }

        // 옛 파일은 지우지 않고 지난 버전으로 남긴다. 작업을 부른 사람은 합치거나 다시 시도한 관리자일 수 있어
        // 새 파일을 올린 사람을 따로 적어 둔 값으로 남긴다.
        long uploaderId = replacement.uploaderId() != null ? replacement.uploaderId() : job.requesterId();
        versions.save(DocumentVersion.archive(document, uploaderId));
        var retiredFiles = new LinkedHashSet<String>();
        retiredFiles.add(DocumentReplacement.manifestPathOf(replacement.originalPath()));
        List<Long> affectedWikiIds = applier.applyPreparedReplacement(
                scopeKey, documentId, transformation.response(), publication, retiredFiles);
        String previousFileName = document.originalFileName();
        int previousVersionNo = document.versionNo();
        document.publishReplacement(replacement.fileName(), replacement.originalPath(), replacement.mimeType(),
                replacement.fileSize(), replacement.contentHash(), replacement.parsedPath(), affectedWikiIds);
        if (!replacement.merged()) {
            // 다시 시도한 사람이 아니라 파일을 바꾸거나 되돌린 사람의 일로 남기고, 다시 시도한 사람은 덧붙인다.
            String retriedBy = uploaderId == job.requesterId() ? null : activityLog.nameOf(job.requesterId());
            recordReplacement(uploaderId, document, previousFileName, previousVersionNo, replacement, retriedBy);
        }
        // 교체를 준비하는 동안 다른 사람이 같은 파일을 새 자료로 등록했을 수 있다.
        duplicates.saveAndFlush(document);
        // 커밋 전에 적어 커밋 직후 서버가 꺼져도 남지 않게 한다. 롤백되면 옛 위키 파일은 위키가, 교체 안내는
        // 다시 시도를 기다리는 작업이 가리키므로 정리 작업이 지우지 않는다.
        fileCleanup.retireOrFail(retiredFiles);
        job.finish(List.of(AiJob.DocumentParseResult.succeeded(
                documentId, replacement.fileName(), transformation.response().summary(), affectedWikisOf(affectedWikiIds))));
    }

    /**
     * 파일을 바꾼 일을 활동 기록에 남깁니다. 요청할 때가 아니라 위키에 반영된 뒤에 남겨, AI 가 실패해 그대로인
     * 자료가 바뀐 것처럼 적히지 않게 한다. 기록은 이름이 바뀌기 전의 자료 이름으로 찾을 수 있다.
     */
    private void recordReplacement(
            long actorId, Document document, String previousFileName, int previousVersionNo,
            DocumentReplacement replacement, String retriedBy
    ) {
        String versions = "%d번째 → %d번째 버전".formatted(previousVersionNo, document.versionNo());
        String retried = retriedBy == null ? "" : " · 다시 시도: " + retriedBy;
        if (replacement.restoredVersionNo() != null) {
            activityLog.record(actorId, ActivityAction.DOCUMENT_RESTORED, document.scopeKey(), previousFileName,
                    "%d번째 버전으로 되돌림 (%s)".formatted(replacement.restoredVersionNo(), versions) + retried);
            return;
        }
        String renamed = previousFileName.equals(replacement.fileName()) ? "" : ", 새 이름: " + replacement.fileName();
        activityLog.record(actorId, ActivityAction.DOCUMENT_REPLACED, document.scopeKey(), previousFileName,
                versions + renamed + retried);
    }

    /** 작업 결과를 남기는 트랜잭션({@link AiJobProgressRecorder#complete}) 안에서 부릅니다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public WikiTransformationResult applyAddedDocument(
            long documentId,
            String scopeKey,
            VersionedTransformation transformation
    ) {
        WikiTransformationResponse response = transformation.response();
        // 자료를 공간보다 먼저 잠근다. 공간 삭제와 같은 순서(자료 → 카테고리 → 공간)라야 반영 뒤 자료를 고칠 때
        // 그 자료를 잠근 채 공간을 기다리는 삭제와 서로 멈추지 않는다.
        Document document = documentRepository.findByIdForUpdate(documentId)
                .orElseThrow(() -> new IllegalArgumentException("문서를 찾을 수 없습니다: " + documentId));
        List<Long> affectedWikiIds = applier.apply(scopeKey, documentId, transformation.scopeVersion(), response);
        document.completeProcessing(affectedWikiIds);
        return new WikiTransformationResult(affectedWikiIds, affectedWikisOf(affectedWikiIds), response.summary());
    }

    /**
     * 문서가 이 범위에서 빠진 변환 결과를 반영합니다. (FR-DOC-008 범위 변경)
     *
     * <p>문서 엔티티의 처리 상태는 건드리지 않는다 — 문서는 이미 새 범위로 옮겨져 그쪽 작업이
     * 상태를 관리하고, 옛 범위 정리는 문서의 처리 상태와 무관하기 때문이다.
     *
     * <p>작업 결과를 남기는 트랜잭션({@link AiJobProgressRecorder#complete}) 안에서 부릅니다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public WikiTransformationResult applyRemovedDocument(
            long documentId,
            String scopeKey,
            VersionedTransformation transformation
    ) {
        WikiTransformationResponse response = transformation.response();
        // 반영 뒤 부른 쪽이 이 자료를 고치거나 지운다. 추가 반영처럼 자료를 공간보다 먼저 잠근다.
        documentRepository.findByIdForUpdate(documentId);
        WikiTransformationApplier.RemovedDocumentResult removed = applier.applyRemovedDocument(
                scopeKey, documentId, transformation.scopeVersion(), response);
        return new WikiTransformationResult(
                removed.affectedWikiIds(),
                affectedWikisOf(removed.affectedWikiIds()),
                response.summary(),
                removed.referencingWikiCount());
    }

    /**
     * 근거가 삭제 문서뿐인 Wiki를 AI 호출 전에 결정적으로 지웁니다. 상세는
     * {@link WikiTransformationApplier#pruneFullyDependentWikis}.
     *
     * <p>AI 하이드레이션이 별도 트랜잭션에서 조회 API 로 위키를 읽으므로, 프리패스 결과가
     * 그 조회에 보이려면 호출 전에 커밋돼 있어야 한다({@code REQUIRES_NEW}).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public WikiTransformationApplier.PruneResult pruneFullyDependentWikis(
            AiJob claimed,
            long documentId,
            String originalFileName
    ) {
        String scopeKey = progress.lockHeld(claimed).scopeKey();
        return applier.pruneFullyDependentWikis(scopeKey, documentId, originalFileName);
    }

    private List<AiJob.AffectedWiki> affectedWikisOf(List<Long> affectedWikiIds) {
        if (wikiRepository == null || affectedWikiIds.isEmpty()) {
            return List.of();
        }
        Map<Long, Wiki> wikisById = wikiRepository.findAllById(affectedWikiIds).stream()
                .collect(Collectors.toMap(Wiki::id, Function.identity()));
        return affectedWikiIds.stream()
                .map(wikisById::get)
                .filter(java.util.Objects::nonNull)
                .map(wiki -> new AiJob.AffectedWiki(wiki.id(), wiki.title()))
                .toList();
    }

    /**
     * @param referencingWikiCount 걷어내기 <b>전에</b> 이 문서를 근거로 삼던 Wiki 수입니다.
     *                             걷어내기가 아닌 반영에서는 0입니다(S15P11B106-225).
     */
    public record WikiTransformationResult(
            List<Long> affectedWikiIds,
            List<AiJob.AffectedWiki> affectedWikis,
            String summary,
            int referencingWikiCount
    ) {

        public WikiTransformationResult {
            affectedWikiIds = List.copyOf(affectedWikiIds);
            affectedWikis = List.copyOf(affectedWikis);
        }

        public WikiTransformationResult(List<Long> affectedWikiIds, String summary) {
            this(affectedWikiIds, List.of(), summary, 0);
        }

        public WikiTransformationResult(List<Long> affectedWikiIds, List<AiJob.AffectedWiki> affectedWikis, String summary) {
            this(affectedWikiIds, affectedWikis, summary, 0);
        }

        public WikiTransformationResult(List<Long> affectedWikiIds, String summary, int referencingWikiCount) {
            this(affectedWikiIds, List.of(), summary, referencingWikiCount);
        }
    }
}
