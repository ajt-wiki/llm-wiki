package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.api.DocumentUploadRequest;
import com.ajt.backend.domain.document.api.DocumentUploadResponse;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.model.WikiScope;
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

    public DocumentUploadService(
            CurrentMemberProvider currentMemberProvider,
            WikiScopeRepository wikiScopeRepository,
            DocumentCategoryRepository documentCategoryRepository,
            DocumentRepository documentRepository,
            DocumentFileStorage fileStorage,
            SpaceAccessPolicy spaceAccessPolicy,
            DocumentDuplicates duplicates
    ) {
        this.currentMemberProvider = currentMemberProvider;
        this.wikiScopeRepository = wikiScopeRepository;
        this.documentCategoryRepository = documentCategoryRepository;
        this.documentRepository = documentRepository;
        this.fileStorage = fileStorage;
        this.spaceAccessPolicy = spaceAccessPolicy;
        this.duplicates = duplicates;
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
            DocumentCategory category = documentCategoryRepository.findById(request.documentCategoryId())
                    .orElseThrow(this::invalidUpload);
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

            // 업로드는 AI 작업을 만들지 않는다(S15P11B106-276). 카테고리·공개 부서가 확정된 뒤
            // POST /ai-jobs 가 작업을 만들고 바로 시작한다(AiJobCreateService).
            return new DocumentUploadResponse(
                    documentIds.stream().map(String::valueOf).toList(),
                    scopeKey,
                    DocumentStatus.UPLOADED.name().toLowerCase(),
                    documents.getFirst().approval().name().toLowerCase(),
                    Instant.now()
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
            if (!approved) {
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

    private BusinessException invalidUpload() {
        return new BusinessException(ErrorCode.INVALID_DOCUMENT_UPLOAD);
    }
}
