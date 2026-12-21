package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.activity.ActivityAction;
import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.document.api.DeletedDocumentListResponse;
import com.ajt.backend.domain.document.api.DeletedDocumentRestoreResponse;
import com.ajt.backend.domain.document.api.DocumentUploaderResponse;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 「지운 자료」입니다. 공간에 들어간 자료를 지우면 위키에서 뺀 뒤 여기로 와서 {@value Document#TRASH_DAYS}일 동안
 * 남는다. 그 공간의 관리자는 되살리거나 바로 완전히 지울 수 있고, 기한이 지나면 지난 버전까지 파일째 지운다.
 */
@Service
public class DeletedDocumentService {

    private static final Logger log = LoggerFactory.getLogger(DeletedDocumentService.class);

    private final CurrentMemberProvider currentMemberProvider;
    private final SpaceAccessPolicy spaceAccessPolicy;
    private final DocumentRepository documentRepository;
    private final DocumentCategoryRepository categoryRepository;
    private final WikiScopeRepository scopeRepository;
    private final MemberRepository memberRepository;
    private final DocumentManagementService management;
    private final DocumentDuplicates duplicates;
    private final DocumentEraser eraser;
    private final ActivityLogService activityLog;
    private final TransactionTemplate transaction;

    public DeletedDocumentService(
            CurrentMemberProvider currentMemberProvider,
            SpaceAccessPolicy spaceAccessPolicy,
            DocumentRepository documentRepository,
            DocumentCategoryRepository categoryRepository,
            WikiScopeRepository scopeRepository,
            MemberRepository memberRepository,
            DocumentManagementService management,
            DocumentDuplicates duplicates,
            DocumentEraser eraser,
            ActivityLogService activityLog,
            PlatformTransactionManager transactionManager
    ) {
        this.currentMemberProvider = currentMemberProvider;
        this.spaceAccessPolicy = spaceAccessPolicy;
        this.documentRepository = documentRepository;
        this.categoryRepository = categoryRepository;
        this.scopeRepository = scopeRepository;
        this.memberRepository = memberRepository;
        this.management = management;
        this.duplicates = duplicates;
        this.eraser = eraser;
        this.activityLog = activityLog;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** 관리하는 공간에서 지운 자료입니다. 최근에 지운 것이 먼저다. */
    @Transactional(readOnly = true)
    public DeletedDocumentListResponse findDeleted() {
        SpaceAccess access = spaceAccessPolicy.resolve(currentMemberProvider.currentMember().memberId());
        if (!access.managesAnySpace()) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        List<Document> deleted = documentRepository.findDeletedIn(access.managedScopeKeys());
        Map<Long, String> categoryNames = categoryRepository.findAllById(deleted.stream()
                        .map(Document::documentCategoryId).filter(Objects::nonNull).distinct().toList()).stream()
                .collect(Collectors.toMap(DocumentCategory::id, DocumentCategory::name));
        Map<String, String> spaceNames = scopeRepository.findAllById(
                        deleted.stream().map(Document::scopeKey).distinct().toList()).stream()
                .collect(Collectors.toMap(WikiScope::scopeKey, WikiScope::name));
        Map<Long, String> memberNames = memberRepository.findAllById(
                        deleted.stream().map(Document::deletedBy).distinct().toList()).stream()
                .collect(Collectors.toMap(Member::getId, Member::getName));
        return new DeletedDocumentListResponse(deleted.stream()
                .map(document -> new DeletedDocumentListResponse.Item(
                        String.valueOf(document.id()),
                        document.originalFileName(),
                        document.mimeType(),
                        document.fileSize(),
                        document.versionNo(),
                        categoryNames.get(document.documentCategoryId()),
                        document.scopeKey(),
                        spaceNames.get(document.scopeKey()),
                        new DocumentUploaderResponse(
                                String.valueOf(document.deletedBy()), memberNames.get(document.deletedBy())),
                        document.deletedAt(),
                        document.purgeAt()))
                .toList());
    }

    /**
     * 지운 자료를 되살립니다. 지울 때 위키에서 뺐으므로 AI 가 다시 읽어 위키에 넣는다. 지난 버전은 그대로 남아 있다.
     * 그사이 같은 파일이 공간에 다시 올라왔으면 거절한다.
     */
    @Transactional
    public DeletedDocumentRestoreResponse restore(long documentId) {
        long memberId = currentMemberProvider.currentMember().memberId();
        Document document = findManageableDeletedForUpdate(memberId, documentId);
        duplicates.requireAbsent(document.scopeKey(), document.originalFileName(), document.contentHash(), document.id());
        document.restoreFromTrash();
        duplicates.saveAndFlush(document);
        AiJob job = management.reprocessDocument(memberId, document);
        activityLog.record(memberId, ActivityAction.DOCUMENT_UNDELETED,
                document.scopeKey(), document.originalFileName(), null);
        return new DeletedDocumentRestoreResponse(
                String.valueOf(document.id()), String.valueOf(job.id()), job.status().name().toLowerCase());
    }

    /** 기한을 기다리지 않고 지운 자료를 지난 버전까지 파일째 지웁니다. 되돌릴 수 없다. */
    @Transactional
    public void erase(long documentId) {
        long memberId = currentMemberProvider.currentMember().memberId();
        Document document = findManageableDeletedForUpdate(memberId, documentId);
        activityLog.record(memberId, ActivityAction.DOCUMENT_PURGED,
                document.scopeKey(), document.originalFileName(), "「지운 자료」에서 완전히 지움");
        eraser.erase(document);
    }

    // 새벽 시각으로 정하면 밤에 꺼 두는 서버에서는 한 번도 돌지 않는다. 켜진 뒤로 센다.
    @Scheduled(initialDelayString = "PT1H", fixedDelayString = "PT24H")
    void purgeDaily() {
        int purged = purgeExpired();
        if (purged > 0) {
            log.info("기한이 지난 자료 {}개를 파일째 지웠습니다", purged);
        }
    }

    /**
     * 기한이 지난 자료를 지난 버전까지 파일째 지웁니다. 지운 지 30일이 지난 자료와, 공간을 정하지 않고 올린 지 30일이
     * 지난 자료다. 자료 하나씩 따로 커밋해, 하나가 실패해도 나머지는 지운다.
     *
     * @return 지운 자료의 수
     */
    public int purgeExpired() {
        Instant before = Instant.now().minus(Duration.ofDays(Document.TRASH_DAYS));
        int purged = 0;
        for (long documentId : documentRepository.findIdsDeletedBefore(before)) {
            purged += purgeOne(documentId, () -> purge(documentId, before));
        }
        for (long documentId : documentRepository.findIdsUnclassifiedBefore(before)) {
            purged += purgeOne(documentId, () -> purgeUnclassified(documentId, before));
        }
        return purged;
    }

    private int purgeOne(long documentId, Supplier<Boolean> purge) {
        try {
            return Boolean.TRUE.equals(transaction.execute(status -> purge.get())) ? 1 : 0;
        } catch (RuntimeException exception) {
            log.warn("기한이 지난 자료 {}를 지우지 못했습니다. 다음에 다시 합니다", documentId, exception);
            return 0;
        }
    }

    /** 잠근 뒤 다시 봅니다. 그사이 되살렸으면 지우지 않는다. */
    private boolean purge(long documentId, Instant deletedBefore) {
        Document document = documentRepository.findByIdForUpdate(documentId).orElse(null);
        if (document == null || !document.isDeleted() || !document.deletedAt().isBefore(deletedBefore)) {
            return false;
        }
        activityLog.record(document.deletedBy(), ActivityAction.DOCUMENT_PURGED, document.scopeKey(),
                document.originalFileName(), "자동 정리: 지운 지 %d일이 지나 파일까지 지움".formatted(Document.TRASH_DAYS));
        eraser.erase(document);
        return true;
    }

    /**
     * 공간을 정하지 않은 자료는 올린 사람만 보고, AI 도 읽지 않는다. 30일 동안 공간을 정하지 않았으면 잊은 것으로 보고
     * 알리지 않고 지운다. 30일은 마지막으로 고친 때(파일을 바꾸면 그때)부터 센다 — 어제 파일을 바꾼 자료는 쓰는 중이다.
     * 파일은 다른 자료처럼 정리 목록에 적고 지운다. 잠근 뒤 다시 본다 — 그사이 공간을 정했으면 둔다.
     */
    private boolean purgeUnclassified(long documentId, Instant touchedBefore) {
        Document document = documentRepository.findByIdForUpdate(documentId).orElse(null);
        if (document == null || document.isClassified() || document.isDeleted()
                || !document.createdAt().isBefore(touchedBefore) || !document.updatedAt().isBefore(touchedBefore)) {
            return false;
        }
        eraser.erase(document);
        return true;
    }

    /** 지운 자료는 그 공간의 관리자만 다룬다. 볼 수도 없는 공간의 것은 있는지조차 알리지 않는다. */
    private Document findManageableDeletedForUpdate(long memberId, long documentId) {
        Document document = documentRepository.findByIdForUpdate(documentId)
                .filter(Document::isDeleted)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        SpaceAccess access = spaceAccessPolicy.resolve(memberId);
        if (!access.canManage(document.scopeKey())) {
            throw new BusinessException(access.canRead(document.scopeKey()) ? ErrorCode.FORBIDDEN : ErrorCode.NOT_FOUND);
        }
        return document;
    }
}
