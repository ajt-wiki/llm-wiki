package com.ajt.backend.domain.document.api;

import com.ajt.backend.domain.document.service.DeletedDocumentService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 「지운 자료」: 지운 뒤 30일 동안 남은 자료를 보고, 되살리거나 완전히 지웁니다. */
@RestController
@RequestMapping("/api/v1/deleted-documents")
public class DeletedDocumentController {

    private final DeletedDocumentService deletedDocuments;

    public DeletedDocumentController(DeletedDocumentService deletedDocuments) {
        this.deletedDocuments = deletedDocuments;
    }

    @GetMapping
    public DeletedDocumentListResponse list() {
        return deletedDocuments.findDeleted();
    }

    @PostMapping("/{documentId}/restore")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DeletedDocumentRestoreResponse restore(@PathVariable long documentId) {
        return deletedDocuments.restore(documentId);
    }

    @DeleteMapping("/{documentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void erase(@PathVariable long documentId) {
        deletedDocuments.erase(documentId);
    }
}
