package com.ajt.backend.domain.document.api;

import com.ajt.backend.domain.document.service.DocumentVersionService;
import jakarta.validation.Valid;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/documents/{documentId}")
public class DocumentVersionController {

    private final DocumentVersionService versionService;

    public DocumentVersionController(DocumentVersionService versionService) {
        this.versionService = versionService;
    }

    @GetMapping("/versions")
    public DocumentVersionListResponse versions(@PathVariable long documentId) {
        return versionService.findVersions(documentId);
    }

    @GetMapping("/versions/{versionNo}/file")
    public ResponseEntity<Resource> downloadVersion(@PathVariable long documentId, @PathVariable int versionNo) {
        return DocumentUploadController.toResponse(versionService.downloadVersion(documentId, versionNo));
    }

    @PostMapping("/versions/{versionNo}/restore")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DocumentFileReplaceResponse restore(@PathVariable long documentId, @PathVariable int versionNo) {
        return versionService.restore(documentId, versionNo);
    }

    @PostMapping("/versions")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DocumentFileReplaceResponse merge(
            @PathVariable long documentId, @Valid @RequestBody DocumentMergeRequest request
    ) {
        return versionService.mergeAsNewVersion(
                documentId, request.uploadedDocumentId(), request.contentHash());
    }

    @GetMapping("/similar")
    public SimilarDocumentListResponse similar(
            @PathVariable long documentId, @RequestParam(name = "scopeKey", required = false) String scopeKey
    ) {
        return versionService.findSimilar(documentId, scopeKey);
    }
}
