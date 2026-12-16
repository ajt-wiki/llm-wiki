package com.ajt.backend.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("파일 이름으로 같은 자료 짐작하기")
class DocumentNameTest {

    @ParameterizedTest
    @DisplayName("버전 표시만 다른 이름은 같은 자료로 본다")
    @CsvSource({
            "취업규칙.hwp, 취업규칙_최종.hwp",
            "취업규칙.hwp, 취업규칙_최종_진짜최종(2).docx",
            "취업규칙 v2.hwp, 취업규칙_v10.hwp",
            "취업규칙_2025.pdf, 취업규칙_2026년도.pdf",
            "취업규칙_20260301.pdf, 취업규칙 2026.12.16.pdf",
            "취업규칙_260301.pdf, 취업규칙.pdf",
            "취업규칙 - 복사본.hwp, 취업규칙(1).hwp",
            "취업규칙_2차수정본.hwp, 취업규칙_개정안.hwp",
            "Travel-Policy_FINAL.docx, travel policy rev3.docx",
    })
    void ignoresVersionMarks(String left, String right) {
        assertThat(DocumentName.similarity(left, right)).isEqualTo(1);
    }

    @ParameterizedTest
    @DisplayName("이름이 조금 다르면 후보로 보여 주되 같은 이름과는 구별한다")
    @CsvSource({
            "출장비 정산 안내.hwp, 출장비 정산안내서.hwp",
            "신입사원 온보딩 자료.pptx, 신입사원 온보딩자료집.pptx",
    })
    void suggestsCloseNames(String left, String right) {
        double similarity = DocumentName.similarity(left, right);
        assertThat(similarity).isLessThan(1);
        assertThat(DocumentName.isSimilar(similarity)).isTrue();
    }

    @ParameterizedTest
    @DisplayName("다른 자료는 후보로 보여 주지 않는다")
    @CsvSource({
            "취업규칙.hwp, 보안규정.hwp",
            "출장비 정산 안내.hwp, 연차 신청 안내.hwp",
            "최종.hwp, v2.hwp",
            "2025.xlsx, 2026.xlsx",
            "A.pdf, B.pdf",
            "review.docx, revenue.docx",
    })
    void keepsDifferentDocumentsApart(String left, String right) {
        assertThat(DocumentName.isSimilar(DocumentName.similarity(left, right))).isFalse();
    }
}
