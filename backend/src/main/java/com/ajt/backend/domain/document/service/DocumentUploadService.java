package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.api.DocumentUploadRequest;
import com.ajt.backend.domain.document.api.DocumentUploadResponse;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class DocumentUploadService {

    private final CurrentMemberProvider currentMemberProvider;
    private final WikiScopeRepository wikiScopeRepository;
    private final DocumentCategoryRepository documentCategoryRepository;
    private final DocumentRepository documentRepository;
    private final DocumentFileStorage fileStorage;
    private final SpaceAccessPolicy spaceAccessPolicy;
    private final DocumentDuplicates duplicates;
    private final AiJobRepository aiJobRepository;
    private final DocumentParseJobLauncher parseJobLauncher;

    public DocumentUploadService(
            CurrentMemberProvider currentMemberProvider,
            WikiScopeRepository wikiScopeRepository,
            DocumentCategoryRepository documentCategoryRepository,
            DocumentRepository documentRepository,
            DocumentFileStorage fileStorage,
            SpaceAccessPolicy spaceAccessPolicy,
            DocumentDuplicates duplicates,
            AiJobRepository aiJobRepository,
            DocumentParseJobLauncher parseJobLauncher
    ) {
        this.currentMemberProvider = currentMemberProvider;
        this.wikiScopeRepository = wikiScopeRepository;
        this.documentCategoryRepository = documentCategoryRepository;
        this.documentRepository = documentRepository;
        this.fileStorage = fileStorage;
        this.spaceAccessPolicy = spaceAccessPolicy;
        this.duplicates = duplicates;
        this.aiJobRepository = aiJobRepository;
        this.parseJobLauncher = parseJobLauncher;
    }

    @Transactional
    public DocumentUploadResponse upload(DocumentUploadRequest request) {
        CurrentMember currentMember = currentMemberProvider.currentMember();
        SpaceAccess access = spaceAccessPolicy.resolve(currentMember.memberId());
        // 공간을 정하지 않은 파일은 올린 사람에게만 보인다. scope_key 는 비울 수 없어 전체 공개 공간에 둔다.
        String scopeKey = request.isClassified() ? request.scopeKey() : WikiScope.ALL_KEY;
        if (request.isClassified() && !access.canRead(scopeKey)) {
            throw new BusinessException(ErrorCode.WIKI_SCOPE_NOT_FOUND);
        }
        // 관리자가 올리면 바로 쓸 수 있고, 구성원이 올리면 관리자의 승인을 기다린다.
        boolean approved = request.isClassified() && access.canManage(scopeKey);
        Long categoryId = null;
        if (request.isClassified()) {
            // 카테고리를 먼저 잠근다. 공간·카테고리 삭제는 이 행을 쓰기 잠금으로 잡으므로, 삭제 중이면 끝나길 기다렸다가
            // 지워졌다고 알린다. 공간 삭제와 같은 순서(카테고리 → 공간)라 공간은 자료를 넣을 때 외래 키 검사가 잡아도 된다.
            DocumentCategory category = documentCategoryRepository.findByIdForShare(request.documentCategoryId())
                    .orElseThrow(() -> missingCategory(scopeKey));
            if (!category.belongsToScope(scopeKey)) {
                throw invalidUpload();
            }
            categoryId = category.id();
        }

        if (WikiScope.ALL_KEY.equals(scopeKey) && !wikiScopeRepository.existsById(scopeKey)) {
            wikiScopeRepository.save(WikiScope.all());
        }

        List<String> storedPaths = new ArrayList<>();
        try {
            List<Document> documents =
                    saveDocuments(request, currentMember.memberId(), categoryId, scopeKey, approved, storedPaths);
            List<Long> documentIds = documents.stream().map(Document::id).toList();

            // 공간 관리자가 공간을 정해 올렸으면 더 기다릴 것이 없다. AI 가 바로 읽는다 — 「내 자료 → 자료 올리기」로
            // 올린 자료가 아무도 시작하지 않아 영영 읽히지 않던 일을 막는다. 공간을 정하지 않은 파일은 문서 관리에서
            // 분류를 마친 뒤 POST /ai-jobs 가(S15P11B106-276), 승인을 기다리는 파일은 승인이 작업을 만든다.
            AiJob job = approved ? startReading(currentMember.memberId(), scopeKey, documentIds) : null;
            return new DocumentUploadResponse(
                    documentIds.stream().map(String::valueOf).toList(),
                    scopeKey,
                    DocumentStatus.UPLOADED.name().toLowerCase(),
                    documents.getFirst().approval().name().toLowerCase(),
                    Instant.now(),
                    job == null ? null : String.valueOf(job.id())
            );
        } catch (RuntimeException exception) {
            deleteStoredFiles(storedPaths);
            throw exception;
        }
    }

    private List<Document> saveDocuments(
            DocumentUploadRequest request,
            long uploaderId,
            Long documentCategoryId,
            String scopeKey,
            boolean approved,
            List<String> storedPaths
    ) {
        List<Document> documents = new ArrayList<>();
        for (MultipartFile file : request.files()) {
            Document uploaded = Document.uploaded(
                    uploaderId,
                    documentCategoryId,
                    scopeKey,
                    file.getOriginalFilename(),
                    "pending",
                    file.getContentType(),
                    file.getSize()
            );
            uploaded.recordContentHash(ContentHash.of(file));
            if (approved) {
                uploaded.approveOnUpload();
            } else {
                uploaded.requestApproval();
            }
            if (uploaded.isClassified()) {
                duplicates.requireAbsent(scopeKey, uploaded.originalFileName(), uploaded.contentHash(), null);
            }
            Document document = duplicates.rejectingRace(() -> documentRepository.save(uploaded));
            String storedPath = storeOriginal(scopeKey, document.id(), file);
            storedPaths.add(storedPath);
            document.changeOriginalPath(storedPath);
            documents.add(document);
        }
        return documents;
    }

    private String storeOriginal(String scopeKey, long documentId, MultipartFile file) {
        try {
            return fileStorage.storeOriginal(scopeKey, documentId, file);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private void deleteStoredFiles(List<String> storedPaths) {
        List<String> reversedPaths = new ArrayList<>(storedPaths);
        Collections.reverse(reversedPaths);
        for (String storedPath : reversedPaths) {
            try {
                fileStorage.delete(storedPath);
            } catch (IOException ignored) {
            }
        }
    }

    /** 함께 올린 파일은 한 공간에 있으므로 작업 하나로 읽는다. 작업은 커밋된 뒤에 돈다. */
    private AiJob startReading(long requesterId, String scopeKey, List<Long> documentIds) {
        AiJob job = aiJobRepository.save(
                AiJob.waiting(requesterId, scopeKey, scopeKey + "/jobs/" + UUID.randomUUID(), documentIds));
        parseJobLauncher.launch(job);
        return job;
    }

    private BusinessException invalidUpload() {
        return new BusinessException(ErrorCode.INVALID_DOCUMENT_UPLOAD);
    }

    /** 고른 카테고리가 없습니다. 공간째 지워졌으면 공간이 없다고 알린다. */
    private BusinessException missingCategory(String scopeKey) {
        return wikiScopeRepository.existsById(scopeKey)
                ? new BusinessException(ErrorCode.INVALID_DOCUMENT_UPLOAD, "고른 카테고리가 없습니다. 카테고리를 다시 골라 주세요.")
                : new BusinessException(ErrorCode.WIKI_SCOPE_NOT_FOUND);
    }
}
