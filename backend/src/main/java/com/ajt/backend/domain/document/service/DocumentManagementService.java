package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.activity.ActivityAction;
import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.document.api.DocumentDeleteResponse;
import com.ajt.backend.domain.document.api.DocumentDetailResponse;
import com.ajt.backend.domain.document.api.DocumentFileReplaceResponse;
import com.ajt.backend.domain.document.api.DocumentListResponse;
import com.ajt.backend.domain.document.api.DocumentMetadataUpdateRequest;
import com.ajt.backend.domain.document.api.DocumentRetryResponse;
import com.ajt.backend.domain.document.api.DocumentSummaryResponse;
import com.ajt.backend.domain.document.api.DocumentUpdateResponse;
import com.ajt.backend.domain.document.api.DocumentUploadRequest;
import com.ajt.backend.domain.document.api.DocumentUploaderResponse;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentApproval;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.model.DocumentVersion;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.DocumentVersionRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.storage.DocumentFileMutation;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.global.ai.client.WikiDocumentChangeType;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import jakarta.persistence.criteria.Predicate;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Service
public class DocumentManagementService {

    private static final Logger log = LoggerFactory.getLogger(DocumentManagementService.class);

    private final CurrentMemberProvider currentMemberProvider;
    private final DocumentRepository documentRepository;
    private final DocumentCategoryRepository documentCategoryRepository;
    private final AiJobRepository aiJobRepository;
    private final DocumentParseJobLauncher parseJobLauncher;
    // 작업: 파일 다운로드용 저장소. 저장된 원본 파일을 Resource로 읽는다.
    private final DocumentFileStorage documentFileStorage;
    private final MemberRepository memberRepository;
    private final WikiScopeRepository wikiScopeRepository;
    private final SpaceAccessPolicy spaceAccessPolicy;
    // 상세 응답의 「연결된 위키 문서」. 문서가 들고 있는 참조(document_wiki_refs)로 제목을 채운다.
    // 반대 방향(wiki → document)은 이미 InternalWikiQueryService 가 DocumentRepository 를 읽는다.
    private final WikiRepository wikiRepository;
    private final DocumentVersionRepository versions;
    private final DocumentDuplicates duplicates;
    private final DocumentEraser eraser;
    private final ActivityLogService activityLog;

    public DocumentManagementService(
            CurrentMemberProvider currentMemberProvider,
            DocumentRepository documentRepository,
            DocumentCategoryRepository documentCategoryRepository,
            AiJobRepository aiJobRepository,
            DocumentParseJobLauncher parseJobLauncher,
            DocumentFileStorage documentFileStorage,
            MemberRepository memberRepository,
            WikiScopeRepository wikiScopeRepository,
            SpaceAccessPolicy spaceAccessPolicy,
            WikiRepository wikiRepository,
            DocumentVersionRepository versions,
            DocumentDuplicates duplicates,
            DocumentEraser eraser,
            ActivityLogService activityLog
    ) {
        this.currentMemberProvider = currentMemberProvider;
        this.documentRepository = documentRepository;
        this.documentCategoryRepository = documentCategoryRepository;
        this.aiJobRepository = aiJobRepository;
        this.parseJobLauncher = parseJobLauncher;
        this.documentFileStorage = documentFileStorage;
        this.memberRepository = memberRepository;
        this.wikiScopeRepository = wikiScopeRepository;
        this.spaceAccessPolicy = spaceAccessPolicy;
        this.wikiRepository = wikiRepository;
        this.versions = versions;
        this.duplicates = duplicates;
        this.eraser = eraser;
        this.activityLog = activityLog;
    }

