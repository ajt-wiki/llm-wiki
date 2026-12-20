package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.global.auth.AccessTokenService;
import com.ajt.backend.global.auth.AuthCookieService;
import com.ajt.backend.global.auth.CsrfTokenService;
import com.ajt.backend.support.PostgresTestDatabase;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 비밀번호를 바꾸면 그 전에 받은 로그인 쿠키가 끊기는지 실제 PostgreSQL 스키마로 확인합니다.
 *
 * <p>회원 행은 {@code credential_version} 을 적지 않고 넣는다. 이 열이 생기기 전부터 있던 회원도
 * 기본값 0 으로 읽히고, 비밀번호를 바꾸면 1 로 저장되어야 한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "ajt.local-data.enabled=false")
@AutoConfigureMockMvc
@Timeout(60)
@DisplayName("비밀번호 변경과 로그인 쿠키")
class PasswordChangeSessionTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MemberRepository members;

    @Autowired
    private AccessTokenService accessTokens;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresTestDatabase.register(registry);
    }

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table member, department restart identity cascade");
        jdbc.update("insert into department (name) values ('인사부')");
        jdbc.update("""
                insert into member (department_id, email, name, password_hash, employee_no, role,
                    signup_status, account_status)
                values (1, 'kim@example.test', '김사원', ?, 'AJT-2026-0001', 'MEMBER', 'APPROVED', 'ACTIVE')
                """, passwordEncoder.encode("password123!"));
    }

    @Test
    @DisplayName("이미 있던 회원이 비밀번호를 바꾸면 옛 쿠키는 401, 바꾼 브라우저의 새 쿠키는 그대로 통한다")
    void changingPasswordEndsOldCookies() throws Exception {
        Member member = members.findByEmail("kim@example.test").orElseThrow();
        assertThat(member.getCredentialVersion()).isZero();
        String oldCookie = accessTokens.createAccessToken(member);

        String newCookie = mockMvc.perform(patch("/api/v1/me/password")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, oldCookie))
                        .cookie(new Cookie(CsrfTokenService.CSRF_COOKIE_NAME, "csrf"))
                        .header(CsrfTokenService.CSRF_HEADER_NAME, "csrf")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword": "password123!", "newPassword": "newPassword123!"}
                                """))
                .andExpect(status().isNoContent())
                .andReturn().getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME).getValue();

        assertThat(jdbc.queryForObject(
                "select credential_version from member where email = 'kim@example.test'", Integer.class))
                .isEqualTo(1);
        mockMvc.perform(get("/api/v1/me")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, oldCookie)))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/me")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, newCookie)))
                .andExpect(status().isOk());
    }
}
