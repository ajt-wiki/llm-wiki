package com.ajt.backend.concurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ajt.backend.domain.auth.AuthService;
import com.ajt.backend.domain.auth.dto.ChangePasswordRequest;
import com.ajt.backend.domain.auth.dto.PasswordResetConfirmRequest;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.global.auth.AccessTokenService;
import com.ajt.backend.global.auth.AuthCookieService;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.auth.CsrfTokenService;
import com.ajt.backend.global.auth.PasswordResetCodeStore;
import com.ajt.backend.support.PostgresTestDatabase;
import jakarta.servlet.http.Cookie;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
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

    @MockitoSpyBean
    private MemberRepository members;

    @Autowired
    private AccessTokenService accessTokens;

    @MockitoSpyBean
    private PasswordEncoder passwordEncoder;

    @Autowired
    private AuthService auth;

    @Autowired
    private PasswordResetCodeStore codes;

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

    @Test
    @DisplayName("다른 기기에서 비밀번호를 바꿔 옛 쿠키가 남은 브라우저도 새 비밀번호로 바로 로그인한다")
    void staleCookieDoesNotBlockLogin() throws Exception {
        String staleCookie = accessTokens.createAccessToken(members.findByEmail("kim@example.test").orElseThrow());
        jdbc.update("update member set password_hash = ?, credential_version = 1",
                passwordEncoder.encode("newPassword123!"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, staleCookie))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "kim@example.test", "password": "newPassword123!"}
                                """))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("DB 를 읽지 못해 로그인을 확인하지 못한 것은 로그아웃(401)이 아니라 서버 오류다")
    void databaseFailureIsNotReportedAsLogout() throws Exception {
        String cookie = accessTokens.createAccessToken(members.findByEmail("kim@example.test").orElseThrow());
        doThrow(new CannotAcquireLockException("DB 연결 없음")).when(members).findById(anyLong());

        mockMvc.perform(get("/api/v1/me")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, cookie)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_SERVER_ERROR"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"변경", "재설정"})
    @DisplayName("비밀번호를 바꾸는 사이 관리자가 비활성화한 계정이 다시 살아나지 않는다")
    void passwordChangeDoesNotUndoDeactivation(String way) throws Exception {
        CountDownLatch encoding = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(invocation -> {
            encoding.countDown();
            assertThat(resume.await(20, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(passwordEncoder).encode("newPassword123!");
        codes.save("kim@example.test", "123456");
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<?> change = threads.submit(() -> {
                if ("변경".equals(way)) {
                    auth.changeMyPassword(new AuthenticatedMember(1L, "kim@example.test", Role.MEMBER),
                            new ChangePasswordRequest("password123!", "newPassword123!"));
                } else {
                    auth.resetPassword(new PasswordResetConfirmRequest(
                            "kim@example.test", "123456", "newPassword123!"));
                }
            });
            assertThat(encoding.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> deactivation = threads.submit(() ->
                    jdbc.update("update member set account_status = 'INACTIVE' where member_id = 1"));
            // 회원 행을 잠갔으면 비활성화가 기다리고, 잠그지 않았으면 여기서 먼저 끝난다.
            try {
                deactivation.get(1, TimeUnit.SECONDS);
            } catch (TimeoutException waitingForLock) {
                // 비밀번호 변경이 끝나길 기다리는 중이다.
            }
            resume.countDown();
            change.get(20, TimeUnit.SECONDS);
            deactivation.get(20, TimeUnit.SECONDS);
        } finally {
            threads.shutdownNow();
        }

        assertThat(jdbc.queryForObject("select account_status from member where member_id = 1", String.class))
                .isEqualTo("INACTIVE");
    }
}
