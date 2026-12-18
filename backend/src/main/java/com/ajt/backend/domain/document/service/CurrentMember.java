package com.ajt.backend.domain.document.service;

/** 로그인한 사람입니다. 무엇을 할 수 있는지는 {@code SpaceAccessPolicy} 로 확인합니다. */
public record CurrentMember(long memberId) {
}
