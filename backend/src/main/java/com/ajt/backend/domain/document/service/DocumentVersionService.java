package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.activity.ActivityAction;
import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.document.api.DocumentDetailResponse;
import com.ajt.backend.domain.document.api.DocumentFileReplaceResponse;
import com.ajt.backend.domain.document.api.DocumentUploaderResponse;
import com.ajt.backend.domain.document.api.DocumentVersionListResponse;
import com.ajt.backend.domain.document.api.SimilarDocumentListResponse;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentApproval;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.model.DocumentVersion;
import com.ajt.backend.domain.document.model.VersionRetention;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.DocumentVersionRepository;
import com.ajt.backend.domain.document.repository.VersionRetentionRepository;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 자료의 지난 버전을 보고 되돌리며, 따로 올라온 파일을 기존 자료의 새 버전으로 합칩니다. */
@Service
public class DocumentVersionService {

    private static final int MAX_CANDIDATES = 5;

    private final DocumentManagementService management;
    private final DocumentRepository documentRepository;
    private final DocumentVersionRepository versionRepository;
    private final DocumentFileStorage fileStorage;
    private final DocumentEraser eraser;
    private final MemberRepository memberRepository;
    private final CurrentMemberProvider currentMemberProvider;
    private final ActivityLogService activityLog;
    private final VersionRetentionRepository retentionRepository;

    public DocumentVersionService(
            DocumentManagementService management,
            DocumentRepository documentRepository,
            DocumentVersionRepository versionRepository,
            DocumentFileStorage fileStorage,
            DocumentEraser eraser,
            MemberRepository memberRepository,
            CurrentMemberProvider currentMemberProvider,
            ActivityLogService activityLog,
            VersionRetentionRepository retentionRepository
    ) {
        this.management = management;
        this.documentRepository = documentRepository;
        this.versionRepository = versionRepository;
        this.fileStorage = fileStorage;
        this.eraser = eraser;
        this.memberRepository = memberRepository;
        this.currentMemberProvider = currentMemberProvider;
        this.activityLog = activityLog;
        this.retentionRepository = retentionRepository;
    }

    /** 지금 버전부터 처음 버전까지 최신순으로 보여 줍니다. */
    @Transactional(readOnly = true)
    public DocumentVersionListResponse findVersions(long documentId) {
        Document document = management.findReadableDocument(documentId);
        List<DocumentVersion> past = versionRepository.findAllByDocumentIdOrderByVersionNoAsc(documentId);
        Map<Long, String> names = memberNames(document, past);

        // n 번째 버전을 올린 사람과 시각은 그 앞 버전을 바꾼 기록에 있다. 첫 버전만 문서 자신에게 있다.
        List<DocumentVersionListResponse.Item> items = new ArrayList<>();
        long uploadedBy = document.uploaderId();
        Instant uploadedAt = document.createdAt();
        for (DocumentVersion version : past) {
            items.addFirst(new DocumentVersionListResponse.Item(
                    version.versionNo(), false, version.originalFileName(), version.mimeType(), version.fileSize(),
                    uploader(uploadedBy, names), uploadedAt, version.isFileRemoved(),
                    version.isFileRemoved() ? null
                            : "/api/v1/documents/%d/versions/%d/file".formatted(documentId, version.versionNo())));
            uploadedBy = version.replacedBy();
            uploadedAt = version.replacedAt();
        }
        items.addFirst(new DocumentVersionListResponse.Item(
                document.versionNo(), true, document.originalFileName(), document.mimeType(), document.fileSize(),
                uploader(uploadedBy, names), uploadedAt, false, "/api/v1/documents/%d/file".formatted(documentId)));
        return new DocumentVersionListResponse(
                document.keepsAllVersions(),
                retentionRepository.find().map(VersionRetention::keepCount).orElse(null),
                items);
    }

    /** 보관 설정과 관계없이 이 자료의 옛 버전을 모두 남길지 정합니다. */
    @Transactional
    public void changeKeepAll(long documentId, boolean keepAll) {
        Document document = management.findManageableEvenInProgressForUpdate(documentId);
        if (document.keepsAllVersions() == keepAll) {
            return;
        }
        activityLog.record(currentMemberProvider.currentMember().memberId(),
                ActivityAction.DOCUMENT_RETENTION_CHANGED, document.scopeKey(), document.originalFileName(),
                keepAll ? "모든 버전 보관 켬" : "모든 버전 보관 끔");
        documentRepository.changeKeepAllVersions(documentId, keepAll);
    }

