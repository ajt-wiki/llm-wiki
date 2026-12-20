package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.repository.DocumentRepository;

/**
 * 다른 공간으로 옮겨 간 자료를 옮기기 전 공간의 위키에서 빼지 못한 것을 적어 둡니다.
 *
 * <p>작업이 실패하든, 취소되든, 작업자가 사라져 멈추든 똑같이 적는다. 하나라도 빠지면 옛 공간의 위키에 내용이 남은 것을
 * 아무도 모른다. 옮겨 간 자료의 상태는 새 공간의 작업이 맡으므로 건드리지 않는다.
 */
final class PendingRemovals {

    private PendingRemovals() {
    }

    /** @return 이 작업의 공간에서 옮겨 간 자료라 적어 두었으면 {@code true}. 그 공간에 있는 자료면 아무것도 하지 않는다. */
    static boolean recordIfMovedAway(DocumentRepository documents, AiJob job, Document document) {
        if (job.scopeKey().equals(document.scopeKey())) {
            return false;
        }
        // 작업이 들고 있던 옛 본문을 함께 적는다. 작업 행의 본문은 작업이 끝나면 지운다.
        String markdown = DocumentReprocessPlan.of(job).removedParsedMarkdownOf(document.id());
        if (markdown == null && job.scopeKey().equals(document.pendingRemovalScopeKey())) {
            markdown = document.pendingRemovalMarkdown();
        }
        documents.markRemovalPending(document.id(), job.scopeKey(), markdown);
        return true;
    }
}
