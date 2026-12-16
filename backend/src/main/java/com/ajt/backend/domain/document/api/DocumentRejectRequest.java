package com.ajt.backend.domain.document.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record DocumentRejectRequest(
        @NotBlank(message = "반려 이유를 입력해주세요.")
        @Size(max = 500, message = "반려 이유는 500자 이하로 입력해주세요.")
        String reason
) {
}
