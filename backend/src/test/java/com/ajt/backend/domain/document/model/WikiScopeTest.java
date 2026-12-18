package com.ajt.backend.domain.document.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("공간")
class WikiScopeTest {

    @Test
    @DisplayName("전체 공개 공간은 ALL 키와 index 경로를 가진다")
    void createsAllSpace() {
        WikiScope space = WikiScope.all();

        assertThat(space.scopeKey()).isEqualTo("ALL");
        assertThat(space.isAll()).isTrue();
        assertThat(space.scopeVersion()).isZero();
        assertThat(space.indexPath()).isEqualTo("wiki/ALL/index.md");
    }

    @Test
    @DisplayName("이름을 바꿔도 키와 파일 경로는 그대로다")
    void renameKeepsKey() {
        WikiScope space = WikiScope.create(" 신제품 출시 ");
        String key = space.scopeKey();

        space.rename("출시 준비");

        assertThat(key).matches("S[0-9a-f]{12}");
        assertThat(space.scopeKey()).isEqualTo(key);
        assertThat(space.indexPath()).isEqualTo("wiki/" + key + "/index.md");
        assertThat(space.name()).isEqualTo("출시 준비");
    }

    @Test
    @DisplayName("빈 이름과 50자를 넘는 이름은 쓸 수 없다")
    void rejectsInvalidName() {
        assertThatThrownBy(() -> WikiScope.create("  ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WikiScope.create("가".repeat(51))).isInstanceOf(IllegalArgumentException.class);
    }
}
