package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.api.AiJobCreateResponse;
import com.ajt.backend.domain.document.api.AiJobCreatedJob;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 확정된 문서들로 AI 작업을 만들어 대기열에 넣는 서비스입니다(S15P11B106-276).
 *
 * <p>공간을 정해 올린 관리자의 자료는 올릴 때 바로 작업이 생긴다({@link DocumentUploadService}). 여기서는 공간을 정하지
 * 않고 올린 자료를 다룬다. 관리자가 카테고리와 공간을 정하고 「AI 작업 시작」을 누르면 작업을 만든다.
 *
 * <p>작업은 scope_key 하나에 묶이므로(AiJob.scopeKey), 공개 범위가 다른 문서가 섞여 오면
 * <b>범위별로 작업을 나눠</b> 만든다. 프론트가 미리 묶어 보내지 않아도 되게 하려는 것이다.
 *
 * <p>카테고리가 없는 문서(확정 전 업로드)는 넣을 수 없다. DB가 NULL을 허용하므로
 * ({@code document.document_category_id}) 이 검증이 유일한 방어선이다.
 */
@Service
public class AiJobCreateService {

    private final CurrentMemberProvider currentMemberProvider;
    private final DocumentRepository documentRepository;
    private final AiJobRepository aiJobRepository;
    private final DocumentParseJobLauncher parseJobLauncher;
    private final SpaceAccessPolicy spaceAccessPolicy;

    public AiJobCreateService(
            CurrentMemberProvider currentMemberProvider,
            DocumentRepository documentRepository,
            AiJobRepository aiJobRepository,
            DocumentParseJobLauncher parseJobLauncher,
            SpaceAccessPolicy spaceAccessPolicy
    ) {
        this.currentMemberProvider = currentMemberProvider;
        this.documentRepository = documentRepository;
        this.aiJobRepository = aiJobRepository;
        this.parseJobLauncher = parseJobLauncher;
        this.spaceAccessPolicy = spaceAccessPolicy;
    }

    @Transactional
    public AiJobCreateResponse create(List<Long> documentIds) {
        CurrentMember currentMember = currentMemberProvider.currentMember();
        SpaceAccess access = spaceAccessPolicy.resolve(currentMember.memberId());
        if (!access.managesAnySpace()) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (documentIds == null || documentIds.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "documentIds는 하나 이상이어야 합니다.");
        }

        List<Long> distinctIds = documentIds.stream().distinct().toList();
        // 지운 자료는 「지운 자료」에서 되살리기 전에는 없는 자료다.
        List<Document> documents = documentRepository.findAllByIdForUpdate(distinctIds).stream()
                .filter(document -> !document.isDeleted())
                .toList();
        if (documents.size() != distinctIds.size()) {
            throw new BusinessException(ErrorCode.DOCUMENT_NOT_FOUND);
        }

        Set<Long> activeDocumentIds = aiJobRepository.findAllByStatusIn(
                        List.of(AiJobStatus.WAITING, AiJobStatus.PROCESSING)).stream()
                .flatMap(job -> job.documentIds().stream())
                .collect(Collectors.toSet());
        Map<String, List<Long>> idsByScope = new LinkedHashMap<>();
        Map<Long, Document> byId = new LinkedHashMap<>();
        documents.forEach(document -> byId.put(document.id(), document));
        for (Long id : distinctIds) {
            Document document = byId.get(id);
            validate(document, access);
            if (activeDocumentIds.contains(id)) {
                throw new BusinessException(ErrorCode.DOCUMENT_ALREADY_IN_JOB,
                        "AI 작업을 기다리는 자료입니다: 「%s」. 그 작업이 끝난 뒤에 다시 시작해 주세요."
                                .formatted(document.originalFileName()));
            }
            idsByScope.computeIfAbsent(document.scopeKey(), key -> new ArrayList<>()).add(document.id());
        }

        List<AiJobCreatedJob> createdJobs = new ArrayList<>();
        for (Map.Entry<String, List<Long>> entry : idsByScope.entrySet()) {
            String scopeKey = entry.getKey();
            AiJob job = aiJobRepository.save(AiJob.waiting(
                    currentMember.memberId(),
                    scopeKey,
                    scopeKey + "/jobs/" + UUID.randomUUID(),
                    entry.getValue()
            ));
            parseJobLauncher.launch(job);
            createdJobs.add(new AiJobCreatedJob(
                    String.valueOf(job.id()),
                    scopeKey,
                    job.status().name().toLowerCase(),
                    entry.getValue().stream().map(String::valueOf).toList()
            ));
        }

        return new AiJobCreateResponse(createdJobs);
    }

    private void validate(Document document, SpaceAccess access) {
        if (!document.isClassified()) {
            throw new BusinessException(
                    ErrorCode.INVALID_REQUEST, "카테고리가 지정되지 않은 문서는 AI 작업을 시작할 수 없습니다.");
        }
        // 관리하는 공간의 문서만 위키에 반영할 수 있다. 그 밖은 존재를 숨긴다.
        if (!access.canManage(document.scopeKey())) {
            throw new BusinessException(ErrorCode.DOCUMENT_NOT_FOUND);
        }
        if (!document.isApproved()) {
            throw new BusinessException(ErrorCode.INVALID_DOCUMENT_STATUS, "승인된 자료만 AI 작업을 시작할 수 있습니다.");
        }
        // 이미 처리 중이거나 끝난 문서는 다시 넣지 않는다. 재처리는 retry·PATCH 경로가 담당한다.
        // 여러 파일을 한꺼번에 시작하므로 어느 파일이 왜 안 되는지 알린다.
        if (document.status() != DocumentStatus.UPLOADED) {
            throw notWaiting(document);
        }
    }

    private static BusinessException notWaiting(Document document) {
        String name = document.originalFileName();
        return switch (document.status()) {
            case PARSING, PROCESSING, DELETING -> new BusinessException(ErrorCode.DOCUMENT_IN_PROGRESS,
                    "AI가 읽는 중인 자료입니다: 「%s」. 다 읽은 뒤에 다시 시작해 주세요.".formatted(name));
            case COMPLETED -> new BusinessException(ErrorCode.DOCUMENT_ALREADY_PROCESSED,
                    "이미 위키에 반영한 자료입니다: 「%s」. 다시 시작하지 않아도 됩니다.".formatted(name));
            default -> new BusinessException(ErrorCode.DOCUMENT_ALREADY_PROCESSED,
                    "AI 작업이 실패했거나 멈춘 자료입니다: 「%s」. 그 자료의 「다시 시도」를 눌러 주세요.".formatted(name));
        };
    }
}
