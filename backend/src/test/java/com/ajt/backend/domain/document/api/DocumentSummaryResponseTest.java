package com.ajt.backend.domain.document.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.domain.document.model.Document;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("원본문서 목록 항목 응답")
class DocumentSummaryResponseTest {

    /**
     * 확정 전 업로드(카테고리 미지정)의 회귀 방지입니다(S15P11B106-276).
     *
     * <p>{@code String.valueOf(null)}은 문자열 "null"을 만든다. 그 값이 내려가면 프론트는
     * 값이 있는 것으로 읽어 분류가 끝난 문서로 판단하고, 카테고리를 고르지 않았는데도
     * 「모두 지정되었습니다」로 표시한다.
     */
    @Test
    @DisplayName("카테고리가 없으면 documentCategoryId를 null로 내려준다(문자열 \"null\"이 아니다)")
    void keepsNullCategoryIdAsNull() {
        DocumentSummaryResponse response = DocumentSummaryResponse.from(
                Document.uploaded(10L, null, "ALL", "rule.pdf", "wiki/ALL/sources/15/original.pdf",
                        "application/pdf", 1024L).approveOnUpload(),
                null,
                "전체 공개",
                List.of(),
                new DocumentUploaderResponse("10", "최고관리자")
        );

        assertThat(response.documentCategoryId()).isNull();
        assertThat(response.documentCategoryName()).isNull();
    }

    @Test
    @DisplayName("카테고리가 있으면 문자열로 내려준다")
    void serializesCategoryIdAsString() {
        DocumentSummaryResponse response = DocumentSummaryResponse.from(
                Document.uploaded(10L, 7L, "ALL", "rule.pdf", "wiki/ALL/sources/15/original.pdf",
                        "application/pdf", 1024L).approveOnUpload(),
                "취업규칙",
                "전체 공개",
                List.of(),
                new DocumentUploaderResponse("10", "최고관리자")
        );

        assertThat(response.documentCategoryId()).isEqualTo("7");
        assertThat(response.documentCategoryName()).isEqualTo("취업규칙");
    }

    /** 자료 승인 화면이 여러 자료를 한꺼번에 승인할 때 목록에서 본 파일이 그대로인지 서버가 가리게 한다. */
    @Test
    @DisplayName("파일 내용 값(contentHash)을 함께 내려준다")
    void includesContentHash() {
        Document document = Document.uploaded(10L, 7L, "ALL", "rule.pdf", "wiki/ALL/sources/15/original.pdf",
                "application/pdf", 1024L);
        document.recordContentHash("9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08");

        DocumentSummaryResponse response = DocumentSummaryResponse.from(
                document,
                "취업규칙",
                "전체 공개",
                List.of(),
                new DocumentUploaderResponse("10", "최고관리자")
        );

        assertThat(response.contentHash())
                .isEqualTo("9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08");
    }
}
