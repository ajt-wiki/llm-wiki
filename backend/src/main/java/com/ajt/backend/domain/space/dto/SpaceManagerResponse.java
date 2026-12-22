package com.ajt.backend.domain.space.dto;

/** 공간 찾기에 적는 관리자입니다. 누구에게 물으면 되는지 알려 준다. */
public record SpaceManagerResponse(String userId, String name) {
}