    @Transactional(readOnly = true)
    public DocumentFileDownload downloadVersion(long documentId, int versionNo) {
        management.findReadableDocument(documentId);
        DocumentVersion version = findVersionWithFile(documentId, versionNo);
        Resource resource = fileStorage.load(version.originalPath());
        if (!resource.isReadable()) {
            // 버전을 찾은 뒤 하루 한 번 도는 보관 정리가 그 파일을 지웠을 수 있다. 정리는 DB 에 적고 커밋한 뒤에
            // 파일을 지우므로 지금 다시 읽으면 안다. 그렇다면 그냥 없다고 하지 않고 정리됐다고 알린다.
            throw new BusinessException(versionRepository.isFileRemoved(documentId, versionNo)
                    ? ErrorCode.VERSION_FILE_REMOVED : ErrorCode.NOT_FOUND);
        }
        return new DocumentFileDownload(resource, version.originalFileName(), version.mimeType());
    }

    /**
     * 지난 버전의 파일로 되돌립니다.
     *
     * <p>기록을 지우고 옛날로 돌아가는 것이 아니라, 그 파일을 새 버전으로 한 번 더 올리는 것과 같다. 그래야
     * 되돌린 것도 기록에 남고, 위키도 다른 교체와 똑같이 AI 가 맞춘다.
     */
    @Transactional
    public DocumentFileReplaceResponse restore(long documentId, int versionNo) {
        Document document = management.findManageableForUpdate(documentId);
        DocumentVersion version = findVersionWithFile(documentId, versionNo);
        return management.replaceWithStoredFile(document, new DocumentManagementService.StoredFile(
                version.originalPath(), version.parsedPath(), version.originalFileName(),
                version.mimeType(), version.fileSize(), version.contentHash(),
                currentMemberProvider.currentMember().memberId(), versionNo), null);
    }

