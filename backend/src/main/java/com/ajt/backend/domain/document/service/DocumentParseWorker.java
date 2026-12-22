package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.service.DocumentWikiTransformationTransactionService.WikiTransformationResult;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.wiki.service.WikiScopeChangedException;
import com.ajt.backend.domain.wiki.service.WikiTransformationApplier;
import com.ajt.backend.domain.wiki.service.WikiTransformationService.VersionedTransformation;
import com.ajt.backend.domain.wiki.service.WikiTransformationService;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.AiClientException;
import com.ajt.backend.global.ai.client.SourceParseRequest;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
import com.ajt.backend.global.ai.client.WikiDocumentChangeType;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class DocumentParseWorker {

    private static final Logger log = LoggerFactory.getLogger(DocumentParseWorker.class);

    /** 걷어낼 근거가 있었는데 AI 가 Wiki 변경을 주지 않았을 때의 실패 사유입니다(S15P11B106-225). */
    private static final String EMPTY_REMOVAL_REASON =
            "AI가 Wiki에서 걷어낼 내용을 찾지 못했습니다. 원본문서는 지우지 않았습니다 — 재처리해 주세요.";

    private static final String MISSING_MARKDOWN_REASON =
            "Wiki에서 걷어낼 옛 본문을 찾을 수 없습니다. 이 문서의 근거를 Wiki에서 직접 확인해 주세요.";

    /** 같은 공간이 계속 바뀔 때 AI 를 다시 부르는 최대 횟수입니다. */
    private static final int MAX_PUBLISH_ATTEMPTS = 3;

    private final DocumentRepository documentRepository;
    private final DocumentFileStorage fileStorage;
    private final AiClient aiClient;
    private final WikiTransformationService wikiTransformationService;
    private final DocumentWikiTransformationTransactionService transactionService;
    private final AiJobProgressRecorder progress;
    private final DocumentEraser eraser;
    private final AiCallRetry aiRetry;

    @Autowired
    public DocumentParseWorker(
            DocumentRepository documentRepository,
            DocumentFileStorage fileStorage,
            AiClient aiClient,
            WikiTransformationService wikiTransformationService,
            DocumentWikiTransformationTransactionService transactionService,
            AiJobProgressRecorder progress,
            DocumentEraser eraser,
            AiCallRetry aiRetry
    ) {
        this.documentRepository = documentRepository;
        this.fileStorage = fileStorage;
        this.aiClient = aiClient;
        this.wikiTransformationService = wikiTransformationService;
        this.transactionService = transactionService;
        this.progress = progress;
        this.eraser = eraser;
        this.aiRetry = aiRetry;
    }

    /** AI 를 다시 부르지 않는 작업자입니다. 시험에서 쓴다. */
    DocumentParseWorker(
            DocumentRepository documentRepository,
            DocumentFileStorage fileStorage,
            AiClient aiClient,
            WikiTransformationService wikiTransformationService,
            DocumentWikiTransformationTransactionService transactionService,
            AiJobProgressRecorder progress,
            DocumentEraser eraser
    ) {
        this(documentRepository, fileStorage, aiClient, wikiTransformationService, transactionService, progress, eraser,
                AiCallRetry.once());
    }

    /**
     * 대기열에서 집은 작업을 처리합니다.
     *
     * <p>앞선 작업자가 처리하다 사라진 작업이면 결과가 이미 남은 문서는 건너뛰고 나머지만 처리한다.
     *
     * @throws AiJobTakenOverException 처리하는 사이 다른 작업자가 이어받은 경우. 아무것도 반영하지 않고 멈춘다
     */
    public void parse(AiJob job) {
        if (job.documentIds().size() == 1 && DocumentReplacement.isReplacement(job, job.documentIds().getFirst())) {
            transactionService.startReplacement(job).ifPresent(document -> parseReplacement(job, document));
            return;
        }
        Map<Long, Document> documentsById;
        try {
            documentsById = documentsById(job.documentIds());
        } catch (RuntimeException exception) {
            progress.fail(job, "작업 대상 문서를 읽지 못했습니다: " + exception.getMessage());
            return;
        }
        DocumentReprocessPlan plan = DocumentReprocessPlan.of(job);
        Set<Long> finishedIds = job.documentResults().stream()
                .map(AiJob.DocumentParseResult::documentId)
                .collect(Collectors.toSet());
        for (Long documentId : job.documentIds()) {
            if (finishedIds.contains(documentId)) {
                continue;
            }
            if (!progress.isRunning(job)) {
                break;
            }
            Document document = documentsById.get(documentId);
            if (plan.changeTypeOf(documentId) == WikiDocumentChangeType.DOCUMENT_REMOVED) {
                // 걷어내기는 문서 행이 하드 삭제된 뒤에도 실행된다(DR-014).
                removeDocument(job, documentId, document, plan.removedParsedMarkdownOf(documentId));
            } else if (document == null) {
                // 업로드 후 삭제된 문서다. 나머지 문서는 계속 처리하고 이 문서만 실패로 남긴다.
                progress.complete(job, () -> AiJob.DocumentParseResult.failed(
                        documentId,
                        null,  // 문서가 없어 이름을 알 수 없다
                        "문서를 찾을 수 없습니다.",
                        null));
            } else if (!addDocument(job, document, plan)) {
                break;
            }
        }
        progress.finish(job);
    }

    /** @return 그 사이 작업이 취소돼 시작하지 않았으면 {@code false} */
    private boolean addDocument(AiJob job, Document document, DocumentReprocessPlan plan) {
        try {
            if (!progress.startParsing(job, document)) {
                return false;
            }
        } catch (IllegalStateException exception) {
            // 시작할 수 없는 상태의 문서다. 작업이 처리 중으로 굳지 않게 이 문서만 실패로 남긴다.
            progress.complete(job, () -> AiJob.DocumentParseResult.failed(
                    document.id(), document.originalFileName(), exception.getMessage(), null));
            return true;
        }
        parseDocument(job, document, plan.changeTypeOf(document.id()), plan.removedParsedMarkdownOf(document.id()));
        return true;
    }

    /**
     * 업로드 순서대로 처리하기 위해 문서를 ID로 찾을 수 있게 모읍니다.
     */
    private Map<Long, Document> documentsById(List<Long> documentIds) {
        return documentRepository.findAllById(documentIds)
                .stream()
                .collect(Collectors.toMap(Document::id, Function.identity()));
    }

    private void parseReplacement(AiJob job, Document document) {
        String candidatePath = job.workspacePath();
        try {
            DocumentReplacement replacement = DocumentReplacement.read(fileStorage, candidatePath);
            if (!replacement.previousOriginalPath().equals(document.originalPath())
                    || !java.util.Objects.equals(replacement.previousParsedPath(), document.parsedPath())) {
                throw new IllegalStateException("교체를 준비하는 동안 원본문서가 변경되었습니다.");
            }
            String previousMarkdown = replacement.previousParsedPath() == null
                    ? null : fileStorage.readText(replacement.previousParsedPath());
            String parsedMarkdown = parseReplacementCandidate(job, document, replacement);
            if (!transactionService.startReplacementTransformation(job, document.id())) {
                return;
            }

            onCurrentScope(job,
                    () -> wikiTransformationService.requestForReplacement(job.id(), document.id(), job.scopeKey(),
                            parsedMarkdown, previousMarkdown, replacement.fileName()),
                    versioned -> transactionService.publishReplacement(
                            job, document.id(), job.scopeKey(), replacement, versioned,
                            transactionService.prepareReplacement(job.scopeKey(), versioned)));
        } catch (AiClientException exception) {
            transactionService.failReplacement(job, document.id(), failureReason(exception), exception.failureStage());
        } catch (IOException | RuntimeException exception) {
            transactionService.failReplacement(job, document.id(), exception.getMessage(), null);
        }
    }

    private String parseReplacementCandidate(AiJob job, Document document, DocumentReplacement replacement)
            throws IOException {
        if (fileStorage.load(replacement.parsedPath()).isReadable()) {
            return fileStorage.readText(replacement.parsedPath());
        }
        SourceParseResponse response = callAi(job, () -> aiClient.parseSource(new SourceParseRequest(
                UUID.randomUUID().toString(), SourceType.WIKI, String.valueOf(document.id()),
                fileStorage.load(replacement.originalPath()), replacement.fileName(), replacement.mimeType())));
        progress.whileHeld(job, () -> writeText(replacement.parsedPath(), response.parsedMarkdown()));
        return response.parsedMarkdown();
    }

    private void writeText(String path, String text) {
        try {
            fileStorage.writeText(path, text);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /**
     * 원본문서를 파싱해 Wiki에 반영합니다. 추가({@code DOCUMENT_ADDED})와 교체
     * ({@code DOCUMENT_REPLACED})가 이 경로를 함께 씁니다.
     *
     * <p>교체는 새 파일을 파싱해 보내면서 교체 전 본문({@code removedParsedMarkdown})도 함께
     * 실어, 옛 내용을 근거로 쓴 문단·각주를 새 내용에 맞게 고치도록 한다. 옛 본문은 파일을
     * 덮어쓰기 전에 읽어 둔 것이며 계획이 실어 온다.
     */
    private void parseDocument(
            AiJob job,
            Document document,
            WikiDocumentChangeType changeType,
            String removedParsedMarkdown
    ) {
        String parsedMarkdown;
        try {
            SourceParseResponse response = callAi(job, () -> aiClient.parseSource(new SourceParseRequest(
                    UUID.randomUUID().toString(),
                    SourceType.WIKI,
                    String.valueOf(document.id()),
                    fileStorage.load(document.originalPath()),
                    document.originalFileName(),
                    document.mimeType()
            )));
            parsedMarkdown = response.parsedMarkdown();
            progress.whileHeld(job, () -> {
                // 수정(S15P11B106-174): 자료 선택 단계가 없어졌다. 참조 목록은 변환이 끝난 뒤
                //   completeProcessing 이 실제 영향받은 Wiki 로 채운다.
                document.completeParsing(storeParsedMarkdown(document, parsedMarkdown));
                documentRepository.save(document);
            });
        } catch (AiClientException exception) {
            failDocument(job, document, Document::failParsing, failureReason(exception), exception.failureStage());
            return;
        } catch (RuntimeException exception) {
            failDocument(job, document, Document::failParsing, exception.getMessage(), null);
            return;
        }
        transformWiki(job, document, changeType, parsedMarkdown, removedParsedMarkdown);
    }

    private void failDocument(
            AiJob job, Document document, BiConsumer<Document, String> failure, String reason, String failureStage
    ) {
        progress.complete(job, () -> {
            failure.accept(document, reason);
            documentRepository.save(document);
            return AiJob.DocumentParseResult.failed(
                    document.id(), document.originalFileName(), reason, failureStage);
        });
    }

    /**
     * 문서가 이 범위에서 빠진 것을 Wiki에 반영합니다.
     * (FR-DOC-008 공개 범위 변경, DR-014 하드 삭제)
     *
     * <p>파싱하지 않는다 — 필요한 것은 문서 ID와 작업에 적힌 옛 파싱 본문뿐이다. 범위 변경에서는
     * 원본이 이미 새 범위로 옮겨졌다.
     *
     * <p>범위 변경일 때 문서의 처리 상태를 건드리지 않는 것도 같은 이유다: 같은 문서를 새 범위
     * 작업이 이어서 처리하므로 여기서 상태를 옮기면 두 작업이 한 문서 상태를 두고 다툰다.
     *
     * <p>변환 대상 범위는 문서의 현재 {@code scopeKey}가 아니라 작업의 {@code scopeKey}다.
     * 범위 변경 시점에 문서 행은 이미 새 범위를 가리키고 있다.
     */
    private void removeDocument(
            AiJob job,
            long documentId,
            Document document,
            String removedParsedMarkdown
    ) {
        String scopeKey = job.scopeKey();
        String removedMarkdown = removedParsedMarkdown == null ? readParsedMarkdown(document) : removedParsedMarkdown;
        // 지우기 전에 이름을 잡아 둔다 — 결과에 남길 스냅샷이다 (S15P11B106-202).
        String fileName = document == null ? null : document.originalFileName();
        // 프리패스는 REQUIRES_NEW로 먼저 커밋된다. 후속 AI 단계가 실패해도
        // 이미 영구 삭제된 Wiki 이력을 실패 결과에 남겨야 한다.
        List<AiJob.AffectedWiki> prunedAffectedWikis = List.of();
        try {
            // 결정적 프리패스: 근거가 이 문서뿐인 Wiki 는 판단이 필요 없으므로 AI 전에 지운다.
            // 링크받는 페이지의 삭제를 에이전트에게 맡기면 지시 규칙이 충돌해 같은 read 를
            // 반복하다 호출 상한에서 죽는 데드락이 있었다 (2026-08-07 LangSmith 실측).
            var prune = transactionService.pruneFullyDependentWikis(job, documentId, fileName);
            List<AiJob.AffectedWiki> pruned = deletedAffectedWikis(prune);
            prunedAffectedWikis = pruned;
            if (prune.remainingReferencingWikis() == 0) {
                // 걷어낼 것이 남지 않았다 — AI 를 부르지 않고 끝낸다 (LLM 비용 0).
                progress.complete(job, () -> {
                    finishRemoval(job, documentId);
                    return AiJob.DocumentParseResult.succeeded(documentId, fileName, pruneSummary(prune), pruned);
                });
                return;
            }
            if (removedMarkdown == null) {
                throw new IllegalStateException(MISSING_MARKDOWN_REASON);
            }
            publishOnCurrentScope(job,
                    () -> wikiTransformationService.requestForDocumentChange(
                            job.id(), documentId, scopeKey,
                            WikiDocumentChangeType.DOCUMENT_REMOVED, null, removedMarkdown),
                    transformation -> publishRemoval(job, documentId, fileName, prune, pruned, transformation));
        } catch (AiClientException exception) {
            failRemoval(job, documentId, fileName,
                    failureReason(exception), exception.failureStage(), prunedAffectedWikis);
        } catch (RuntimeException exception) {
            failRemoval(job, documentId, fileName, exception.getMessage(), null, prunedAffectedWikis);
        }
    }

    private AiJob.DocumentParseResult publishRemoval(
            AiJob job,
            long documentId,
            String fileName,
            WikiTransformationApplier.PruneResult prune,
            List<AiJob.AffectedWiki> pruned,
            VersionedTransformation transformation
    ) {
        WikiTransformationResult result =
                transactionService.applyRemovedDocument(documentId, job.scopeKey(), transformation);

        // 수정(S15P11B106-225): 예외가 없다고 걷어낸 것은 아니다. AI 가 Wiki 변경을 하나도
        //   주지 않으면 아무것도 반영되지 않는데, 그대로 두면 원본만 사라지고 Wiki 에 근거가
        //   남는다 — 원본이 없어 다시 걷어낼 수도, 무엇이 근거였는지 볼 수도 없는 상태다.
        //   근거로 삼던 Wiki 가 있었는데 변경이 0건이면 지우지 않고 실패로 남긴다.
        //   참조가 애초에 없었으면(파싱은 됐지만 Wiki 에 반영된 적 없는 문서) 걷어낼 것이
        //   없었던 것이므로 지금처럼 성공이다.
        if (result.referencingWikiCount() > 0 && transformation.response().wikiChanges().isEmpty()) {
            log.warn("걷어내기 변경이 비어 문서를 지우지 않습니다: documentId={}, scopeKey={}, 참조 Wiki={}건",
                    documentId, job.scopeKey(), result.referencingWikiCount());
            recordRemovalFailure(job, documentId, EMPTY_REMOVAL_REASON);
            return AiJob.DocumentParseResult.failed(
                    documentId, fileName, EMPTY_REMOVAL_REASON, null, pruned);
        }

        // 여기까지 왔으면 Wiki 에서 이 문서의 근거가 걷혔다. 이제 지운다.
        finishRemoval(job, documentId);
        String summary = prune.deletedWikiTitles().isEmpty()
                ? result.summary()
                : pruneSummary(prune) + "\n\n" + result.summary();
        List<AiJob.AffectedWiki> affectedWikis = new ArrayList<>(pruned);
        affectedWikis.addAll(result.affectedWikis());
        return AiJob.DocumentParseResult.succeeded(documentId, fileName, summary, affectedWikis);
    }

    private void failRemoval(
            AiJob job, long documentId, String fileName, String reason, String failureStage,
            List<AiJob.AffectedWiki> pruned
    ) {
        progress.complete(job, () -> {
            recordRemovalFailure(job, documentId, reason);
            return AiJob.DocumentParseResult.failed(documentId, fileName, reason, failureStage, pruned);
        });
    }

    /** 옛 본문을 함께 저장하기 전에 만들어진 작업은 아직 남아 있는 문서 파일에서 읽습니다. */
    private String readParsedMarkdown(Document document) {
        if (document == null || document.parsedPath() == null) {
            return null;
        }
        try {
            return fileStorage.readText(document.parsedPath());
        } catch (IOException exception) {
            log.warn("걷어낼 옛 본문을 읽지 못했습니다: documentId={}", document.id(), exception);
            return null;
        }
    }

    /**
     * 결정적 프리패스 결과를 관리자용 문장으로 만듭니다. AI 요약과 같은 자리(작업 요약)에 실립니다.
     */
    private static String pruneSummary(WikiTransformationApplier.PruneResult prune) {
        if (prune.deletedWikiTitles().isEmpty()) {
            if (prune.detachedStaleRefWikis() > 0) {
                return "이 문서를 본문에서 인용하는 위키가 없어 위키 "
                        + prune.detachedStaleRefWikis()
                        + "건의 근거 기록만 정리하고 문서를 삭제했습니다.";
            }
            return "이 문서를 근거로 삼는 위키가 없어 위키 변경 없이 문서를 삭제했습니다.";
        }
        StringBuilder summary = new StringBuilder()
                .append("근거가 이 문서뿐인 위키 ")
                .append(prune.deletedWikiTitles().size())
                .append("건을 삭제했습니다: ")
                .append(String.join(", ", prune.deletedWikiTitles()))
                .append(".");
        if (prune.flattenedLinkPages() > 0) {
            summary.append(" 삭제된 페이지로 향하는 링크가 있던 위키 ")
                    .append(prune.flattenedLinkPages())
                    .append("건에서 링크 표기를 정리했습니다(내용은 유지).");
        }
        if (prune.detachedStaleRefWikis() > 0) {
            summary.append(" 근거 기록만 있고 본문 인용이 없던 위키 ")
                    .append(prune.detachedStaleRefWikis())
                    .append("건의 참조를 정리했습니다.");
        }
        return summary.toString();
    }

    /** 하드 삭제 전에 잡아 둔 Wiki를 클릭 불가능한 작업 이력 스냅샷으로 바꿉니다. */
    private static List<AiJob.AffectedWiki> deletedAffectedWikis(
            WikiTransformationApplier.PruneResult prune
    ) {
        return prune.deletedWikis().stream()
                .map(wiki -> new AiJob.AffectedWiki(wiki.wikiId(), wiki.title(), true))
                .toList();
    }

    /**
     * 걷어내기가 끝난 문서를 마무리합니다.
     *
     * <p>지우려던 문서({@code DELETING})는 「지운 자료」로 보낸다. 30일 동안 되살릴 수 있고 그 뒤에 파일째 지운다
     * (S15P11B106-195 의 하드 삭제를 미뤘다). 공간에 들어가지 않은 자료는 그대로 지운다. 다른 공간으로 옮긴 문서는
     * 새 공간 작업이 상태를 관리하므로 건드리지 않고, 예전에 이 공간에서 빼지 못했다고 적어 둔 것만 지운다.
     */
    private void finishRemoval(AiJob job, long documentId) {
        documentRepository.findById(documentId).ifPresent(document -> {
            if (document.status() == DocumentStatus.DELETING) {
                if (DocumentManagementService.keepsInTrash(document)) {
                    document.moveToTrash(job.requesterId(), Instant.now());
                    documentRepository.save(document);
                } else {
                    eraser.erase(document);
                }
                return;
            }
            documentRepository.clearRemovalPending(documentId, job.scopeKey());
        });
    }

    /**
     * 걷어내기에 실패한 것을 문서에 남깁니다. 행·파일은 그대로 두어 관리자가 다시 할 수 있다.
     *
     * <p>지우려던 문서는 실패로 남긴다. 다른 공간으로 옮긴 문서는 새 공간에서 잘 쓰이고 있을 수 있어 상태는 두고,
     * 옛 공간의 위키에 내용이 남았다고 적는다. 적지 않으면 옛 공간 위키에 내용이 남은 것을 아무도 모르고, 다시
     * 시도도 새 공간의 작업만 보게 된다.
     */
    private void recordRemovalFailure(AiJob job, long documentId, String failureReason) {
        documentRepository.findById(documentId).ifPresent(document -> {
            if (document.status() == DocumentStatus.DELETING) {
                document.failDeleting(failureReason);
                documentRepository.save(document);
            } else {
                PendingRemovals.recordIfMovedAway(documentRepository, job, document);
            }
        });
    }

    /**
     * 파싱된 문서를 Wiki로 변환하고 결과를 반영합니다.
     * 변환이 실패해도 이 문서만 실패로 남기고 작업의 다음 문서는 계속 처리합니다.
     */
    private void transformWiki(
            AiJob job,
            Document document,
            WikiDocumentChangeType changeType,
            String parsedMarkdown,
            String removedParsedMarkdown
    ) {
        String scopeKey = job.scopeKey();
        try {
            // 교체는 문서가 그대로 남으므로 추가와 같은 반영 경로를 쓴다 — 새 근거를 documentRefs에 더한다.
            publishOnCurrentScope(job,
                    () -> wikiTransformationService.requestForDocumentChange(
                            job.id(), document.id(), scopeKey, changeType, parsedMarkdown, removedParsedMarkdown),
                    transformation -> {
                        WikiTransformationResult result =
                                transactionService.applyAddedDocument(document.id(), scopeKey, transformation);
                        // 빼지 못한 공간으로 되돌려 옮긴 자료라면 그 공간에 남은 옛 본문을 방금 바꿨다.
                        documentRepository.clearRemovalPending(document.id(), scopeKey);
                        return AiJob.DocumentParseResult.succeeded(
                                document.id(), document.originalFileName(), result.summary(), result.affectedWikis());
                    });
        } catch (AiClientException exception) {
            failDocument(job, document, Document::failProcessing, failureReason(exception), exception.failureStage());
        } catch (RuntimeException exception) {
            failDocument(job, document, Document::failProcessing, exception.getMessage(), null);
        }
    }

    /**
     * AI 가 읽은 위키가 반영 직전까지 그대로일 때만 반영합니다. 그 사이 채팅 등으로 바뀌었으면 새 내용으로
     * 다시 요청한다.
     *
     * <p>AI 호출은 몇 분씩 걸려 공간을 미리 잠글 수 없다. 대신 반영 트랜잭션이 공간 행을 잠그고 버전을
     * 비교한다. 계속 바뀌는 공간에서 AI 비용이 끝없이 나가지 않도록 횟수를 정해 둔다.
     */
    private void publishOnCurrentScope(
            AiJob job,
            Supplier<VersionedTransformation> request,
            Function<VersionedTransformation, AiJob.DocumentParseResult> publish
    ) {
        onCurrentScope(job, request,
                transformation -> progress.complete(job, () -> publish.apply(transformation)));
    }

    /** {@code publish} 는 위키가 그 사이 바뀌었으면 아무것도 남기지 않고 {@link WikiScopeChangedException} 을 던져야 한다. */
    private void onCurrentScope(
            AiJob job, Supplier<VersionedTransformation> request, Consumer<VersionedTransformation> publish
    ) {
        for (int attempt = 1; ; attempt++) {
            VersionedTransformation transformation = callAi(job, request);
            try {
                publish.accept(transformation);
                return;
            } catch (WikiScopeChangedException changed) {
                if (attempt == MAX_PUBLISH_ATTEMPTS) {
                    throw changed;
                }
                log.info("반영하기 전에 위키가 바뀌어 새 내용으로 다시 요청합니다({}/{})", attempt, MAX_PUBLISH_ATTEMPTS);
            }
        }
    }

    /** AI 가 잠깐 안 되면 작업이 아직 이 작업자의 것일 때만 다시 부릅니다. */
    private <T> T callAi(AiJob job, Supplier<T> request) {
        return aiRetry.call(() -> progress.isRunning(job), request);
    }

    private String storeParsedMarkdown(Document document, String parsedMarkdown) {
        try {
            if (DocumentReplacement.isVersionedSource(document.scopeKey(), document.id(), document.originalPath())) {
                String path = DocumentReplacement.parsedPathOf(document.originalPath());
                fileStorage.writeText(path, parsedMarkdown);
                return path;
            }
            return fileStorage.storeParsedMarkdown(document.scopeKey(), document.id(), parsedMarkdown);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private String failureReason(AiClientException exception) {
        if (exception.upstreamMessage() != null && !exception.upstreamMessage().isBlank()) {
            return exception.upstreamMessage();
        }
        return exception.failureType().name();
    }
}
