package com.ajt.backend.domain.space;

import java.io.Serializable;

/** 한 사람은 한 공간에 한 번만 들어갑니다. */
public record SpaceMemberId(String scopeKey, Long memberId) implements Serializable {
}
