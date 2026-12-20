package com.ajt.backend.global.auth;

import com.ajt.backend.domain.member.Role;

/**
 * accessToken 안에 들어 있는 로그인 사용자 정보입니다.
 * 요청마다 쿠키 토큰을 검증한 뒤 현재 사용자 권한을 만들 때 사용합니다.
 *
 * <p>{@code credentialVersion}은 토큰을 발급할 때 회원의 비밀번호 변경 번호다. 회원의 지금 번호와
 * 다르면 비밀번호가 바뀌기 전에 받은 토큰이므로 받지 않는다.
 */
public record AccessTokenData(
        Long memberId,
        String email,
        Role role,
        long expiresAt,
        int credentialVersion
) {
}
