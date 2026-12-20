package com.ajt.backend.domain.wiki.api;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ajt.backend.domain.wiki.service.WikiSearchService;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.error.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@DisplayName("위키 본문 검색 API")
class WikiSearchControllerTest {

    private final WikiSearchService wikiSearchService = Mockito.mock(WikiSearchService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new WikiSearchController(wikiSearchService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("검색어와 쪽을 받아 찾은 위키를 공간 이름·찾은 부분·본문 토막과 함께 준다")
    void searchesWikiBodies() throws Exception {
        given(wikiSearchService.search("연차 이월", 2, 10)).willReturn(new WikiSearchListResponse(List.of(
                new WikiSearchResultResponse("1", "연차 규정", "ALL", "전체 공개", "이월",
                        "미사용 연차는 다음 해 3월까지 이월할 수 있다.", Instant.parse("2026-12-01T00:00:00Z"))
        ), 2, 10, 11, 2));

        mockMvc.perform(get("/api/v1/wiki-search").param("keyword", "연차 이월").param("page", "2").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].wikiId").value("1"))
                .andExpect(jsonPath("$.items[0].title").value("연차 규정"))
                .andExpect(jsonPath("$.items[0].scopeKey").value("ALL"))
                .andExpect(jsonPath("$.items[0].spaceName").value("전체 공개"))
                .andExpect(jsonPath("$.items[0].section").value("이월"))
                .andExpect(jsonPath("$.items[0].snippet").value("미사용 연차는 다음 해 3월까지 이월할 수 있다."))
                .andExpect(jsonPath("$.items[0].updatedAt").value("2026-12-01T00:00:00Z"))
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.totalCount").value(11))
                .andExpect(jsonPath("$.totalPages").value(2));
    }

    @Test
    @DisplayName("쪽 값이 틀리면 400 INVALID_WIKI_FILTER")
    void rejectsBadPage() throws Exception {
        given(wikiSearchService.search("연차", 0, null))
                .willThrow(new BusinessException(ErrorCode.INVALID_WIKI_FILTER, "page는 1 이상이어야 합니다."));

        mockMvc.perform(get("/api/v1/wiki-search").param("keyword", "연차").param("page", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WIKI_FILTER"));
    }
}
