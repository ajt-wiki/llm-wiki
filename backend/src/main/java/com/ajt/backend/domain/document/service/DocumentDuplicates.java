package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

/**
 * 한 공간에 같은 파일이 두 번 등록되지 않게 합니다.
 *
 * <p>먼저 조회해서 알려 주지만, 두 사람이 동시에 등록하면 둘 다 「없다」고 읽는다. 그래서 마지막 판단은 DB 의
 * 부분 유니크 인덱스({@value #UNIQUE_INDEX})가 하고, 여기서는 그 거절을 알아볼 수 있는 안내로 바꾼다.
 *
 * <p>분류 전 자료는 검사하지 않는다. 아직 어느 공간에 둘지 정하지 않아 임시 공간에 있기 때문이다.
 */
@Component
public class DocumentDuplicates {

    static final String UNIQUE_INDEX = "uk_document_scope_content";

    private final DocumentRepository documentRepository;

    public DocumentDuplicates(DocumentRepository documentRepository) {
        this.documentRepository = documentRepository;
    }

    /**
     * 공간에 같은 파일이 있으면 거절합니다.
     *
     * @param fileName 등록하려는 파일. 여러 개를 한 번에 올릴 때 어느 것이 걸렸는지 알려 준다
     * @param exceptDocumentId 비교에서 뺄 자료. 없으면 {@code null}
     */
    void requireAbsent(String scopeKey, String fileName, String contentHash, Long exceptDocumentId) {
        if (contentHash == null) {
            return;
        }
        documentRepository.findSameContent(
                scopeKey, contentHash, exceptDocumentId == null ? 0 : exceptDocumentId).ifPresent(existing -> {
                    // 승인 전 자료는 올린 사람과 관리자만 볼 수 있어 이름을 알리지 않는다.
                    throw duplicate(existing.isApproved()
                            ? "'%s' 은(는) 이 공간에 이미 있는 '%s' 와(과) 내용이 같습니다."
                                    .formatted(fileName, existing.originalFileName())
                            : "'%s' 와(과) 내용이 같은 파일이 이 공간에서 승인을 기다리고 있습니다.".formatted(fileName));
                });
    }

    /** 저장하다 유니크 인덱스에 걸리면 같은 안내로 바꿉니다. */
    <T> T rejectingRace(Supplier<T> save) {
        try {
            return save.get();
        } catch (DataIntegrityViolationException exception) {
            if (isDuplicate(exception)) {
                throw duplicate("방금 다른 사람이 이 공간에 같은 파일을 등록했습니다.");
            }
            throw exception;
        }
    }

    Document saveAndFlush(Document document) {
        return rejectingRace(() -> documentRepository.saveAndFlush(document));
    }

    private static boolean isDuplicate(DataIntegrityViolationException exception) {
        String message = exception.getMostSpecificCause().getMessage();
        return message != null && message.contains(UNIQUE_INDEX);
    }

    private static BusinessException duplicate(String message) {
        return new BusinessException(ErrorCode.DUPLICATE_DOCUMENT, message);
    }
}
