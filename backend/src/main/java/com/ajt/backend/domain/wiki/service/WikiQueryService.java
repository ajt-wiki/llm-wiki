package com.ajt.backend.domain.wiki.service;

import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.wiki.api.WikiCategoryListResponse;
import com.ajt.backend.domain.wiki.api.WikiDetailResponse;
import com.ajt.backend.domain.wiki.api.WikiListResponse;
import com.ajt.backend.domain.wiki.api.WikiSpaceListResponse;
import com.ajt.backend.domain.wiki.api.WikiSpaceResponse;
import com.ajt.backend.domain.wiki.api.WikiSummaryResponse;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import jakarta.persistence.criteria.Predicate;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Wiki 조회 서비스입니다.
 * Wiki 목록·검색(WIKI-01)과 Wiki 공간 목록, 공간별 카테고리 목록, Wiki 상세 조회를 담당합니다.
 * 누구든 전체 공개 공간과 들어가 있는 공간의 Wiki 만 조회한다. 최고관리자도 들어가지 않은 공간은 보지 못한다.
 */
@Service
public class WikiQueryService {

    private final CurrentMemberProvider currentMemberProvider;
    private final WikiRepository wikiRepository;
    private final WikiCategoryRepository wikiCategoryRepository;
    private final WikiFileStorage wikiFileStorage;
    // TODO(팀 협업): WikiScope가 document 도메인에 있어 wiki 도메인이 document 저장소에 의존한다.
    //  (기존 WikiChatMessageService도 동일) WikiScope를 공용/wiki 도메인으로 옮길지 팀과 정리한다.
    private final WikiScopeRepository wikiScopeRepository;
    private final DocumentRepository documentRepository;
    private final SpaceAccessPolicy spaceAccessPolicy;

    public WikiQueryService(
            CurrentMemberProvider currentMemberProvider,
            WikiRepository wikiRepository,
            WikiCategoryRepository wikiCategoryRepository,
            WikiFileStorage wikiFileStorage,
            WikiScopeRepository wikiScopeRepository,
            DocumentRepository documentRepository,
            SpaceAccessPolicy spaceAccessPolicy
    ) {
        this.currentMemberProvider = currentMemberProvider;
        this.wikiRepository = wikiRepository;
        this.wikiCategoryRepository = wikiCategoryRepository;
        this.wikiFileStorage = wikiFileStorage;
        this.wikiScopeRepository = wikiScopeRepository;
        this.documentRepository = documentRepository;
        this.spaceAccessPolicy = spaceAccessPolicy;
    }

    // ===== WIKI-01 Wiki 목록·검색 =====

    @Transactional(readOnly = true)
    public WikiListResponse findWikis(
            Integer page,
            Integer size,
            String scopeKey,
            Long wikiCategoryId,
            String keyword,
            String sort
    ) {
        CurrentMember currentMember = currentMemberProvider.currentMember();

        Set<String> readableScopeKeys =
                spaceAccessPolicy.resolve(currentMember.memberId()).readableScopeKeys();

        Pageable pageable = createPageable(page, size, sort);
        Specification<Wiki> specification = wikiSpecification(readableScopeKeys, scopeKey, wikiCategoryId, keyword);
        Page<Wiki> wikis = wikiRepository.findAll(specification, pageable);

        // 카테고리명은 페이지의 카테고리 ID를 한 번에 모아 매핑한다(N+1 방지).
        Set<Long> categoryIds = wikis.getContent().stream()
                .map(Wiki::wikiCategoryId)
                .collect(Collectors.toSet());
        Map<Long, String> categoryNames = wikiCategoryRepository.findAllById(categoryIds).stream()
                .collect(Collectors.toMap(WikiCategory::id, WikiCategory::name));

        // 요약은 `wiki.summary` 컬럼이 정본이다. 예전에는 목차 파일을 파싱해 읽었고, 그래서
        // 목차에 항목이 없는 Wiki 는 컬럼에 요약이 있어도 화면에서 비어 보였다.
        Page<WikiSummaryResponse> mapped = wikis.map(wiki -> {
            return new WikiSummaryResponse(
                    String.valueOf(wiki.id()),
                    wiki.pageKey(),
                    wiki.title(),
                    wiki.summary(),
                    String.valueOf(wiki.wikiCategoryId()),
                    categoryNames.get(wiki.wikiCategoryId()),
                    wiki.scopeKey(),
                    wiki.updatedAt()
            );
        });
        return WikiListResponse.from(mapped);
    }

