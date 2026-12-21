package com.ajt.backend.domain.space.dto;

import jakarta.validation.constraints.NotNull;

/** @param hidden {@code true} 면 들어가 있지 않은 직원의 「공간 찾기」에 나오지 않는다 */
public record SpaceVisibilityRequest(@NotNull(message = "숨길지 정해 주세요.") Boolean hidden) {
}
