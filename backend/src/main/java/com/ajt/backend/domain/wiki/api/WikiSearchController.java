package com.ajt.backend.domain.wiki.api;

import com.ajt.backend.domain.wiki.service.WikiSearchService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 위키 본문 검색 API입니다. 읽을 수 있는 공간의 위키를 본문·제목으로 곧바로 찾는다(AI 를 부르지 않는다). */
@RestController
public class WikiSearchController {

    private final WikiSearchService wikiSearchService;

    public WikiSearchController(WikiSearchService wikiSearchService) {
        this.wikiSearchService = wikiSearchService;
    }

    /** GET /api/v1/wiki-search?keyword=&page=&size= */
    @GetMapping("/api/v1/wiki-search")
    public WikiSearchListResponse search(
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size
    ) {
        return wikiSearchService.search(keyword, page, size);
    }
}
