package com.ajt.backend.domain.wiki.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("검색 결과 본문 토막")
class WikiSearchSnippetTest {

    @Test
    @DisplayName("긴 본문은 찾은 말 둘레만 남기고 잘린 쪽에 말줄임표를 붙인다")
    void cutsAroundTheMatch() {
        String markdown = "가".repeat(100) + " 이월 " + "나".repeat(200);

        String snippet = WikiSearchSnippet.around(markdown, List.of("이월"));

        assertThat(snippet).startsWith("…").endsWith("…").contains("이월");
        assertThat(snippet.length()).isLessThan(160);
    }

    @Test
    @DisplayName("링크·표·목록 기호를 걷어내고 글자만 남긴다")
    void stripsMarkdown() {
        String markdown = """
                - 신청은 [그룹웨어](https://example.com)에서 한다.
                | 구분 | 일수 |
                |---|---|
                | 결혼 | 5 |
                """;

        assertThat(WikiSearchSnippet.around(markdown, List.of("결혼")))
                .isEqualTo("신청은 그룹웨어에서 한다. 구분 일수 결혼 5");
    }

    @Test
    @DisplayName("제목 줄만 있는 토막이면 그 제목을 보여 준다")
    void keepsHeadingWhenNothingElse() {
        assertThat(WikiSearchSnippet.around("## 연차 이월", List.of("이월"))).isEqualTo("연차 이월");
    }

    @Test
    @DisplayName("토막이 없으면 비운다")
    void emptyWithoutContent() {
        assertThat(WikiSearchSnippet.around(null, List.of("이월"))).isNull();
    }
}
