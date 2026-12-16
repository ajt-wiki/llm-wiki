package com.ajt.backend.domain.space.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SpaceNameRequest(
        @NotBlank(message = "공간 이름을 입력해주세요.")
        @Size(max = 50, message = "공간 이름은 50자 이하로 입력해주세요.")
        String name
) {
}
