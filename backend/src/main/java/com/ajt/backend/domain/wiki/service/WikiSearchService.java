package com.ajt.backend.domain.wiki.service;

import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.wiki.api.WikiSearchListResponse;
import com.ajt.backend.domain.wiki.api.WikiSearchResultResponse;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.repository.WikiSearchChunkRepository;
import com.ajt.backend.domain.wiki.repository.WikiSearchChunkRepository.BodyHit;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사람이 쓰는 위키 본문 검색입니다. 읽을 수 있는 모든 공간에서 본문·제목에 찾는 말이 든 위키를 곧바로 찾는다.
 *
 * <p>목록 검색({@code GET /wikis?keyword})은 제목과 요약만 보고, AI 질문은 느리고 돈이 든다. 이 검색은 AI 가
 * 쓰는 것과 같은 pg_bigm 색인({@code wiki_search_chunk})을 쓴다 — 「이월」처럼 본문에만 있는 말도 바로 찾는다.
 */
@Service
public class WikiSearchService {

    /** 어절 = 글자·숫자 덩어리. 그 밖의 문자는 모두 경계다. LIKE 메타문자가 패턴에 들어갈 수 없다. */
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final int MAX_WORDS = 8;
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;

    private final CurrentMemberProvider currentMemberProvider;
    private final SpaceAccessPolicy spaceAccessPolicy;
    private final WikiSearchChunkRepository chunkRepository;
    private final WikiRepository wikiRepository;
    private final WikiScopeRepository wikiScopeRepository;

    public WikiSearchService(
            CurrentMemberProvider currentMemberProvider,
            SpaceAccessPolicy spaceAccessPolicy,
            WikiSearchChunkRepository chunkRepository,
            WikiRepository wikiRepository,
            WikiScopeRepository wikiScopeRepository
    ) {
        this.currentMemberProvider = currentMemberProvider;
        this.spaceAccessPolicy = spaceAccessPolicy;
        this.chunkRepository = chunkRepository;
        this.wikiRepository = wikiRepository;
        this.wikiScopeRepository = wikiScopeRepository;
    }

    @Transactional(readOnly = true)
    public WikiSearchListResponse search(String keyword, Integer page, Integer size) {
        Pageable pageable = pageable(page, size);
        Set<String> readable = spaceAccessPolicy
                .resolve(currentMemberProvider.currentMember().memberId())
                .readableScopeKeys();
        List<String> typed = words(keyword);
        if (typed.isEmpty()) {
            return new WikiSearchListResponse(List.of(), pageable.getPageNumber() + 1, pageable.getPageSize(), 0, 0);
        }
        List<String> lowerWords = typed.stream().map(word -> word.toLowerCase(Locale.ROOT)).distinct().toList();

        Page<BodyHit> hits = chunkRepository.searchBody(
                readable, likePatterns(typed), String.join(" ", lowerWords), String.join(" ", typed), pageable);

        Map<Long, Wiki> wikis = wikiRepository.findAllById(hits.map(BodyHit::getWikiId).getContent()).stream()
                .collect(Collectors.toMap(Wiki::id, Function.identity()));
        Map<String, String> spaceNames = wikiScopeRepository
                .findAllById(wikis.values().stream().map(Wiki::scopeKey).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(WikiScope::scopeKey, WikiScope::name));

        List<WikiSearchResultResponse> items = hits.getContent().stream()
                .filter(hit -> wikis.containsKey(hit.getWikiId()))
                .map(hit -> {
                    Wiki wiki = wikis.get(hit.getWikiId());
                    String snippet = WikiSearchSnippet.around(hit.getContent(), lowerWords);
                    return new WikiSearchResultResponse(
                            String.valueOf(wiki.id()),
                            wiki.title(),
                            wiki.scopeKey(),
                            spaceNames.get(wiki.scopeKey()),
                            section(hit.getBreadcrumb(), wiki.title()),
                            snippet != null ? snippet : wiki.summary(),
                            wiki.updatedAt());
                })
                .toList();
        return new WikiSearchListResponse(
                items, hits.getNumber() + 1, hits.getSize(), hits.getTotalElements(), hits.getTotalPages());
    }

    private static List<String> words(String keyword) {
        if (keyword == null) {
            return List.of();
        }
        return WORD.matcher(keyword).results()
                .map(match -> match.group())
                .distinct()
                .limit(MAX_WORDS)
                .toList();
    }

    /**
     * 어절마다 {@code %어절%} 패턴을 공백으로 잇습니다. pg_bigm 의 LIKE 는 대소문자를 가리므로 영문은 쓴 그대로·
     * 소문자·대문자·첫 글자만 대문자 꼴을 함께 넣는다(「vpn」으로 「VPN」을 찾는다).
     */
    private static String likePatterns(List<String> words) {
        Set<String> patterns = new LinkedHashSet<>();
        for (String word : words) {
            String lower = word.toLowerCase(Locale.ROOT);
            patterns.add(word);
            patterns.add(lower);
            patterns.add(word.toUpperCase(Locale.ROOT));
            patterns.add(lower.substring(0, 1).toUpperCase(Locale.ROOT) + lower.substring(1));
        }
        return patterns.stream().map(word -> "%" + word + "%").collect(Collectors.joining(" "));
    }

    /** 위키 제목으로 시작하는 경로에서 제목을 뺀 부분. 위키 맨 앞이면 비운다. */
    private static String section(String breadcrumb, String title) {
        if (breadcrumb == null || breadcrumb.isBlank() || breadcrumb.equals(title)) {
            return null;
        }
        String prefix = title + " > ";
        return breadcrumb.startsWith(prefix) ? breadcrumb.substring(prefix.length()) : breadcrumb;
    }

    private static Pageable pageable(Integer page, Integer size) {
        int safePage = page == null ? 1 : page;
        int safeSize = size == null ? DEFAULT_SIZE : size;
        if (safePage < 1) {
            throw new BusinessException(ErrorCode.INVALID_WIKI_FILTER, "page는 1 이상이어야 합니다.");
        }
        if (safeSize < 1 || safeSize > MAX_SIZE) {
            throw new BusinessException(ErrorCode.INVALID_WIKI_FILTER, "size는 1 이상 100 이하여야 합니다.");
        }
        return PageRequest.of(safePage - 1, safeSize);
    }
}