    // ===== Wiki 공간 목록 =====

    @Transactional(readOnly = true)
    public WikiSpaceListResponse findAccessibleSpaces() {
        SpaceAccess access = currentAccess();
        List<WikiScope> spaces = wikiScopeRepository.findAllById(access.readableScopeKeys()).stream()
                .sorted(Comparator.comparing((WikiScope scope) -> !scope.isAll()).thenComparing(WikiScope::name))
                .toList();
        Map<String, Long> wikiCounts = resolveWikiCounts(spaces);
        return new WikiSpaceListResponse(spaces.stream()
                .map(scope -> new WikiSpaceResponse(
                        scope.scopeKey(),
                        scope.name(),
                        access.canManage(scope.scopeKey()),
                        wikiCounts.getOrDefault(scope.scopeKey(), 0L)))
                .toList());
    }

    // ===== Wiki 카테고리 목록 =====

    @Transactional(readOnly = true)
    public WikiCategoryListResponse findCategories(String scopeKey) {
        String validatedScopeKey = validateScopeKey(scopeKey);
        if (!currentAccess().canRead(validatedScopeKey) || !wikiScopeRepository.existsById(validatedScopeKey)) {
            throw new BusinessException(ErrorCode.WIKI_SCOPE_NOT_FOUND);
        }
        return WikiCategoryListResponse.from(
                wikiCategoryRepository.findAllByScopeKeyOrderByNameAsc(validatedScopeKey));
    }

    // ===== Wiki 상세 =====

    @Transactional(readOnly = true)
    public WikiDetailResponse getWiki(long wikiId) {
        return toDetail(findAccessibleWiki(wikiId));
    }

    // ===== Wiki 파일 다운로드 =====

