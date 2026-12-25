package com.ajt.backend.domain.wiki.service;

import com.ajt.backend.domain.document.model.WikiScope;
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
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.page.PageRequests;
import jakarta.persistence.criteria.Predicate;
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
    // TODO(팀 협업): WikiScope가 document 도메인에 있어 wiki 도메인이 document 저장소에 의존한다.
    //  (기존 WikiChatMessageService도 동일) WikiScope를 공용/wiki 도메인으로 옮길지 팀과 정리한다.
    private final WikiScopeRepository wikiScopeRepository;
    private final SpaceAccessPolicy spaceAccessPolicy;
    private final WikiDetailAssembler detailAssembler;

    public WikiQueryService(
            CurrentMemberProvider currentMemberProvider,
            WikiRepository wikiRepository,
            WikiCategoryRepository wikiCategoryRepository,
            WikiScopeRepository wikiScopeRepository,
            SpaceAccessPolicy spaceAccessPolicy,
            WikiDetailAssembler detailAssembler
    ) {
        this.currentMemberProvider = currentMemberProvider;
        this.wikiRepository = wikiRepository;
        this.wikiCategoryRepository = wikiCategoryRepository;
        this.wikiScopeRepository = wikiScopeRepository;
        this.spaceAccessPolicy = spaceAccessPolicy;
        this.detailAssembler = detailAssembler;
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
        return detailAssembler.assemble(findAccessibleWiki(wikiId));
    }

    // ===== Wiki 파일 다운로드 =====

    /**
     * Wiki 본문을 Markdown 파일로 내려준다. 위키 상세(getWiki)와 같은 접근 권한 검사를 쓴다.
     * 원본문서 다운로드({@code GET /documents/:documentId/file})와 달리 실제 저장 파일이 아니라
     * 조회 시점의 본문을 그대로 메모리에서 파일로 감싼다 — Wiki 본문은 하나의 정본 파일(구판 DR-001)이라
     * 별도 다운로드 사본을 저장소에 두지 않는다.
     */
    @Transactional(readOnly = true)
    public WikiFileDownload downloadFile(long wikiId) {
        Wiki wiki = findAccessibleWiki(wikiId);
        String content = detailAssembler.readWikiContent(wiki);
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

    private Pageable createPageable(Integer page, Integer size, String sort) {
        return PageRequests.of(page, size, parseSort(sort), ErrorCode.INVALID_WIKI_FILTER);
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

    private String validateScopeKey(String scopeKey) {
        if (scopeKey == null || scopeKey.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_SCOPE_KEY);
        }
        return scopeKey.trim();
    }
}
