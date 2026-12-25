package com.ajt.backend.domain.wiki.service;

import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.wiki.api.WikiDetailResponse;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Wiki 상세 화면에 보일 내용을 모읍니다. 상세 조회와 채팅으로 고친 결과가 함께 쓴다 — 근거 자료로 무엇을 보일지와
 * 관련 Wiki 를 양쪽에서 읽는 규칙이 두 화면에서 어긋나지 않게 한 곳에 둔다.
 */
@Component
@RequiredArgsConstructor
class WikiDetailAssembler {

    private final WikiRepository wikiRepository;
    private final WikiCategoryRepository wikiCategoryRepository;
    private final WikiFileStorage wikiFileStorage;
    private final DocumentRepository documentRepository;

    WikiDetailResponse assemble(Wiki wiki) {
        return new WikiDetailResponse(
                String.valueOf(wiki.id()),
                wiki.title(),
                readWikiContent(wiki),
                category(wiki.wikiCategoryId()),
                wiki.scopeKey(),
                evidenceDocumentSummaries(wiki.scopeKey(), wiki.documentRefs()),
                relatedWikis(wiki.scopeKey(), wiki.id(), wiki.wikiRefs()),
                wiki.updatedAt()
        );
    }

    private WikiDetailResponse.Category category(long wikiCategoryId) {
        return wikiCategoryRepository.findById(wikiCategoryId)
                .map(category -> new WikiDetailResponse.Category(
                        String.valueOf(category.id()),
                        category.name()
                ))
                .orElse(null);
    }

    /**
     * 위키의 근거 자료입니다. 그 위키의 공간에 있는 자료만 보인다 — 다른 공간으로 옮긴 자료는 옛 공간에서 빼는 일이
     * 끝나기 전에도 근거로 보이면 안 된다. 옮긴 공간을 볼 수 없는 사람에게 파일을 열어 주게 된다. 지운 자료도 빼고 본다.
     */
    private List<WikiDetailResponse.EvidenceDocument> evidenceDocumentSummaries(
            String scopeKey, List<Long> documentRefs) {
        if (documentRefs.isEmpty()) {
            return List.of();
        }
        Map<Long, Document> documentsById = new LinkedHashMap<>();
        documentRepository.findAllById(documentRefs).stream()
                .filter(document -> scopeKey.equals(document.scopeKey()) && !document.isDeleted())
                .forEach(document -> documentsById.put(document.id(), document));
        return documentRefs.stream()
                .map(documentsById::get)
                .filter(document -> document != null)
                .map(document -> WikiDetailResponse.EvidenceDocument.of(
                        document.id(),
                        document.originalFileName()
                ))
                .toList();
    }

    /**
     * 관련 Wiki 는 무방향입니다 (구판 FR-WIKI-010). 내 목록에 있는 것과 <b>나를 가리키는 것</b>을
     * 합쳐 돌려줍니다.
     *
     * <p>저장이 양쪽 JSON 을 함께 바꾸므로(구판 DR-003) 원칙적으로는 내 목록만 읽어도 충분합니다.
     * 역방향까지 읽는 이유는 두 가지입니다 — 반영 경로가 source 에만 쓰던 기간에 쌓인 반쪽
     * 관계가 보정 전에도 화면에 맞게 보여야 하고, 이후 어떤 경로로 반쪽이 생겨도 화면은
     * 옳아야 합니다. {@code InternalWikiQueryService#relations} 가 이미 같은 방식입니다.
     *
     * <p>순서는 내 목록의 저장 순서 → 나를 가리키는 쪽 id 순이며, 요청마다 달라지면 안 됩니다.
     */
    private List<WikiDetailResponse.RelatedWiki> relatedWikis(
            String scopeKey, long wikiId, List<Long> wikiRefs) {
        List<Wiki> inScope = wikiRepository.findAllByScopeKey(scopeKey);
        Map<Long, Wiki> inScopeById = new LinkedHashMap<>();
        inScope.forEach(candidate -> inScopeById.put(candidate.id(), candidate));

        // 내 목록은 저장된 순서를 지킨다. 화면 순서가 요청마다 흔들리지 않아야 한다.
        Map<Long, Wiki> relatedById = new LinkedHashMap<>();
        for (Long refId : wikiRefs) {
            Wiki related = inScopeById.get(refId);
            if (related != null) {
                relatedById.put(refId, related);
            }
        }
        // 나를 가리키는 쪽은 저장된 순서가 없으므로 id 순으로 고정한다.
        inScope.stream()
                .filter(candidate -> candidate.id() != wikiId)
                .filter(candidate -> candidate.wikiRefs().contains(wikiId))
                .sorted(Comparator.comparing(Wiki::id))
                .forEach(candidate -> relatedById.putIfAbsent(candidate.id(), candidate));

        return relatedById.values().stream()
                .map(related -> new WikiDetailResponse.RelatedWiki(
                        String.valueOf(related.id()),
                        related.pageKey(),
                        related.title()
                ))
                .toList();
    }

    /** Wiki 본문입니다. 아직 파일이 없는 Wiki 는 빈 글이다. */
    String readWikiContent(Wiki wiki) {
        if (wiki.wikiPath() == null || wiki.wikiPath().isBlank()) {
            return "";
        }
        try {
            return wikiFileStorage.readWikiMarkdown(wiki.wikiPath());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