    /**
     * Wiki 본문을 Markdown 파일로 내려준다. 위키 상세(getWiki)와 같은 접근 권한 검사를 쓴다.
     * 원본문서 다운로드({@code GET /documents/:documentId/file})와 달리 실제 저장 파일이 아니라
     * 조회 시점의 본문을 그대로 메모리에서 파일로 감싼다 — Wiki 본문은 하나의 정본 파일(DR-001)이라
     * 별도 다운로드 사본을 저장소에 두지 않는다.
     */
    @Transactional(readOnly = true)
    public WikiFileDownload downloadFile(long wikiId) {
        Wiki wiki = findAccessibleWiki(wikiId);
        String content = readWikiContent(wiki);
        Resource resource = new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8));
        String fileName = wiki.title().replace("/", "_") + ".md";
        return new WikiFileDownload(resource, fileName, "text/markdown; charset=UTF-8");
    }

    private Wiki findAccessibleWiki(long wikiId) {
        SpaceAccess access = currentAccess();
        return wikiRepository.findById(wikiId)
                .filter(wiki -> access.canRead(wiki.scopeKey()))
                .orElseThrow(() -> new BusinessException(ErrorCode.WIKI_NOT_FOUND));
    }

    private SpaceAccess currentAccess() {
        return spaceAccessPolicy.resolve(currentMemberProvider.currentMember().memberId());
    }

    // ===== 목록 검색 스펙 / 페이지네이션 =====

    private Specification<Wiki> wikiSpecification(
            Set<String> readableScopeKeys,
            String scopeKey,
            Long wikiCategoryId,
            String keyword
    ) {
        return (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(root.get("scopeKey").in(readableScopeKeys));
            if (scopeKey != null && !scopeKey.isBlank()) {
                predicates.add(criteriaBuilder.equal(root.get("scopeKey"), scopeKey));
            }
            if (wikiCategoryId != null) {
                predicates.add(criteriaBuilder.equal(root.get("wikiCategoryId"), wikiCategoryId));
            }
            if (keyword != null && !keyword.isBlank()) {
                // 본문은 파일(wiki_path)에 있어 목록 쿼리로는 찾지 못한다. 제목과 요약에서 찾는다 —
                // 「연차」로 찾을 때 제목이 「휴가 규정」인 위키도 나와야 한다.
                String pattern = "%" + escapeLike(keyword.trim().toLowerCase(Locale.ROOT)) + "%";
                predicates.add(criteriaBuilder.or(
                        criteriaBuilder.like(criteriaBuilder.lower(root.get("title")), pattern, '\\'),
                        criteriaBuilder.like(criteriaBuilder.lower(root.get("summary")), pattern, '\\')));
            }
            return criteriaBuilder.and(predicates.toArray(Predicate[]::new));
        };
    }

    // TODO(#43): createPageable/parseSort가 member/document 등 여러 도메인에 중복된다.
    //  페이지네이션·정렬 공통 모듈(#43)에서 통합 예정 — 후속 과제.
    private Pageable createPageable(Integer page, Integer size, String sort) {
        int safePage = page == null ? 1 : page;
        int safeSize = size == null ? 20 : size;
        if (safePage < 1) {
            throw new BusinessException(ErrorCode.INVALID_WIKI_FILTER, "page는 1 이상이어야 합니다.");
        }
        if (safeSize < 1 || safeSize > 100) {
            throw new BusinessException(ErrorCode.INVALID_WIKI_FILTER, "size는 1 이상 100 이하여야 합니다.");
        }
        return PageRequest.of(safePage - 1, safeSize, parseSort(sort));
    }

    private Sort parseSort(String sort) {
        if (sort == null || sort.isBlank()) {
            return Sort.by(Sort.Direction.DESC, "updatedAt");
        }
        String[] values = sort.split(",", -1);
        String property = values[0].trim();
        if (!List.of("updatedAt", "createdAt", "title").contains(property)) {
            throw new BusinessException(ErrorCode.INVALID_WIKI_FILTER, "허용되지 않은 정렬 기준입니다.");
        }
        Sort.Direction direction = Sort.Direction.DESC;
        if (values.length > 1 && !values[1].isBlank()) {
            try {
                direction = Sort.Direction.fromString(values[1]);
            } catch (IllegalArgumentException exception) {
                throw new BusinessException(ErrorCode.INVALID_WIKI_FILTER, "정렬 방향은 asc 또는 desc만 사용할 수 있습니다.");
            }
        }
        return Sort.by(direction, property);
    }

    private static String escapeLike(String value) {
        return value
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    // ===== 공간/상세 매핑 =====

    /**
     * 접근 가능한 공간들의 Wiki 개수를 한 번의 집계 쿼리로 구합니다.
     */
    private Map<String, Long> resolveWikiCounts(List<WikiScope> scopes) {
        if (scopes.isEmpty()) {
            return Map.of();
        }
        List<String> scopeKeys = scopes.stream().map(WikiScope::scopeKey).toList();
        Map<String, Long> counts = new LinkedHashMap<>();
        wikiRepository.countByScopeKeys(scopeKeys)
                .forEach(row -> counts.put(row.getScopeKey(), row.getWikiCount()));
        return counts;
    }

    // TODO(팀 협업): 아래 Wiki 상세 조립 로직은 WikiChatMessageService.toDetail과 사실상 동일하다.
    //  공용 컴포넌트(WikiDetailAssembler 등)로 추출해 양쪽이 함께 쓰도록 통합할지 팀과 협의한다.
    //  무방향 판정이 두 곳에 있다 — 위 TODO 의 추출 대상.
    private WikiDetailResponse toDetail(Wiki wiki) {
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
     * 관련 Wiki 는 무방향입니다 (FR-WIKI-010). 내 목록에 있는 것과 <b>나를 가리키는 것</b>을
     * 합쳐 돌려줍니다.
     *
     * <p>저장이 양쪽 JSON 을 함께 바꾸므로(DR-003) 원칙적으로는 내 목록만 읽어도 충분합니다.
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

    private String readWikiContent(Wiki wiki) {
        if (wiki.wikiPath() == null || wiki.wikiPath().isBlank()) {
            return "";
        }
        try {
            return wikiFileStorage.readWikiMarkdown(wiki.wikiPath());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private String validateScopeKey(String scopeKey) {
        if (scopeKey == null || scopeKey.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_SCOPE_KEY);
        }
        return scopeKey.trim();
    }
}