    @Transactional(readOnly = true)
    public DocumentDetailResponse getDocument(long documentId) {
        Document document = findReadableDocument(documentId);
        // 확정 전 업로드는 카테고리가 없다(S15P11B106-276). findById(null)은 예외를 던지므로 건너뛴다.
        DocumentCategory category = document.documentCategoryId() == null
                ? null
                : documentCategoryRepository.findById(document.documentCategoryId())
                        .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));

        return toDetail(document, category);
    }

    /** 볼 수 있는 문서의 공개 원본과 파일명·MIME을 반환합니다. */
    @Transactional(readOnly = true)
    public DocumentFileDownload downloadFile(long documentId) {
        Document document = findReadableDocument(documentId);
        // 교체 상태와 별개로, 마지막 공개에 성공한 원본의 경로를 읽는다.
        Resource resource = documentFileStorage.load(document.originalPath());
        // 작업: DB엔 경로가 있으나 실제 파일이 없으면(유실) 500 대신 404로 안전하게 처리한다.
        if (!resource.isReadable()) {
            log.warn("원본문서 파일 유실로 다운로드 불가: documentId={}", document.id());
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return new DocumentFileDownload(resource, document.originalFileName(), document.mimeType());
    }

    /**
     * 작업(DOC-05): 실패한 문서 재처리.
     *
     * <p>수정(S15P11B106-304): <b>실패한 작업이 무엇을 하려던 것인지 그대로 다시 한다.</b> 예전에는
     * 종류를 가리지 않고 {@code document_added} 로 돌려서, 삭제가 실패한 문서를 재처리하면 지우려던
     * 문서를 Wiki 에 도로 넣었다. 교체 실패도 옛 근거를 걷어내지 못한 채 새 내용만 얹혔다.
     * 무엇을 하려던 작업인지는 마지막 작업 행({@code ai_job.document_change_types})이 알고 있다.
     */
    @Transactional
    public DocumentRetryResponse retry(long documentId) {
        CurrentMember currentMember = currentMemberProvider.currentMember();
        Document document = findDocumentForUpdate(documentId);
        SpaceAccess access = spaceAccessPolicy.resolve(currentMember.memberId());
        String pending = leftSpaceOf(document);
        // 옛 공간에서 빼는 일은 그 공간의 위키를 고치는 일이라 그 공간을 관리하는 사람이 한다.
        boolean removesPending = pending != null && access.canManage(pending)
                && isReadable(currentMember, access, document);
        boolean managesDocument = isManageable(currentMember, access, document);
        if (!removesPending) {
            requireManageable(currentMember, document);
        }
        requireApproved(document);
        ensureNotInProgress(document);
        if (pending != null && !removesPending && !isRetryable(document)) {
            throw new BusinessException(ErrorCode.FORBIDDEN,
                    "옮기기 전 공간의 위키에서 이 자료를 빼는 일은 그 공간의 관리자나 최고관리자만 할 수 있습니다.");
        }

        // 옮기기 전 공간의 위키에서 빼지 못한 것이 있으면 그것부터 다시 한다. 자료 자체도 실패했으면 이어서 함께 다시 한다.
        AiJob pendingRemoval = removesPending ? retryRemovalFromPreviousSpace(currentMember.memberId(), document) : null;
        if (pendingRemoval != null && (!isRetryable(document) || !managesDocument)) {
            return new DocumentRetryResponse(
                    String.valueOf(pendingRemoval.id()),
                    String.valueOf(document.id()),
                    pendingRemoval.status().name().toLowerCase(),
                    Instant.now()
            );
        }

        Optional<AiJob> lastJob = lastJobOf(document);
        AiJob job;
        if (lastJob.filter(previous -> DocumentReplacement.isReplacement(previous, documentId)).isPresent()) {
            String candidatePath = lastJob.orElseThrow().workspacePath();
            if (candidatePath.equals(document.originalPath())) {
                throw new BusinessException(ErrorCode.INVALID_DOCUMENT_STATUS, "바꾼 파일이 이미 반영돼 다시 시도할 것이 없습니다.");
            }
            requireCandidateStillNew(document, candidatePath);
            try {
                document.retryParsing();
            } catch (IllegalStateException exception) {
                throw new BusinessException(ErrorCode.INVALID_DOCUMENT_STATUS, exception.getMessage());
            }
            job = createReplacementJob(currentMember.memberId(), document, candidatePath);
            parseJobLauncher.launch(job);
        } else {
            WikiDocumentChangeType lastChangeType = lastJob
                    .flatMap(previous -> previous.changeTypeOf(documentId))
                    .map(WikiDocumentChangeType::fromValue)
                    .orElse(WikiDocumentChangeType.DOCUMENT_ADDED);
            job = lastChangeType == WikiDocumentChangeType.DOCUMENT_REMOVED
                    ? retryRemoval(currentMember.memberId(), document)
                    : retryReprocess(currentMember.memberId(), document, lastChangeType);
        }

        return new DocumentRetryResponse(
                String.valueOf(job.id()),
                String.valueOf(document.id()),
                job.status().name().toLowerCase(),
                Instant.now()
        );
    }

    private static boolean isRetryable(Document document) {
        return document.status() == DocumentStatus.FAILED || document.status() == DocumentStatus.CANCELLED;
    }

    /**
     * 옮기기 전 공간에서 자료를 빼는 일을 다시 합니다. 빼지 못했을 때 적어 둔 옛 본문을 쓴다.
     *
     * <p>자료의 지금 본문은 쓰지 않는다. 그 사이 바뀌었으면 옛 공간에 든 것과 달라, AI 가 옛 내용을 남긴 채 성공으로 끝난다.
     */
    private AiJob retryRemovalFromPreviousSpace(long requesterId, Document document) {
        String scopeKey = document.pendingRemovalScopeKey();
        String removedParsedMarkdown = Optional.ofNullable(document.pendingRemovalMarkdown())
                .or(() -> LastJob.of(aiJobRepository, scopeKey, document.id()).map(AiJob::removedMarkdown))
                .filter(markdown -> !markdown.isBlank())
                .orElse(null);
        AiJob job = removeDocumentFromScope(requesterId, document, scopeKey, removedParsedMarkdown);
        if (job == null) {
            throw new BusinessException(
                    ErrorCode.INVALID_DOCUMENT_STATUS,
                    "옮기기 전 공간에서 뺄 본문을 찾을 수 없습니다. 그 공간의 위키에서 이 자료의 내용을 직접 확인해 주세요."
            );
        }
        return job;
    }

    /** 옮기기 전 공간의 위키에서 아직 빼지 못한 자료는 또 옮기거나 지우지 않습니다. 남은 내용을 뺄 길이 없어진다. */
    private void requireNoPendingRemoval(Document document, String exceptScopeKey) {
        String pending = document.pendingRemovalScopeKey();
        if (pending == null || pending.equals(exceptScopeKey)) {
            return;
        }
        if (pending.equals(document.scopeKey())) {
            throw new BusinessException(ErrorCode.DOCUMENT_REMOVAL_PENDING,
                    "되돌려 옮긴 이 자료의 옛 내용이 아직 위키에 남아 있습니다. 먼저 「다시 시도」를 눌러 주세요.");
        }
        // 볼 수 없는 공간은 이름을 대지 않는다. 그 공간에서 뺄 수 없는 사람에게는 누가 할 수 있는지 알린다.
        SpaceAccess access = spaceAccessPolicy.resolve(currentMemberProvider.currentMember().memberId());
        String where = access.canRead(pending)
                ? "옮기기 전 공간 「%s」의 위키".formatted(
                        Objects.requireNonNullElse(spaceNames(List.of(pending)).get(pending), pending))
                : "옮기기 전 공간의 위키";
        String next = access.canManage(pending)
                ? "먼저 「다시 시도」를 눌러 주세요."
                : "그 공간의 관리자나 최고관리자가 먼저 「다시 시도」를 눌러야 합니다.";
        throw new BusinessException(
                ErrorCode.DOCUMENT_REMOVAL_PENDING, where + "에서 이 자료를 아직 빼지 못했습니다. " + next);
    }

    /**
     * 옮겨 나온 공간 가운데 위키에서 아직 이 자료를 빼지 못한 곳입니다.
     *
     * <p>그 공간으로 되돌려 옮겼으면 비어 있다. 그때는 자료 자신의 작업이 그 공간에 남은 옛 본문을 바꾸고,
     * 성공하면 적어 둔 것을 지운다.
     */
    private static String leftSpaceOf(Document document) {
        String pending = document.pendingRemovalScopeKey();
        return pending == null || pending.equals(document.scopeKey()) ? null : pending;
    }

    /** 옛 공간에서 빼지 못한 것을 보는 사람에 맞춰 알립니다. 볼 수 없는 공간은 키도 이름도 알리지 않는다. */
    private record PendingRemovalView(boolean pending, String scopeKey, String spaceName) {

        static PendingRemovalView of(Document document, SpaceAccess access, Map<String, String> spaceNames) {
            String pending = leftSpaceOf(document);
            if (pending == null) {
                return new PendingRemovalView(false, null, null);
            }
            return access.canRead(pending)
                    ? new PendingRemovalView(true, pending, spaceNames.get(pending))
                    : new PendingRemovalView(true, null, null);
        }
    }

    /**
     * 교체가 실패한 사이 같은 파일이 따로 등록됐으면, AI 를 다시 부르기 전에 업로드와 같은 안내로 거절합니다.
     * 그대로 다시 하면 AI 를 거친 뒤 공개할 때 또 같은 이유로 실패한다.
     *
     * <p>교체 안내를 읽지 못하면 여기서는 넘어간다. 작업자가 읽지 못했다고 실패로 남긴다.
     */
    private void requireCandidateStillNew(Document document, String candidatePath) {
        DocumentReplacement replacement;
        try {
            replacement = DocumentReplacement.read(documentFileStorage, candidatePath);
        } catch (IOException exception) {
            log.warn("교체 안내를 읽지 못했습니다: documentId={}, path={}", document.id(), candidatePath, exception);
            return;
        }
        requireNewContent(document, replacement.fileName(), replacement.contentHash(), null);
    }

    /**
     * 걷어내기(삭제) 재시도입니다. 문서를 다시 {@code DELETING} 으로 되돌리고 같은 걷어내기를 다시 겁니다.
     *
     * <p><b>옛 파싱 본문이 없으면 여기서 멈춘다.</b> 걷어내기 계약은 그 본문을 필수로 받는데, 없다고
     * {@code document_added} 로 폴백하면 <b>지우려던 문서를 Wiki 에 도로 넣는다</b> — 삭제를 누른
     * 관리자가 가장 원하지 않는 결과다. 파일이 유실된 경우이므로 사람이 판단해야 한다.
     */
    private AiJob retryRemoval(long requesterId, Document document) {
        String removedParsedMarkdown = readParsedMarkdownQuietly(document);
        if (removedParsedMarkdown == null || removedParsedMarkdown.isBlank()) {
            throw new BusinessException(
                    ErrorCode.INVALID_DOCUMENT_STATUS,
                    "삭제 재시도에 필요한 파싱 본문을 찾을 수 없습니다. Wiki 에서 이 문서의 근거를 직접 확인해주세요."
            );
        }
        try {
            document.markForDeletion();
        } catch (IllegalStateException exception) {
            throw new BusinessException(ErrorCode.INVALID_DOCUMENT_STATUS, exception.getMessage());
        }
        documentRepository.save(document);
        return removeDeletedDocumentFromScope(
                requesterId, document.id(), document.scopeKey(), removedParsedMarkdown);
    }

    /**
     * 변환·교체 재시도입니다. 문서를 다시 처리 대상으로 되돌리고 원래 종류로 작업을 겁니다.
     *
     * <p>교체는 옛 파싱 본문이 없으면 {@code added} 로 강등된다({@link DocumentReprocessPlan#replaced}).
     * 걷어내기와 달리 방향이 어긋나지 않아 — 같은 범위에 새 내용을 반영하는 것은 그대로다 — 막지 않는다.
     */
    private AiJob retryReprocess(long requesterId, Document document, WikiDocumentChangeType changeType) {
        try {
            document.retryParsing();
        } catch (IllegalStateException exception) {
            throw new BusinessException(ErrorCode.INVALID_DOCUMENT_STATUS, exception.getMessage());
        }
        DocumentReprocessPlan plan;
        if (document.scopeKey().equals(document.pendingRemovalScopeKey())) {
            // 빼지 못한 공간으로 되돌려 옮겼다가 실패했다. 그 공간의 위키에 남은 옛 본문을 바꾼다.
            plan = DocumentReprocessPlan.replaced(document.id(), document.pendingRemovalMarkdown());
        } else if (changeType == WikiDocumentChangeType.DOCUMENT_REPLACED) {
            plan = DocumentReprocessPlan.replaced(document.id(), readParsedMarkdownQuietly(document));
        } else {
            plan = DocumentReprocessPlan.added();
        }
        AiJob job = createJob(requesterId, document.scopeKey(), List.of(document.id()), plan);
        parseJobLauncher.launch(job);
        return job;
    }

    /**
     * 이 문서를 마지막으로 다룬 작업이 하려던 일입니다. 기록이 없으면 {@code document_added} 입니다.
     * 재처리는 방금 실패한 작업을 이어받는 것이라 최근 몇 건 안에 반드시 있다.
     */
    private Optional<AiJob> lastJobOf(Document document) {
        return LastJob.of(aiJobRepository, document.scopeKey(), document.id());
    }

    /** 파일을 후보로 저장하고, 위키 반영이 성공할 때까지 기존 원본 경로를 유지합니다. */
    @Transactional
    public DocumentFileReplaceResponse replaceFile(long documentId, MultipartFile uploaded) {
        CurrentMember admin = currentMemberProvider.currentMember();
        Document document = findDocumentForUpdate(documentId);
        requireEditable(admin, document);
        // 옛 공간에서 빼기 전에 바꾸면 옛 공간의 위키와 이 자료의 내용이 더 멀어진다. 먼저 빼게 한다.
        requireNoPendingRemoval(document, null);
        MultipartFile file = DocumentUploadRequest.validateReplacementFile(uploaded);
        ensureNotInProgress(document);
        String contentHash = ContentHash.of(file);
        requireNewContent(document, file.getOriginalFilename(), contentHash, null);

        String candidatePath;
        try {
            candidatePath = documentFileStorage.storeReplacementOriginal(document.scopeKey(), documentId, file);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        if (!document.isApproved()) {
            return swapUnapprovedFile(admin, document, candidatePath, file, contentHash);
        }
        return startReplacement(admin.memberId(), document, candidatePath, new StoredFile(candidatePath, null,
                file.getOriginalFilename(), file.getContentType(), file.getSize(), contentHash, admin.memberId(), null),
                false);
    }

    /** 승인 전 자료는 위키에 쓰인 적이 없어 AI 를 거치지 않고 파일만 바꿉니다. 반려됐던 자료는 다시 확인을 기다린다. */
    private DocumentFileReplaceResponse swapUnapprovedFile(
            CurrentMember member, Document document, String newPath, MultipartFile file, String contentHash
    ) {
        registerCandidateRollback(newPath);
        eraser.deleteFilesAfterCommit(List.of(document.originalPath()));
        document.replaceFile(file.getOriginalFilename(), newPath, file.getContentType(), file.getSize());
        document.recordContentHash(contentHash);
        renewApproval(member, document, document.isClassified());
        duplicates.saveAndFlush(document);
        return new DocumentFileReplaceResponse(
                null, String.valueOf(document.id()), document.status().name().toLowerCase());
    }

    /**
     * 승인 전 자료를 고친 뒤의 승인 상태입니다. 스스로 관리하는 공간에 올렸으면 확인받을 사람이 자신이다.
     *
     * @param wasInSpace 고치기 전에도 공간에 있었는지. 그 공간의 확인을 기다리거나 반려된 자료를 스스로 승인한 것이라
     *                   승인으로 남긴다. 처음 공간을 정하는 것은 관리자가 공간을 골라 바로 올린 것과 같아 남기지 않는다
     */
    private void renewApproval(CurrentMember member, Document document, boolean wasInSpace) {
        if (document.isApproved() || document.uploaderId() != member.memberId()) {
            return;
        }
        if (document.isClassified()
                && spaceAccessPolicy.resolve(member.memberId()).canManage(document.scopeKey())) {
            document.approve(member.memberId());
            if (wasInSpace) {
                activityLog.record(member.memberId(), ActivityAction.DOCUMENT_APPROVED,
                        document.scopeKey(), document.originalFileName(), "스스로 승인");
            }
        } else {
            document.requestApproval();
        }
    }

    /**
     * 이미 저장된 파일입니다. {@code parsedPath} 가 있으면 다시 읽지 않고 그 본문을 쓴다.
     *
     * @param versionNo 지난 버전의 파일이면 그 버전 번호. 아니면 {@code null}
     */
    record StoredFile(
            String originalPath, String parsedPath, String fileName, String mimeType, long fileSize,
            String contentHash, long uploaderId, Integer versionNo
    ) {
    }

    /**
     * 이미 저장된 파일로 교체합니다. 지난 버전으로 되돌리거나 따로 올린 자료를 합칠 때 쓴다.
     *
     * @param absorbedDocumentId 합쳐져 사라질 자료. 같은 파일이 있는지 볼 때 뺀다. 없으면 {@code null}
     */
    DocumentFileReplaceResponse replaceWithStoredFile(Document document, StoredFile file, Long absorbedDocumentId) {
        requireNoPendingRemoval(document, null);
        requireNewContent(document, file.fileName(), file.contentHash(), absorbedDocumentId);
        // 복사한 뒤에 거절하면 복사본이 남는다.
        requireApproved(document);
        String candidatePath;
        try {
            candidatePath = documentFileStorage.copyAsReplacement(
                    document.scopeKey(), document.id(), file.originalPath());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        try {
            if (file.parsedPath() != null && documentFileStorage.load(file.parsedPath()).isReadable()) {
                documentFileStorage.writeText(DocumentReplacement.parsedPathOf(candidatePath),
                        documentFileStorage.readText(file.parsedPath()));
            }
        } catch (IOException exception) {
            deleteCandidate(candidatePath);
            throw new UncheckedIOException(exception);
        }
        return startReplacement(currentMemberProvider.currentMember().memberId(), document, candidatePath, file,
                absorbedDocumentId != null);
    }

    /** 관리하는 공간의 문서를 잠가서 읽습니다. 처리 중이면 거절한다. */
    Document findManageableForUpdate(long documentId) {
        Document document = findManageableEvenInProgressForUpdate(documentId);
        ensureNotInProgress(document);
        return document;
    }

    /** 관리하는 공간의 문서를 잠가서 읽습니다. 파일과 위키를 건드리지 않는 일에만 쓴다. */
    Document findManageableEvenInProgressForUpdate(long documentId) {
        Document document = findDocumentForUpdate(documentId);
        requireManageable(currentMemberProvider.currentMember(), document);
        return document;
    }

    private void requireNewContent(
            Document document, String fileName, String contentHash, Long absorbedDocumentId
    ) {
        if (contentHash != null && contentHash.equals(document.contentHash())) {
            throw new BusinessException(ErrorCode.DUPLICATE_DOCUMENT, "지금 등록된 파일과 내용이 같습니다.");
        }
        if (document.isClassified()) {
            duplicates.requireAbsent(document.scopeKey(), fileName, contentHash, absorbedDocumentId);
        }
    }

    private DocumentFileReplaceResponse startReplacement(
            long requesterId, Document document, String candidatePath, StoredFile file, boolean merged
    ) {
        requireApproved(document);
        DocumentReplacement replacement = new DocumentReplacement(
                candidatePath, document.originalPath(), document.parsedPath(),
                file.fileName(), file.mimeType(), file.fileSize(), file.contentHash(), file.uploaderId(),
                file.versionNo(), merged);
        try {
            replacement.save(documentFileStorage);
            discardPendingReplacementAfterCommit(document);
            document.markForReprocess();
            AiJob job = createReplacementJob(requesterId, document, candidatePath);
            registerCandidateRollback(candidatePath);
            parseJobLauncher.launch(job);
            return new DocumentFileReplaceResponse(
                    String.valueOf(job.id()), String.valueOf(document.id()), job.status().name().toLowerCase());
        } catch (IOException exception) {
            deleteCandidate(candidatePath);
            throw new UncheckedIOException(exception);
        } catch (RuntimeException exception) {
            deleteCandidate(candidatePath);
            throw exception;
        }
    }

    private AiJob createReplacementJob(long requesterId, Document document, String candidatePath) {
        AiJob job = AiJob.waiting(requesterId, document.scopeKey(), candidatePath, List.of(document.id()));
        job.recordPlan(Map.of(String.valueOf(document.id()), WikiDocumentChangeType.DOCUMENT_REPLACED.value()), null);
        return aiJobRepository.save(job);
    }

    private void registerCandidateRollback(String candidatePath) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) {
                        deleteCandidate(candidatePath);
                    }
                }
            });
        }
    }

    private void discardPendingReplacementAfterCommit(Document document) {
        lastJobOf(document)
                .filter(job -> DocumentReplacement.isReplacement(job, document.id()))
                .map(AiJob::workspacePath)
                .filter(path -> !path.equals(document.originalPath()))
                .ifPresent(path -> {
                    if (versions.existsByOriginalPathOrParsedPath(path, path)) {
                        return;  // 한 번 공개됐던 파일은 지난 버전으로 쓰이고 있다.
                    }
                    eraser.deleteFilesAfterCommit(List.of(
                            path, DocumentReplacement.parsedPathOf(path), DocumentReplacement.manifestPathOf(path)));
                });
    }

    private void deleteCandidate(String candidatePath) {
        deleteQuietly(DocumentReplacement.manifestPathOf(candidatePath));
        deleteQuietly(DocumentReplacement.parsedPathOf(candidatePath));
        deleteQuietly(candidatePath);
    }

    /**
     * 작업(DOC-05): 원본문서 메타데이터(카테고리·공간) 수정.
     * 공간이 바뀌면 기존·새 범위 Wiki를 각각 현재 문서 기준으로 재처리한다(202 + 재처리 jobId + 수정된 문서).
     */
    @Transactional
    public DocumentUpdateResponse update(long documentId, DocumentMetadataUpdateRequest request) {
        CurrentMember admin = currentMemberProvider.currentMember();
        Document document = findDocumentForUpdate(documentId);
        requireEditable(admin, document);
        ensureNotInProgress(document);

        if (request.documentCategoryId() == null) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "documentCategoryId는 필수입니다.");
        }
        if (request.scopeKey() == null || request.scopeKey().isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "scopeKey는 필수입니다.");
        }
        String newScopeKey = request.scopeKey().trim();
        requireMovable(admin, document, newScopeKey);

        // 리뷰(#4): 새 카테고리가 없으면 404로 처리한다(계약의 400 "카테고리·범위 조합 오류"로 볼 여지도 있으나 방어적으로 404).
        DocumentCategory category = documentCategoryRepository.findById(request.documentCategoryId())
                .orElseThrow(() -> new BusinessException(ErrorCode.DOCUMENT_CATEGORY_NOT_FOUND));
        if (!category.belongsToScope(newScopeKey)) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "카테고리와 공간이 일치하지 않습니다.");
        }

        String oldScopeKey = document.scopeKey();
        boolean scopeChanged = !oldScopeKey.equals(newScopeKey);
        if (scopeChanged) {
            // 빼지 못한 공간으로 되돌아가는 것은 된다. 그 공간에 다시 반영하므로 남은 내용을 뺄 필요가 없어진다.
            requireNoPendingRemoval(document, newScopeKey);
        }
        duplicates.requireAbsent(newScopeKey, document.originalFileName(), document.contentHash(), document.id());
        discardPendingReplacementAfterCommit(document);
        // 공간을 처음 정하는 것은 옮기는 것이 아니다. 그 전의 자료는 올린 사람만 봐서 남기지 않는다.
        if (scopeChanged && document.isClassified()) {
            recordMove(admin.memberId(), document, oldScopeKey, newScopeKey);
        }

        // 아직 한 번도 처리되지 않은 문서는 걷어낼 Wiki도, 재처리할 것도 없다(S15P11B106-276).
        // 파일을 올린 직후 분류를 지정하는 경우가 여기다 — 파일만 새 범위로 옮기고 끝낸다.
        // 이 분기가 없으면 빈 재처리 작업이 생기고, 옛 범위에서 존재하지 않는 Wiki를 걷어내려 한다.
        if (isUnprocessed(document)) {
            return updateUnprocessed(admin, document, request.documentCategoryId(), newScopeKey, scopeChanged, category);
        }

        if (scopeChanged) {
            // 양쪽 범위 중 하나라도 처리 중 문서가 있으면 같은 공간의 Wiki를 동시에 고치게 되므로 충돌로 막는다.
            ensureScopeNotProcessing(oldScopeKey);
            ensureScopeNotProcessing(newScopeKey);
        }

        if (!scopeChanged) {
            document.changeCategoryAndScope(request.documentCategoryId(), newScopeKey);
            duplicates.saveAndFlush(document);
            AiJob job = reprocessDocument(admin.memberId(), document);
            return new DocumentUpdateResponse(String.valueOf(job.id()), job.status().name().toLowerCase(), List.of(), toDetail(document, category));
        }
        // 파일을 옮기기 전에 옛 파싱 본문을 읽어 둔다. 걷어내기 요청의 removedParsedMarkdown은
        // 계약의 필수 값인데, 이동 뒤에는 옛 경로에서 읽을 수 없다.
        String removedParsedMarkdown = readParsedMarkdownQuietly(document);
        try {
            DocumentFileMutation fileMutation = documentFileStorage.moveToScope(
                    document.originalPath(), document.parsedPath(), newScopeKey, document.id());
            try {
                document.changeCategoryScopeAndPaths(request.documentCategoryId(), newScopeKey, fileMutation.originalPath(), fileMutation.parsedPath());
                duplicates.saveAndFlush(document);
                AiJob oldJob = removeDocumentFromScope(
                        admin.memberId(), document, oldScopeKey, removedParsedMarkdown);
                // 빼지 못한 옛 공간으로 되돌려 옮기면 그 공간의 위키에 옛 본문이 남아 있다. 또 더하면 같은 내용이
                // 두 번 들어가므로 그 본문을 바꾸게 한다. 적어 둔 것은 이 작업이 성공하면 작업자가 지운다.
                AiJob newJob = newScopeKey.equals(document.pendingRemovalScopeKey())
                        ? reprocessDocument(admin.memberId(), document,
                                DocumentReprocessPlan.replaced(document.id(), document.pendingRemovalMarkdown()))
                        : reprocessDocument(admin.memberId(), document);
                registerFileRollback(fileMutation);
                List<com.ajt.backend.domain.document.api.ReprocessJobResponse> reprocessJobs = new ArrayList<>();
                if (oldJob != null) {
                    reprocessJobs.add(new com.ajt.backend.domain.document.api.ReprocessJobResponse(
                            oldScopeKey, String.valueOf(oldJob.id())));
                }
                reprocessJobs.add(new com.ajt.backend.domain.document.api.ReprocessJobResponse(
                        newScopeKey, String.valueOf(newJob.id())));
                return new DocumentUpdateResponse(
                        String.valueOf(newJob.id()), newJob.status().name().toLowerCase(),
                        reprocessJobs,
                        toDetail(document, category));
            } catch (RuntimeException exception) {
                rollbackFileMutation(fileMutation, exception);
                throw exception;
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /** 옮긴 일을 양쪽 공간에 남깁니다. 기록은 그 공간의 관리자만 보므로, 옮기기 전 공간에도 어디로 갔는지 적는다. */
    private void recordMove(long actorId, Document document, String from, String to) {
        Map<String, String> names = spaceNames(List.of(from, to));
        activityLog.record(actorId, ActivityAction.DOCUMENT_MOVED, from, document.originalFileName(),
                withApproval(document, "옮긴 곳: " + names.get(to)));
        activityLog.record(actorId, ActivityAction.DOCUMENT_MOVED, to, document.originalFileName(),
                withApproval(document, "옮기기 전: " + names.get(from)));
    }

    /** 승인되지 않은 자료면 기록의 설명에 밝힙니다. */
    private static String withApproval(Document document, String detail) {
        String approval = switch (document.approval()) {
            case APPROVED -> null;
            case PENDING -> "승인 전 자료";
            case REJECTED -> "반려된 자료";
        };
        if (approval == null) {
            return detail;
        }
        return detail == null ? approval : "%s (%s)".formatted(detail, approval);
    }

    /**
     * 옛 범위에서 이 문서를 걷어내는 재처리 작업을 만듭니다. (FR-DOC-008)
     *
     * <p>옛 파싱 본문이 없으면 계약의 {@code removedParsedMarkdown}을 채울 수 없어 작업을 만들지
     * 않고 {@code null}을 돌려준다. 이 경우 옛 범위 Wiki에 이 문서를 근거로 쓴 서술이 남을 수
     * 있으므로 경고를 남긴다. 아직 파싱되지 않은 문서이거나 파싱 파일이 유실된 경우다.
     */
    private AiJob removeDocumentFromScope(
            long requesterId,
            Document document,
            String oldScopeKey,
            String removedParsedMarkdown
    ) {
        if (removedParsedMarkdown == null || removedParsedMarkdown.isBlank()) {
            log.warn("옛 파싱 본문이 없어 이전 범위 걷어내기를 건너뜁니다: documentId={}, scopeKey={}",
                    document.id(), oldScopeKey);
            return null;
        }
        DocumentReprocessPlan plan = DocumentReprocessPlan.removed(document.id(), removedParsedMarkdown);
        AiJob job = createJob(requesterId, oldScopeKey, List.of(document.id()), plan);
        parseJobLauncher.launch(job);
        return job;
    }

    /**
     * 삭제 요청을 받은 문서를 이 범위 Wiki에서 걷어내는 작업을 만듭니다. (DR-014)
     *
     * <p>수정(S15P11B106-195): <b>이 시점에 문서 행은 아직 살아 있다</b>({@code DELETING}).
     * 워커가 걷어내기에 성공한 뒤에 행과 파일을 지운다. 호출자가 걷어낼 본문이 있는지 이미
     * 확인했으므로 이 메서드는 항상 작업을 만든다.
     */
    private AiJob removeDeletedDocumentFromScope(
            long requesterId,
            long documentId,
            String scopeKey,
            String removedParsedMarkdown
    ) {
        DocumentReprocessPlan plan = DocumentReprocessPlan.removed(documentId, removedParsedMarkdown);
        AiJob job = createJob(requesterId, scopeKey, List.of(documentId), plan);
        parseJobLauncher.launch(job);
        return job;
    }

    /**
     * 문서의 현재 파싱 본문입니다. 파싱 전이거나 파일이 유실되면 {@code null}입니다.
     */
    private String readParsedMarkdownQuietly(Document document) {
        if (document.parsedPath() == null || document.parsedPath().isBlank()) {
            return null;
        }
        try {
            return documentFileStorage.readText(document.parsedPath());
        } catch (IOException exception) {
            log.warn("파싱 본문을 읽지 못했습니다: documentId={}, parsedPath={}",
                    document.id(), document.parsedPath(), exception);
            return null;
        }
    }

    /**
     * 아직 AI 작업을 거치지 않은 문서인지 판단합니다(S15P11B106-276).
     *
     * <p>UPLOADED이면서 연결된 Wiki가 없으면 이 문서를 근거로 만들어진 Wiki가 없다는 뜻이다.
     * 실패·취소 후 UPLOADED로 되돌려진 문서는 Wiki 참조가 남아 있어 여기에 걸리지 않는다.
     */
    boolean isUnprocessed(Document document) {
        return document.status() == DocumentStatus.UPLOADED && document.documentWikiRefs().isEmpty();
    }

    /**
     * 처리 전 문서의 분류를 확정합니다. 재처리·걷어내기 없이 메타데이터와 파일 위치만 맞춘다.
     * 응답의 jobId는 null이다 — 만들어진 작업이 없다는 뜻이며, 프론트는 이 값을 실패로 보지 않는다.
     */
    private DocumentUpdateResponse updateUnprocessed(
            CurrentMember member,
            Document document,
            long documentCategoryId,
            String newScopeKey,
            boolean scopeChanged,
            DocumentCategory category
    ) {
        boolean wasInSpace = document.isClassified();
        if (!scopeChanged) {
            document.changeCategoryAndScope(documentCategoryId, newScopeKey);
            renewApproval(member, document, wasInSpace);
            duplicates.saveAndFlush(document);
            return new DocumentUpdateResponse(null, null, List.of(), toDetail(document, category));
        }
        try {
            DocumentFileMutation fileMutation = documentFileStorage.moveToScope(
                    document.originalPath(), document.parsedPath(), newScopeKey, document.id());
            try {
                document.changeCategoryScopeAndPaths(
                        documentCategoryId, newScopeKey, fileMutation.originalPath(), fileMutation.parsedPath());
                renewApproval(member, document, wasInSpace);
                duplicates.saveAndFlush(document);
                registerFileRollback(fileMutation);
            } catch (RuntimeException exception) {
                rollbackFileMutation(fileMutation, exception);
                throw exception;
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        return new DocumentUpdateResponse(null, null, List.of(), toDetail(document, category));
    }

    private void registerFileRollback(DocumentFileMutation fileMutation) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            fileMutation.discardBackup();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) fileMutation.discardBackup();
                else rollbackFileMutation(fileMutation, null);
            }
        });
    }

    private void rollbackFileMutation(DocumentFileMutation fileMutation, RuntimeException original) {
        try { fileMutation.rollback(); }
        catch (IOException exception) {
            if (original != null) original.addSuppressed(exception);
            else throw new UncheckedIOException(exception);
        }
    }

    /**
     * 작업(DOC-05): 원본문서 하드 삭제. (DR-014)
     * 문서와 관련 파일을 삭제한 뒤 이 문서를 근거로 쓴 Wiki를 걷어낸다(202 + jobId).
     *
     * <p>걷어내기는 {@code document_removed}로 나가며, 반영 단계에서 남은 Wiki의
     * {@code documentRefs}에서 이 문서를 지운다. 근거가 전부 사라진 페이지의 삭제는 에이전트가
     * 변경 목록으로 지시한다(FastAPI {@code reconcile_instruction}).
     */
    @Transactional
    public DocumentDeleteResponse delete(long documentId) {
        CurrentMember admin = currentMemberProvider.currentMember();
        Document document = findDocumentForUpdate(documentId);
        requireEditable(admin, document);
        ensureNotInProgress(document);
        requireNoPendingRemoval(document, null);
        discardPendingReplacementAfterCommit(document);
        // 승인 전 자료도 그 공간 관리자의 확인을 기다리던 것이라 남긴다. 공간을 정하기 전 자료는 올린 사람만 본다.
        if (document.isClassified()) {
            activityLog.record(admin.memberId(), ActivityAction.DOCUMENT_DELETED,
                    document.scopeKey(), document.originalFileName(), withApproval(document, null));
        }
        String scopeKey = document.scopeKey();
        String removedParsedMarkdown = readParsedMarkdownQuietly(document);

        // 수정(S15P11B106-195): 걷어낼 것이 있으면 여기서 지우지 않는다. DELETING 으로 표시만 하고
        //   워커가 Wiki 걷어내기에 성공한 뒤에 행과 파일을 지운다. 되돌릴 수 없는 일을 마지막에 두어야
        //   실패했을 때 원본만 사라지고 Wiki 에 근거가 남는 복구 불가능한 상태가 생기지 않는다.
        if (removedParsedMarkdown != null && !removedParsedMarkdown.isBlank()) {
            document.markForDeletion();
            documentRepository.save(document);
            AiJob job = removeDeletedDocumentFromScope(
                    admin.memberId(), documentId, scopeKey, removedParsedMarkdown);
            return new DocumentDeleteResponse(
                    false, true, String.valueOf(job.id()), scopeKey, "deleting");
        }

        // 걷어낼 근거가 없는 문서(파싱 전이거나 파싱에 실패해 Wiki 에 반영된 적이 없다)는 Wiki 를
        // 건드리지 않으므로 미룰 이유가 없다. 공간에 들어간 자료는 바로 「지운 자료」로 보내고, 승인 전이거나 공간을
        // 정하기 전인 자료는 올린 사람이 거둬들인 것이라 바로 지운다.
        if (keepsInTrash(document)) {
            document.moveToTrash(admin.memberId(), Instant.now());
            documentRepository.save(document);
            return new DocumentDeleteResponse(true, false, null, scopeKey, "skipped");
        }
        log.info("파싱 본문이 없어 Wiki 걷어내기를 건너뛰고 즉시 삭제합니다: documentId={}, scopeKey={}",
                documentId, scopeKey);
        eraser.erase(document);
        return new DocumentDeleteResponse(true, false, null, scopeKey, "skipped");
    }

    // 문서 한 건만 재처리 대상(UPLOADED)으로 되돌리고 AI 작업을 생성·실행한다(증분: 업로드·재시도와 동일한 패턴).
    // 파일 교체·같은 범위 수정처럼 특정 문서만 바뀐 경우에 사용한다.
    AiJob reprocessDocument(long requesterId, Document document) {
        return reprocessDocument(requesterId, document, DocumentReprocessPlan.added());
    }

    private AiJob reprocessDocument(long requesterId, Document document, DocumentReprocessPlan plan) {
        document.markForReprocess();
        AiJob job = createJob(requesterId, document.scopeKey(), List.of(document.id()), plan);
        parseJobLauncher.launch(job);
        return job;
    }

    /**
     * 작업 행을 만들어 저장합니다. <b>계획을 작업에 함께 남긴다</b>(S15P11B106-304) — 작업자도, 실패 후
     * 재처리도 이 행만 보고 무엇을 하려던 작업인지 안다.
     *
     * <p>이 서비스가 만드는 작업은 전부 이 메서드를 지나게 둔다. 한 곳이라도 빠지면 그 경로의 실패는
     * 조용히 {@code document_added} 로 재처리된다. (최초 업로드 변환은 {@code AiJobCreateService} 가
     * 만들며 항상 추가라 기록할 것이 없다 — 비어 있으면 추가로 읽는다.)
     */
    private AiJob createJob(
            long requesterId,
            String scopeKey,
            List<Long> documentIds,
            DocumentReprocessPlan plan
    ) {
        AiJob job = AiJob.waiting(
                requesterId, scopeKey, scopeKey + "/jobs/" + UUID.randomUUID(), documentIds);
        plan.recordTo(job);
        return aiJobRepository.save(job);
    }

    // 범위 전체를 다시 훑던 reprocessScope는 제거했다. 문서가 빠지는 경우(범위 변경 시 기존 범위,
    // 삭제)를 document_removed 단건으로 처리하므로 남은 문서를 다시 반영할 이유가 없다.
    // 남은 문서가 0개일 때 빈 작업이 FAILED로 마감되던 허위 실패(옛 리뷰 #3)도 함께 사라졌다.

    /**
     * 아직 끝나지 않은 작업에 들어간 문서 ID 들입니다(S15P11B106-284).
     *
     * <p>문서 상태로는 판단할 수 없다. 작업이 시작돼도 워커가 그 문서를 집을 때까지 문서는
     * UPLOADED 로 남고, 동시 실행 수 제한 때문에 그 창이 몇 분씩 된다. 그 사이 문서가 대기
     * 목록에 남아 있으면 관리자가 지울 수 있고, 지우면 워커가 문서를 못 찾아 작업이 깨진다.
     */
    private Set<Long> documentIdsInActiveJobs() {
        return aiJobRepository.findAllByStatusIn(List.of(AiJobStatus.WAITING, AiJobStatus.PROCESSING))
                .stream()
                .flatMap(job -> job.documentIds().stream())
                .collect(Collectors.toSet());
    }

    /** 공간에 들어간 자료는 지워도 30일 동안 「지운 자료」에 남깁니다. */
    static boolean keepsInTrash(Document document) {
        return document.isClassified() && document.isApproved();
    }

    private void ensureNotInProgress(Document document) {
        if (document.isInProgress()) {
            throw new BusinessException(ErrorCode.DOCUMENT_IN_PROGRESS);
        }
        // 작업에 들어간 문서는 아직 UPLOADED 여도 바꾸거나 지울 수 없다 — 그 작업이 깨진다.
        if (documentIdsInActiveJobs().contains(document.id())) {
            throw new BusinessException(ErrorCode.DOCUMENT_ALREADY_IN_JOB);
        }
    }

    private void ensureScopeNotProcessing(String scopeKey) {
        boolean anyProcessing = documentRepository.findByScopeKey(scopeKey).stream()
                .anyMatch(Document::isInProgress);
        if (anyProcessing) {
            throw new BusinessException(ErrorCode.WIKI_EDIT_IN_PROGRESS);
        }
    }

    private void deleteQuietly(String storedPath) {
        if (storedPath == null || storedPath.isBlank()) {
            return;
        }
        try {
            documentFileStorage.delete(storedPath);
        } catch (IOException ignored) {
            log.warn("원본문서 파일 삭제 실패(무시하고 진행): {}", storedPath);
        }
    }

    private DocumentDetailResponse toDetail(Document document, DocumentCategory category) {
        PendingRemovalView pending = PendingRemovalView.of(
                document, spaceAccessPolicy.resolve(currentMemberProvider.currentMember().memberId()),
                document.pendingRemovalScopeKey() == null ? Map.of()
                        : spaceNames(List.of(document.pendingRemovalScopeKey())));
        return new DocumentDetailResponse(
                String.valueOf(document.id()),
                document.originalFileName(),
                document.mimeType(),
                document.fileSize(),
                document.versionNo(),
                // 확정 전 업로드는 카테고리가 없다. "null" 문자열을 내려보내지 않는다.
                document.documentCategoryId() == null ? null : String.valueOf(document.documentCategoryId()),
                category == null ? null : category.name(),
                document.scopeKey(),
                spaceNames(List.of(document.scopeKey())).get(document.scopeKey()),
                document.status().name().toLowerCase(),
                document.failureReason(),
                document.approval().name().toLowerCase(),
                document.rejectionReason(),
                document.reviewedBy() == null ? null : uploaderRef(document.reviewedBy()),
                document.reviewedAt(),
                document.contentHash(),
                uploaderRef(document.uploaderId()),
                document.createdAt(),
                "/api/v1/documents/%d/file".formatted(document.id()),
                relatedWikis(document),
                pending.pending(),
                pending.scopeKey(),
                pending.spaceName()
        );
    }

    /**
     * 이 문서를 근거로 삼는 Wiki 들입니다(S15P11B106-310).
     *
     * <p>예전에는 {@code List.of()} 로 비워 둬서 상세 화면이 언제나 「이 문서로 반영된 위키가
     * 없습니다」 였다. 참조는 문서 행({@code document_wiki_refs})에 이미 있었고 제목만 채우면 됐다.
     *
     * <p>순서는 문서에 저장된 참조 순서를 지킨다. 지워진 Wiki 를 가리키는 참조는 건너뛴다.
     */
    List<DocumentDetailResponse.RelatedWikiResponse> relatedWikis(Document document) {
        return relatedWikis(document, wikisById(document.documentWikiRefs()));
    }

    private List<DocumentDetailResponse.RelatedWikiResponse> relatedWikis(Document document, Map<Long, Wiki> wikis) {
        return document.documentWikiRefs().stream()
                .map(wikis::get)
                .filter(Objects::nonNull)
                .map(wiki -> new DocumentDetailResponse.RelatedWikiResponse(
                        String.valueOf(wiki.id()), wiki.title()))
                .toList();
    }

    private Map<Long, Wiki> wikisById(Collection<Long> ids) {
        return ids.isEmpty()
                ? Map.of()
                : wikiRepository.findAllById(ids).stream().collect(Collectors.toMap(Wiki::id, wiki -> wiki));
    }

    private DocumentUploaderResponse uploaderRef(long uploaderId) {
        return memberRepository.findById(uploaderId)
                .map(member -> new DocumentUploaderResponse(String.valueOf(member.getId()), member.getName()))
                .orElse(null);
    }

    private Map<String, String> spaceNames(Collection<String> scopeKeys) {
        return wikiScopeRepository.findAllById(scopeKeys).stream()
                .collect(Collectors.toMap(WikiScope::scopeKey, WikiScope::name));
    }

    /**
     * 작업(DOC-03/DOC-04): 원본문서 목록 조회.
     * 들어가 있는 공간과 전체 공개 공간의 문서만 조회한다.
     * 공간·카테고리·상태·검색어·파일형식·업로드기간 필터와 페이지네이션을 지원한다.
     */
    @Transactional(readOnly = true)
    public DocumentListResponse findDocuments(
            Integer page,
            Integer size,
            String scopeKey,
            Long categoryId,
            String status,
            String keyword,
            String fileType,
            String uploadedFrom,
            String uploadedTo,
            Boolean classified,
            String approvalStatus,
            Long uploaderId,
            String sort
    ) {
        CurrentMember currentMember = currentMemberProvider.currentMember();
        SpaceAccess access = spaceAccessPolicy.resolve(currentMember.memberId());

        Pageable pageable = createPageable(page, size, sort);
        // 작업에 들어간 문서는 status=uploaded 조회에서 뺀다(S15P11B106-284).
        //
        // 대기 목록이 status=uploaded 로 조회하는데, 작업이 시작돼도 워커가 그 문서를 집을
        // 때까지 문서는 UPLOADED 로 남는다(동시 실행 수 제한으로 몇 분). 그대로 두면 이미
        // 시작한 문서가 대기 목록에 남아 「시작을 눌렀는데 그대로네」 하고 지우게 되고,
        // 지우면 워커가 문서를 못 찾아 작업이 「문서를 찾을 수 없습니다」로 깨진다.
        Set<Long> excludedIds = DocumentStatus.UPLOADED.name().equalsIgnoreCase(status)
                ? documentIdsInActiveJobs()
                : Set.of();
        Specification<Document> specification = documentSpecification(
                access.readableScopeKeys(), scopeKey, categoryId, status, keyword, fileType, uploadedFrom, uploadedTo,
                classified, excludedIds).and(visibleTo(currentMember, access));
        if (approvalStatus != null && !approvalStatus.isBlank()) {
            DocumentApproval approval = parseApproval(approvalStatus);
            specification = specification.and((root, query, builder) ->
                    builder.equal(root.get("approval"), approval));
        }
        // 구성원이 「내가 올린 자료」만 모아 볼 때 쓴다. 볼 수 있는 범위를 넓히지 않고 좁히기만 한다.
        // 내 파일이 남의 자료의 새 버전으로 합쳐졌을 때 목록에서 사라지지 않게, 버전을 올린 자료도 넣는다.
        if (uploaderId != null) {
            specification = specification.and((root, query, builder) -> {
                var versions = query.subquery(Long.class);
                var version = versions.from(DocumentVersion.class);
                versions.select(version.get("documentId")).where(
                        builder.equal(version.get("documentId"), root.get("id")),
                        builder.equal(version.get("replacedBy"), uploaderId));
                return builder.or(builder.equal(root.get("uploaderId"), uploaderId), builder.exists(versions));
            });
        }
        Page<Document> documents = documentRepository.findAll(specification, pageable);

        // 카테고리명·업로더명·공간 이름·관련 Wiki 를 문서마다 개별 조회하면 N+1이 되므로 페이지 단위로 한 번에 모아 매핑한다.
        // 리뷰: 매핑에 없으면(카테고리 삭제 등) 이름은 null로 내려간다(목록 자체는 정상).
        List<Document> content = documents.getContent();
        // 확정 전 문서는 카테고리가 null이다(S15P11B106-276). null을 그대로 넘기면 findAllById가 깨진다.
        Set<Long> categoryIds = content.stream()
                .map(Document::documentCategoryId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, String> categoryNames = documentCategoryRepository.findAllById(categoryIds).stream()
                .collect(Collectors.toMap(DocumentCategory::id, DocumentCategory::name));

        Set<Long> uploaderIds = content.stream()
                .map(Document::uploaderId)
                .collect(Collectors.toSet());
        Map<Long, String> uploaderNames = memberRepository.findAllById(uploaderIds).stream()
                .collect(Collectors.toMap(Member::getId, Member::getName));

        Map<String, String> spaceNames = spaceNames(content.stream()
                .flatMap(document -> java.util.stream.Stream.of(document.scopeKey(), document.pendingRemovalScopeKey()))
                .filter(Objects::nonNull)
                .collect(Collectors.toSet()));

        Map<Long, Wiki> wikis = wikisById(content.stream()
                .flatMap(document -> document.documentWikiRefs().stream())
                .collect(Collectors.toSet()));

        Page<DocumentSummaryResponse> mapped = documents.map(document -> {
            DocumentUploaderResponse uploader = uploaderNames.containsKey(document.uploaderId())
                    ? new DocumentUploaderResponse(String.valueOf(document.uploaderId()), uploaderNames.get(document.uploaderId()))
                    : null;
            PendingRemovalView pending = PendingRemovalView.of(document, access, spaceNames);
            return DocumentSummaryResponse.from(
                    document, categoryNames.get(document.documentCategoryId()),
                    spaceNames.get(document.scopeKey()), relatedWikis(document, wikis), uploader,
                    pending.pending(), pending.scopeKey(), pending.spaceName());
        });
        return DocumentListResponse.from(mapped);
    }

    // 리뷰: 아래 createPageable/parseSort는 MemberService와 로직이 유사하다.
    //       도메인마다 허용 정렬 필드가 달라 섣부른 공통화는 피하고, 백로그의 페이지네이션 공통 모듈(#43)에서 통합한다.
    private Pageable createPageable(Integer page, Integer size, String sort) {
        int safePage = page == null ? 1 : page;
        int safeSize = size == null ? 20 : size;
        if (safePage < 1) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "page는 1 이상이어야 합니다.");
        }
        if (safeSize < 1 || safeSize > 100) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "size는 1 이상 100 이하여야 합니다.");
        }
        return PageRequest.of(safePage - 1, safeSize, parseSort(sort));
    }

    private Sort parseSort(String sort) {
        if (sort == null || sort.isBlank()) {
            return Sort.by(Sort.Direction.DESC, "createdAt");
        }
        String[] values = sort.split(",", -1);
        String property = values[0].trim();
        if (!List.of("createdAt", "updatedAt", "originalFileName").contains(property)) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "허용되지 않은 정렬 기준입니다.");
        }
        Sort.Direction direction = Sort.Direction.DESC;
        if (values.length > 1 && !values[1].isBlank()) {
            try {
                direction = Sort.Direction.fromString(values[1]);
            } catch (IllegalArgumentException exception) {
                throw new BusinessException(ErrorCode.INVALID_REQUEST, "정렬 방향은 asc 또는 desc만 사용할 수 있습니다.");
            }
        }
        return Sort.by(direction, property);
    }

    private Specification<Document> documentSpecification(
            Set<String> readableScopeKeys,
            String scopeKey,
            Long categoryId,
            String status,
            String keyword,
            String fileType,
            String uploadedFrom,
            String uploadedTo,
            Boolean classified,
            Set<Long> excludedIds
    ) {
        return (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(root.get("scopeKey").in(readableScopeKeys));
            if (scopeKey != null && !scopeKey.isBlank()) {
                predicates.add(criteriaBuilder.equal(root.get("scopeKey"), scopeKey));
            }
            if (categoryId != null) {
                predicates.add(criteriaBuilder.equal(root.get("documentCategoryId"), categoryId));
            }
            // classified 필터(S15P11B106-276): 분류가 끝난 문서만/확정 전 문서만 골라 본다.
            // 대기 목록 화면이 false로 조회해 새로고침 후에도 목록을 되살린다.
            if (classified != null) {
                predicates.add(classified
                        ? criteriaBuilder.isNotNull(root.get("documentCategoryId"))
                        : criteriaBuilder.isNull(root.get("documentCategoryId")));
            }
            if (excludedIds != null && !excludedIds.isEmpty()) {
                predicates.add(criteriaBuilder.not(root.get("id").in(excludedIds)));
            }
            if (status != null && !status.isBlank()) {
                predicates.add(criteriaBuilder.equal(root.get("status"), parseStatus(status)));
            }
            if (keyword != null && !keyword.isBlank()) {
                // 리뷰: 현재 스키마엔 문서 제목/본문 컬럼이 없어 파일명 LIKE로만 검색한다.
                //       Wiki 제목·본문 검색이 생기면 확장 대상.
                // 리뷰: 사용자 입력의 % _ \ 를 이스케이프해 와일드카드로 오작동하지 않게 한다.
                String pattern = "%" + escapeLike(keyword.trim().toLowerCase(Locale.ROOT)) + "%";
                predicates.add(criteriaBuilder.like(
                        criteriaBuilder.lower(root.get("originalFileName")), pattern, '\\'));
            }
            if (fileType != null && !fileType.isBlank()) {
                String pattern = "%." + escapeLike(fileType.trim().toLowerCase(Locale.ROOT));
                predicates.add(criteriaBuilder.like(
                        criteriaBuilder.lower(root.get("originalFileName")), pattern, '\\'));
            }
            if (uploadedFrom != null && !uploadedFrom.isBlank()) {
                predicates.add(criteriaBuilder.greaterThanOrEqualTo(root.get("createdAt"), parseDateStart(uploadedFrom)));
            }
            if (uploadedTo != null && !uploadedTo.isBlank()) {
                predicates.add(criteriaBuilder.lessThan(root.get("createdAt"), parseDateEndExclusive(uploadedTo)));
            }
            return criteriaBuilder.and(predicates.toArray(Predicate[]::new));
        };
    }

    private DocumentStatus parseStatus(String value) {
        try {
            return DocumentStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "허용되지 않은 문서 상태입니다.");
        }
    }

    private DocumentApproval parseApproval(String value) {
        try {
            return DocumentApproval.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "허용되지 않은 승인 상태입니다.");
        }
    }

    private Instant parseDateStart(String value) {
        return com.ajt.backend.global.time.CompanyTime.startOfDay(parseDate(value));
    }

    private Instant parseDateEndExclusive(String value) {
        return com.ajt.backend.global.time.CompanyTime.endOfDayExclusive(parseDate(value));
    }

    private LocalDate parseDate(String value) {
        try {
            return LocalDate.parse(value.trim());
        } catch (RuntimeException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "날짜 형식은 YYYY-MM-DD여야 합니다.");
        }
    }

    /** LIKE 패턴에서 특수문자(% _ \)를 리터럴로 취급하도록 escape한다. escape 문자는 역슬래시(\). */
    private static String escapeLike(String value) {
        return value
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    /** 목록에 나오는 문서만 열 수 있습니다. 목록({@link #findDocuments})과 같은 기준이어야 합니다. */
    Document findReadableDocument(long documentId) {
        CurrentMember member = currentMemberProvider.currentMember();
        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (!isReadable(member, spaceAccessPolicy.resolve(member.memberId()), document)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return document;
    }

    /** 지금 로그인한 사람이 볼 수 있는 문서인지 가립니다. */
    java.util.function.Predicate<Document> readableByCurrentMember() {
        CurrentMember member = currentMemberProvider.currentMember();
        SpaceAccess access = spaceAccessPolicy.resolve(member.memberId());
        return document -> isReadable(member, access, document);
    }

    /**
     * 공간에 들어가 있는 사람이 승인된 문서를 봅니다. 승인 전에는 올린 사람과 공간 관리자만 보고,
     * 공간을 정하기 전에는 올린 사람만 봅니다. {@link #visibleTo} 와 같은 기준이어야 합니다.
     */
    private boolean isReadable(CurrentMember member, SpaceAccess access, Document document) {
        if (document.isDeleted()) {
            return false;
        }
        boolean uploader = document.uploaderId() == member.memberId();
        if (!document.isClassified()) {
            return uploader;
        }
        return access.canRead(document.scopeKey())
                && (document.isApproved() || uploader || access.canManage(document.scopeKey()));
    }

    private static Specification<Document> visibleTo(CurrentMember member, SpaceAccess access) {
        return (root, query, builder) -> builder.and(
                builder.isNull(root.get("deletedAt")),
                builder.or(
                        builder.equal(root.get("uploaderId"), member.memberId()),
                        builder.and(
                                builder.isNotNull(root.get("documentCategoryId")),
                                builder.or(
                                        builder.equal(root.get("approval"), DocumentApproval.APPROVED),
                                        root.get("scopeKey").in(access.managedScopeKeys())))));
    }

    /** 자료를 볼 수 있는 공간인지 확인합니다. 볼 수 없으면 있는지조차 알리지 않는다. */
    void requireReadableScope(String scopeKey) {
        CurrentMember member = currentMemberProvider.currentMember();
        if (!spaceAccessPolicy.resolve(member.memberId()).canRead(scopeKey)) {
            throw new BusinessException(ErrorCode.WIKI_SCOPE_NOT_FOUND);
        }
    }

    /** 고치거나 지울 수 있는 문서인지 확인합니다. 볼 수도 없는 문서는 404 로 숨깁니다. */
    private void requireManageable(CurrentMember member, Document document) {
        SpaceAccess access = spaceAccessPolicy.resolve(member.memberId());
        if (!isManageable(member, access, document)) {
            throw new BusinessException(
                    isReadable(member, access, document) ? ErrorCode.FORBIDDEN : ErrorCode.NOT_FOUND);
        }
    }

    private static boolean isManageable(CurrentMember member, SpaceAccess access, Document document) {
        return document.isClassified()
                ? access.canManage(document.scopeKey())
                : document.uploaderId() == member.memberId();
    }

    /** 승인 전에는 올린 사람도 자기 자료를 고치거나 지울 수 있습니다. */
    private void requireEditable(CurrentMember member, Document document) {
        boolean ownUnapproved = !document.isApproved() && document.uploaderId() == member.memberId()
                && spaceAccessPolicy.resolve(member.memberId()).canRead(document.scopeKey());
        if (!ownUnapproved) {
            requireManageable(member, document);
        }
    }

    /** 관리하는 공간으로만 옮길 수 있습니다. 승인 전의 자기 자료는 들어가 있는 공간이면 되고 그 공간의 승인을 받는다. */
    private void requireMovable(CurrentMember member, Document document, String newScopeKey) {
        SpaceAccess access = spaceAccessPolicy.resolve(member.memberId());
        boolean ownUnapproved = !document.isApproved() && document.uploaderId() == member.memberId();
        if (!access.canManage(newScopeKey) && !(ownUnapproved && access.canRead(newScopeKey))) {
            throw new BusinessException(
                    access.canRead(newScopeKey) ? ErrorCode.FORBIDDEN : ErrorCode.WIKI_SCOPE_NOT_FOUND);
        }
    }

    private static void requireApproved(Document document) {
        if (!document.isApproved()) {
            throw new BusinessException(ErrorCode.INVALID_DOCUMENT_STATUS, "승인된 자료만 처리할 수 있습니다.");
        }
    }

    /** 지운 자료는 「지운 자료」에서만 다룬다. 여기서는 없는 자료로 본다. */
    private Document findDocumentForUpdate(long documentId) {
        return documentRepository.findByIdForUpdate(documentId)
                .filter(document -> !document.isDeleted())
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }
}
