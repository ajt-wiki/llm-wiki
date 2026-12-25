package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.global.ai.client.WikiDocumentChangeType;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 재처리 작업이 문서별로 FastAPI에 보낼 {@code changeType}과, 걷어내기에 필요한 옛 파싱 본문입니다.
 *
 * <p>작업을 만들 때 {@code ai_job} 행에 함께 저장하고({@link #recordTo}), 작업자가 집어 갈 때 그 행에서
 * 다시 읽습니다({@link #of}). 메모리로 넘기면 서버가 꺼질 때 무엇을 하려던 작업인지 사라집니다.
 *
 * <p>계획에 없는 문서는 {@link WikiDocumentChangeType#DOCUMENT_ADDED}로 처리합니다. 업로드와
 * 재시도는 계획 없이 실행되어 기존 동작이 그대로 유지됩니다.
 */
public record DocumentReprocessPlan(
        Map<Long, WikiDocumentChangeType> changeTypes,
        Map<Long, String> removedParsedMarkdowns
) {
    private static final DocumentReprocessPlan ADDED = new DocumentReprocessPlan(Map.of(), Map.of());

    public DocumentReprocessPlan {
        changeTypes = Map.copyOf(changeTypes);
        removedParsedMarkdowns = Map.copyOf(removedParsedMarkdowns);
    }

    /** 업로드·재시도처럼 문서를 새로 반영하는 기본 계획입니다. */
    public static DocumentReprocessPlan added() {
        return ADDED;
    }

    /**
     * 문서 1건을 이 범위에서 걷어내는 계획입니다.
     *
     * <p>옛 파싱 본문은 계약({@code removedParsedMarkdown})의 필수 값이므로 비어 있으면 만들 수
     * 없습니다. 본문을 읽지 못한 경우 호출자가 걷어내기 작업 자체를 만들지 않습니다.
     */
    public static DocumentReprocessPlan removed(long documentId, String removedParsedMarkdown) {
        if (removedParsedMarkdown == null || removedParsedMarkdown.isBlank()) {
            throw new IllegalArgumentException("걷어내기에는 옛 파싱 본문이 필요합니다: documentId=" + documentId);
        }
        return new DocumentReprocessPlan(
                Map.of(documentId, WikiDocumentChangeType.DOCUMENT_REMOVED),
                Map.of(documentId, removedParsedMarkdown)
        );
    }

    /**
     * 문서 1건의 원본 파일이 교체된 계획입니다. (FR-DOC-003 파일 교체)
     *
     * <p>옛 파싱 본문이 없으면 {@link #added()}로 강등한다. 교체는 같은 범위에 새 내용을 반영하는
     * 것이어서 방향이 어긋나지 않고, 옛 내용을 걷어내지 못하는 한계만 남는다. (걷어내기와 다른
     * 점이다 — 그쪽은 폴백하면 지우려던 문서를 다시 넣게 되므로 작업을 만들지 않는다.)
     */
    public static DocumentReprocessPlan replaced(long documentId, String removedParsedMarkdown) {
        if (removedParsedMarkdown == null || removedParsedMarkdown.isBlank()) {
            return ADDED;
        }
        return new DocumentReprocessPlan(
                Map.of(documentId, WikiDocumentChangeType.DOCUMENT_REPLACED),
                Map.of(documentId, removedParsedMarkdown)
        );
    }

    /** 작업 행에 적힌 계획을 읽습니다. 옛 본문은 문서가 하나뿐인 작업에만 있습니다. */
    static DocumentReprocessPlan of(AiJob job) {
        Map<Long, WikiDocumentChangeType> changeTypes = new LinkedHashMap<>();
        job.documentChangeTypes().forEach((documentId, changeType) ->
                changeTypes.put(Long.valueOf(documentId), WikiDocumentChangeType.fromValue(changeType)));
        Map<Long, String> removedMarkdowns = job.removedMarkdown() == null
                ? Map.of()
                : Map.of(job.documentIds().getFirst(), job.removedMarkdown());
        return new DocumentReprocessPlan(changeTypes, removedMarkdowns);
    }

    /** 이 계획을 작업 행에 적습니다. */
    void recordTo(AiJob job) {
        Map<String, String> stored = new LinkedHashMap<>();
        changeTypes.forEach((documentId, changeType) ->
                stored.put(String.valueOf(documentId), changeType.value()));
        job.recordPlan(stored, removedParsedMarkdowns.values().stream().findFirst().orElse(null));
    }

    public WikiDocumentChangeType changeTypeOf(long documentId) {
        return changeTypes.getOrDefault(documentId, WikiDocumentChangeType.DOCUMENT_ADDED);
    }

    /** 걷어내기·교체 대상이 아니면 {@code null}입니다. */
    public String removedParsedMarkdownOf(long documentId) {
        return removedParsedMarkdowns.get(documentId);
    }
}
