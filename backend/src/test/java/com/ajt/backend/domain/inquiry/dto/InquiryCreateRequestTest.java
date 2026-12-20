package com.ajt.backend.domain.inquiry.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.text.Normalizer;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

@DisplayName("문의 등록 요청 입력 검증(S15P11B106-273)")
class InquiryCreateRequestTest {

    @Test
    @DisplayName("AI 에게 물은 말을 제목으로 옮겨 적을 수 있게 제목은 100자까지 받는다")
    void acceptsTitleUpTo100() {
        assertThatCode(() -> InquiryCreateRequest.of(1L, "가".repeat(100), "내용", "normal", List.of()))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("제목이 100자를 넘으면 INVALID_INQUIRY로 막는다")
    void rejectsTitleLongerThan100() {
        assertThatThrownBy(() -> InquiryCreateRequest.of(1L, "가".repeat(101), "내용", "normal", List.of()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INQUIRY);
    }

    @Test
    @DisplayName("제목에 이모지가 있으면 INVALID_INQUIRY로 막는다")
    void rejectsTitleWithEmoji() {
        assertThatThrownBy(() -> InquiryCreateRequest.of(1L, "연차 문의😀", "내용", "normal", List.of()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INQUIRY);
    }

    @Test
    @DisplayName("제목의 물음표·느낌표 등 일반 문장부호는 허용한다")
    void allowsPunctuationInTitle() {
        assertThatCode(() -> InquiryCreateRequest.of(1L, "연차 문의?!", "내용", "normal", List.of()))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("1000자까지 쓰는 질문에 설명을 덧붙일 수 있게 내용은 2000자까지 받는다")
    void acceptsContentUpTo2000() {
        assertThatCode(() -> InquiryCreateRequest.of(1L, "제목", "가".repeat(2000), "normal", List.of()))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("내용이 2000자를 넘으면 INVALID_INQUIRY로 막는다")
    void rejectsContentLongerThan2000() {
        assertThatThrownBy(() -> InquiryCreateRequest.of(1L, "제목", "가".repeat(2001), "normal", List.of()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INQUIRY);
    }

    @Test
    @DisplayName("맥에서 자모로 풀어 보낸 첨부 이름은 붙인 꼴로 저장한다")
    void composesDecomposedAttachmentName() {
        var request = InquiryCreateRequest.of(1L, "제목", "내용", "normal", List.of(new MockMultipartFile(
                "attachments", Normalizer.normalize("화면.png", Normalizer.Form.NFD), "image/png", new byte[] {1})));

        assertThat(request.attachments().getFirst().getOriginalFilename()).isEqualTo("화면.png");
    }
}