    /**
     * 따로 올린 자료를 기존 자료의 새 버전으로 합칩니다. 올린 자료는 기존 자료에 흡수되어 사라진다.
     *
     * <p>아직 위키에 반영하지 않은 자료만 합칠 수 있다. 이미 반영했다면 위키에서 걷어내는 일이 먼저다.
     *
     * @param contentHash 화면에서 본 파일의 해시
     */
    @Transactional
    public DocumentFileReplaceResponse mergeAsNewVersion(
            long documentId, long uploadedDocumentId, String contentHash
    ) {
        if (documentId == uploadedDocumentId) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "서로 다른 자료를 골라주세요.");
        }
        // 두 사람이 서로 반대로 합치려 해도 멈추지 않게 언제나 번호순으로 잠근다.
        documentRepository.findAllByIdForUpdate(List.of(documentId, uploadedDocumentId));
        Document document = management.findManageableForUpdate(documentId);
        Document uploaded = management.findManageableForUpdate(uploadedDocumentId);
        if (!management.isUnprocessed(uploaded)) {
            throw new BusinessException(ErrorCode.INVALID_DOCUMENT_STATUS, "아직 위키에 반영하지 않은 자료만 합칠 수 있습니다.");
        }
        // 남이 올린 승인 전 자료를 합치면 승인한 것과 같다. 본 뒤에 파일이 바뀌었으면 승인처럼 거절한다.
        boolean reviewing = !uploaded.isApproved()
                && uploaded.uploaderId() != currentMemberProvider.currentMember().memberId();
        if (reviewing && (contentHash == null || !contentHash.equals(uploaded.contentHash()))) {
            throw new BusinessException(ErrorCode.DOCUMENT_CHANGED);
        }
        if (!document.isClassified()) {
            throw new BusinessException(ErrorCode.INVALID_DOCUMENT_STATUS, "공간을 정한 자료에만 합칠 수 있습니다.");
        }
        DocumentFileReplaceResponse response = management.replaceWithStoredFile(
                document, new DocumentManagementService.StoredFile(
                        uploaded.originalPath(), null, uploaded.originalFileName(),
                        uploaded.mimeType(), uploaded.fileSize(), uploaded.contentHash(),
                        uploaded.uploaderId(), null), uploadedDocumentId);
        activityLog.record(currentMemberProvider.currentMember().memberId(), ActivityAction.DOCUMENT_MERGED,
                document.scopeKey(), document.originalFileName(),
                "%s 님이 올린 '%s' 을(를) 새 버전으로 합침".formatted(
                        memberRepository.findById(uploaded.uploaderId()).map(Member::getName).orElse("알 수 없음"),
                        uploaded.originalFileName()));
        eraser.erase(uploaded);
        return response;
    }

    /**
     * 공간에 이미 있는 자료 중 같은 자료로 보이는 것을 찾습니다. 합칠지는 사람이 정한다.
     *
     * @param scopeKey 둘 공간. 비우면 지금 있는 공간
     */
    @Transactional(readOnly = true)
    public SimilarDocumentListResponse findSimilar(long documentId, String scopeKey) {
        Document document = management.findReadableDocument(documentId);
        String targetScopeKey = scopeKey == null || scopeKey.isBlank() ? document.scopeKey() : scopeKey.trim();
        management.requireReadableScope(targetScopeKey);
        List<SimilarDocumentListResponse.Item> items = documentRepository
                .findByScopeKeyAndDocumentCategoryIdIsNotNull(targetScopeKey).stream()
                .filter(candidate -> !candidate.id().equals(document.id()))
                .filter(candidate -> candidate.status() != DocumentStatus.DELETING)
                .filter(candidate -> candidate.approval() != DocumentApproval.REJECTED)
                .filter(management.readableByCurrentMember())
                .map(candidate -> Candidate.of(document, candidate))
                .filter(Candidate::isWorthShowing)
                .sorted(Comparator.comparing(Candidate::sameFile).thenComparing(Candidate::similarity).reversed()
                        .thenComparing(candidate -> candidate.document().id(), Comparator.reverseOrder()))
                .limit(MAX_CANDIDATES)
                .map(candidate -> candidate.toItem(management.relatedWikis(candidate.document())))
                .toList();
        return new SimilarDocumentListResponse(items);
    }

    private record Candidate(Document document, boolean sameFile, double similarity) {

        static Candidate of(Document uploaded, Document existing) {
            return new Candidate(
                    existing,
                    uploaded.contentHash() != null && uploaded.contentHash().equals(existing.contentHash()),
                    DocumentName.similarity(uploaded.originalFileName(), existing.originalFileName()));
        }

        boolean isWorthShowing() {
            return sameFile || DocumentName.isSimilar(similarity);
        }

        SimilarDocumentListResponse.Item toItem(List<DocumentDetailResponse.RelatedWikiResponse> relatedWikis) {
            String match = sameFile ? "same_file" : similarity == 1 ? "same_name" : "similar_name";
            return new SimilarDocumentListResponse.Item(
                    String.valueOf(document.id()), document.originalFileName(), match, document.versionNo(),
                    document.status().name().toLowerCase(), document.approval().name().toLowerCase(),
                    document.updatedAt(), relatedWikis);
        }
    }

    private DocumentVersion findVersionWithFile(long documentId, int versionNo) {
        DocumentVersion version = versionRepository.findByDocumentIdAndVersionNo(documentId, versionNo)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (version.isFileRemoved()) {
            throw new BusinessException(ErrorCode.VERSION_FILE_REMOVED);
        }
        return version;
    }

    private Map<Long, String> memberNames(Document document, List<DocumentVersion> past) {
        Set<Long> ids = new HashSet<>(past.stream().map(DocumentVersion::replacedBy).toList());
        ids.add(document.uploaderId());
        return memberRepository.findAllById(ids).stream().collect(Collectors.toMap(Member::getId, Member::getName));
    }

    private static DocumentUploaderResponse uploader(long memberId, Map<Long, String> names) {
        String name = names.get(memberId);
        return name == null ? null : new DocumentUploaderResponse(String.valueOf(memberId), name);
    }
}
