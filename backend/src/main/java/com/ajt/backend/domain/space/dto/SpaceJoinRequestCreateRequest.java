package com.ajt.backend.domain.space.dto;

import com.ajt.backend.domain.space.SpaceJoinRequest;
import jakarta.validation.constraints.Size;

/** @param reason 관리자에게 보여 줄 한 줄 이유. 없어도 된다 */
public record SpaceJoinRequestCreateRequest(
        @Size(max = SpaceJoinRequest.MAX_REASON_LENGTH, message = "이유는 200자 이하로 적어 주세요.")
        String reason
) {
}
