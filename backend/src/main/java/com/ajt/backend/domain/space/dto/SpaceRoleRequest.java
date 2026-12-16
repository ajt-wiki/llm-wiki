package com.ajt.backend.domain.space.dto;

import jakarta.validation.constraints.NotBlank;

/** @param role {@code manager} 또는 {@code member} */
public record SpaceRoleRequest(@NotBlank(message = "공간 역할을 입력해주세요.") String role) {
}
