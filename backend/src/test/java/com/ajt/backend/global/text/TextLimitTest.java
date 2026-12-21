package com.ajt.backend.global.text;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("바깥 글을 칸에 맞추기")
class TextLimitTest {

    @Test
    @DisplayName("칸보다 길면 앞부분만 남기고 「…」를 붙여 칸 길이에 맞춘다")
    void cutsLongText() {
        String cut = TextLimit.cut("오류 " + "가".repeat(5000), 1000);

        assertThat(cut).hasSize(1000).startsWith("오류 가가").endsWith("가…");
    }

    @Test
    @DisplayName("칸에 들어가거나 비어 있으면 그대로 둔다")
    void keepsShortText() {
        assertThat(TextLimit.cut("가".repeat(1000), 1000)).isEqualTo("가".repeat(1000));
        assertThat(TextLimit.cut(null, 1000)).isNull();
    }

    @Test
    @DisplayName("두 칸을 쓰는 글자는 반으로 자르지 않는다")
    void keepsSurrogatePairsWhole() {
        String cut = TextLimit.cut("가".repeat(8) + "😀😀", 10);

        assertThat(cut).isEqualTo("가".repeat(8) + "…");
    }
}
