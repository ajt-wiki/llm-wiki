package com.ajt.backend.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.global.auth.AccessTokenService;
import com.ajt.backend.global.auth.AuthCookieService;
import com.ajt.backend.global.auth.CsrfTokenService;
import com.ajt.backend.global.auth.PasswordResetCodeStore;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false",
        // signup-departments 목록 개수를 직접 단언하므로 시작 시 '전체' 자동 생성은 끈다(S15P11B106-146).
        "ajt.default-department.enabled=false"
})
@AutoConfigureMockMvc
@Transactional
class AuthControllerTest {
    private final MockMvc mockMvc;
    private final DepartmentRepository departmentRepository;
    private final MemberRepository memberRepository;
    private final PasswordEncoder passwordEncoder;
    private final AccessTokenService accessTokenService;
    private final PasswordResetCodeStore passwordResetCodeStore;


    @Autowired
    AuthControllerTest(
            MockMvc mockMvc,
            DepartmentRepository departmentRepository,
            MemberRepository memberRepository,
            PasswordEncoder passwordEncoder,
            AccessTokenService accessTokenService,
            PasswordResetCodeStore passwordResetCodeStore
    ) {
        this.mockMvc = mockMvc;
        this.departmentRepository = departmentRepository;
        this.memberRepository = memberRepository;
        this.passwordEncoder = passwordEncoder;
        this.accessTokenService = accessTokenService;
        this.passwordResetCodeStore = passwordResetCodeStore;
    }

    @Test
    @DisplayName("POST /api/v1/auth/signup 요청은 202와 승인 대기 회원 정보를 반환한다")
    void signupReturnsAccepted() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));

        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "employee@ajt.com",
                                  "password": "Password123!",
                                  "name": "홍길동",
                                  "departmentId": "%s"
                                }
                                """.formatted(department.getId())))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.email").value("employee@ajt.com"))
                .andExpect(jsonPath("$.role").value("member"))
                .andExpect(jsonPath("$.departmentId").value(String.valueOf(department.getId())))
                .andExpect(jsonPath("$.employeeNo").doesNotExist())
                .andExpect(jsonPath("$.signupStatus").value("pending"))
                .andExpect(jsonPath("$.accountStatus").value("inactive"));
    }

    @Test
    @DisplayName("POST /api/v1/auth/signup 요청은 이름에 특수문자·이모지가 있으면 400을 반환한다(S15P11B106-267)")
    void signupRejectsNameWithSpecialCharactersOrEmoji() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));

        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "employee@ajt.com",
                                  "password": "Password123!",
                                  "name": "홍길동😀",
                                  "departmentId": "%s"
                                }
                                """.formatted(department.getId())))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /api/v1/auth/signup 요청은 영문 이름의 단어 사이 한 칸 공백을 허용한다(S15P11B106-267)")
    void signupAcceptsEnglishNameWithSingleSpace() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));

        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "employee@ajt.com",
                                  "password": "Password123!",
                                  "name": "John Smith",
                                  "departmentId": "%s"
                                }
                                """.formatted(department.getId())))
                .andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("POST /api/v1/auth/signup 요청은 긴 비밀번호도 64자까지 받는다")
    void signupAcceptsLongPassword() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));

        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "employee@ajt.com",
                                  "password": "%s",
                                  "name": "홍길동",
                                  "departmentId": "%s"
                                }
                                """.formatted("Aa1!".repeat(16), department.getId())))
                .andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("POST /api/v1/auth/signup 요청은 비밀번호가 64자를 초과하면 400을 반환한다")
    void signupRejectsPasswordLongerThan64() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        String longPassword = "Aa1!".repeat(17); // 68자. 복잡도는 충족하나 길이 정책(최대 64자) 위반

        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "employee@ajt.com",
                                  "password": "%s",
                                  "name": "홍길동",
                                  "departmentId": "%s"
                                }
                                """.formatted(longPassword, department.getId())))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /api/v1/auth/signup 요청은 이메일이 255자를 넘으면 저장하지 않고 400과 쉬운 안내를 돌려준다")
    void signupRejectsEmailLongerThanColumn() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        // 형식 검사(@Email)는 통과하지만(앞부분 64자, 도메인 각 칸 63자) 저장 칸(255자)보다 길다.
        String label = "a".repeat(63);
        String longEmail = "b".repeat(64) + "@" + String.join(".", label, label, label) + ".com"; // 260자;

        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "Password1!",
                                  "name": "홍길동",
                                  "departmentId": "%s"
                                }
                                """.formatted(longEmail, department.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("이메일은 255자 이하로 입력해주세요.")));
    }

    @Test
    @DisplayName("POST /api/v1/auth/signup 요청은 비밀번호에 대문자가 없으면 400을 반환한다(S15P11B106-267)")
    void signupRejectsPasswordWithoutUppercase() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));

        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "employee@ajt.com",
                                  "password": "password123!",
                                  "name": "홍길동",
                                  "departmentId": "%s"
                                }
                                """.formatted(department.getId())))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("POST /api/v1/auth/login 요청은 accessToken을 HttpOnly 쿠키로 발급한다")
    void loginReturnsAccessTokenCookie() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        memberRepository.save(Member.approvedMember(
                department,
                "employee@ajt.com",
                "홍길동",
                passwordEncoder.encode("password123!"),
                "AJT-2026-0001"
        ));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "employee@ajt.com",
                                  "password": "password123!"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME)))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
                .andExpect(jsonPath("$.accessToken").doesNotExist())
                .andExpect(jsonPath("$.tokenType").doesNotExist())
                .andExpect(jsonPath("$.expiresIn").value(3600))
                .andExpect(jsonPath("$.user.email").value("employee@ajt.com"))
                .andExpect(jsonPath("$.user.department.name").value("개발부"))
                .andExpect(jsonPath("$.user.role").value("member"))
                .andExpect(jsonPath("$.user.spaces").isEmpty());
    }

    @Test
    @DisplayName("같은 자리에서 비밀번호를 5번 틀리면 429로 몇 분 뒤에 다시 하라고 알리고 그 자리에서는 맞는 비밀번호도 받지 않지만, 다른 자리의 본인은 들어온다")
    void loginLocksAfterRepeatedFailures() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        memberRepository.save(Member.approvedMember(
                department, "locked@ajt.com", "홍길동",
                passwordEncoder.encode("password123!"), "AJT-2026-0001"));

        for (int i = 0; i < 4; i++) {
            login("locked@ajt.com", "wrong-password", "198.51.100.10")
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        }
        login("locked@ajt.com", "wrong-password", "198.51.100.10")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_LOGIN_ATTEMPTS"))
                .andExpect(jsonPath("$.message").value("로그인 시도가 너무 많습니다. 5분 뒤에 다시 시도해 주세요."));
        login("locked@ajt.com", "password123!", "198.51.100.10")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        // 남이 일부러 틀려 본인을 계속 막을 수 없다.
        login("locked@ajt.com", "password123!", "198.51.100.11")
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("로그인에 성공하면 그 전에 틀린 횟수는 다시 0부터 센다")
    void successfulLoginResetsFailures() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        memberRepository.save(Member.approvedMember(
                department, "typo@ajt.com", "홍길동",
                passwordEncoder.encode("password123!"), "AJT-2026-0001"));

        for (int i = 0; i < 4; i++) {
            login("typo@ajt.com", "wrong-password", "198.51.100.20").andExpect(status().isUnauthorized());
        }
        login("typo@ajt.com", "password123!", "198.51.100.20").andExpect(status().isOk());
        for (int i = 0; i < 4; i++) {
            login("typo@ajt.com", "wrong-password", "198.51.100.20").andExpect(status().isUnauthorized());
        }
        login("typo@ajt.com", "password123!", "198.51.100.20").andExpect(status().isOk());
    }

    private org.springframework.test.web.servlet.ResultActions login(String email, String password, String clientIp)
            throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                .with(request -> {
                    request.setRemoteAddr(clientIp);
                    return request;
                })
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "password": "%s"}
                        """.formatted(email, password)));
    }

    @Test
    @DisplayName("GET /api/v1/auth/csrf 요청은 XSRF-TOKEN 쿠키를 발급한다")
    void csrfReturnsReadableCookie() throws Exception {
        mockMvc.perform(get("/api/v1/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString(CsrfTokenService.CSRF_COOKIE_NAME)))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("SameSite=Lax")))
                .andExpect(jsonPath("$.message").value("CSRF 토큰이 발급되었습니다."));
    }

    @Test
    @DisplayName("POST /api/v1/auth/logout 요청은 인증 쿠키와 CSRF 토큰이 맞으면 인증 쿠키를 만료한다")
    void logoutExpiresAccessTokenCookie() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member member = memberRepository.save(Member.approvedMember(
                department,
                "employee@ajt.com",
                "홍길동",
                passwordEncoder.encode("password123!"),
                "AJT-2026-0001"
        ));
        String csrfToken = "csrf-token";

        mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, accessTokenService.createAccessToken(member)))
                        .cookie(new Cookie(CsrfTokenService.CSRF_COOKIE_NAME, csrfToken))
                        .header(CsrfTokenService.CSRF_HEADER_NAME, csrfToken))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")))
                .andExpect(jsonPath("$.message").value("로그아웃되었습니다."));
    }

    @Test
    @DisplayName("POST /api/v1/auth/logout 요청은 CSRF 토큰이 없으면 403 오류를 반환한다")
    void logoutRejectsMissingCsrfToken() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member member = memberRepository.save(Member.approvedMember(
                department,
                "employee@ajt.com",
                "홍길동",
                passwordEncoder.encode("password123!"),
                "AJT-2026-0001"
        ));

        mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, accessTokenService.createAccessToken(member))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_TOKEN_INVALID"))
                .andExpect(jsonPath("$.message").value("CSRF 토큰이 올바르지 않습니다."));
    }

    @Test
    @DisplayName("PATCH /api/v1/me/password 요청은 현재 비밀번호가 맞으면 204로 비밀번호를 변경한다")
    void changeMyPasswordReturnsNoContent() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member member = memberRepository.save(Member.approvedMember(
                department, "employee@ajt.com", "홍길동",
                passwordEncoder.encode("password123!"), "AJT-2026-0001"));
        String csrfToken = "csrf-token";

        mockMvc.perform(patch("/api/v1/me/password")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, accessTokenService.createAccessToken(member)))
                        .cookie(new Cookie(CsrfTokenService.CSRF_COOKIE_NAME, csrfToken))
                        .header(CsrfTokenService.CSRF_HEADER_NAME, csrfToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "currentPassword": "password123!",
                                  "newPassword": "newPassword123!"
                                }
                                """))
                .andExpect(status().isNoContent());
        assertThat(passwordEncoder.matches("newPassword123!", member.getPasswordHash())).isTrue();
    }

    @Test
    @DisplayName("비밀번호를 바꾸면 그 전에 받은 로그인 쿠키로는 들어오지 못하고, 바꾼 브라우저는 새 쿠키로 계속 쓴다")
    void changeMyPasswordEndsOtherSessionsButKeepsThisOne() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member member = memberRepository.save(Member.approvedMember(
                department, "employee@ajt.com", "홍길동",
                passwordEncoder.encode("password123!"), "AJT-2026-0001"));
        // 다른 곳(예: 공용 PC)에 남아 있거나 새어 나간 쿠키.
        String leakedToken = accessTokenService.createAccessToken(member);
        String thisBrowserToken = accessTokenService.createAccessToken(member);
        String csrfToken = "csrf-token";

        String renewedCookie = mockMvc.perform(patch("/api/v1/me/password")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, thisBrowserToken))
                        .cookie(new Cookie(CsrfTokenService.CSRF_COOKIE_NAME, csrfToken))
                        .header(CsrfTokenService.CSRF_HEADER_NAME, csrfToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "currentPassword": "password123!",
                                  "newPassword": "newPassword123!"
                                }
                                """))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE,
                        containsString(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME)))
                .andReturn().getResponse().getCookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME).getValue();

        mockMvc.perform(get("/api/v1/me")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, leakedToken)))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/me")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, renewedCookie)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("employee@ajt.com"));
    }

    @Test
    @DisplayName("인증번호로 비밀번호를 새로 정하면 그 전에 받은 로그인 쿠키로는 들어오지 못한다")
    void passwordResetEndsExistingSessions() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member member = memberRepository.save(Member.approvedMember(
                department, "employee@ajt.com", "홍길동",
                passwordEncoder.encode("password123!"), "AJT-2026-0001"));
        String leakedToken = accessTokenService.createAccessToken(member);
        passwordResetCodeStore.save("employee@ajt.com", "123456");

        mockMvc.perform(post("/api/v1/auth/password-resets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "employee@ajt.com",
                                  "code": "123456",
                                  "newPassword": "newPassword123!"
                                }
                                """))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/me")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, leakedToken)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("PATCH /api/v1/me/password 요청은 인증 쿠키가 없으면 401을 반환한다")
    void changeMyPasswordRequiresLogin() throws Exception {
        mockMvc.perform(patch("/api/v1/me/password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "currentPassword": "password123!",
                                  "newPassword": "newPassword123!"
                                }
                                """))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("PATCH /api/v1/me/password 요청은 현재 비밀번호가 틀리면 400 INVALID_CURRENT_PASSWORD를 반환한다")
    void changeMyPasswordRejectsWrongCurrentPassword() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member member = memberRepository.save(Member.approvedMember(
                department, "employee@ajt.com", "홍길동",
                passwordEncoder.encode("password123!"), "AJT-2026-0001"));
        String csrfToken = "csrf-token";

        mockMvc.perform(patch("/api/v1/me/password")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, accessTokenService.createAccessToken(member)))
                        .cookie(new Cookie(CsrfTokenService.CSRF_COOKIE_NAME, csrfToken))
                        .header(CsrfTokenService.CSRF_HEADER_NAME, csrfToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "currentPassword": "wrongPassword!",
                                  "newPassword": "newPassword123!"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CURRENT_PASSWORD"));
    }

    @Test
    @DisplayName("PATCH /api/v1/me/password 요청은 새 비밀번호 형식이 정책에 맞지 않으면 400을 반환한다")
    void changeMyPasswordRejectsInvalidNewPasswordFormat() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member member = memberRepository.save(Member.approvedMember(
                department, "employee@ajt.com", "홍길동",
                passwordEncoder.encode("password123!"), "AJT-2026-0001"));
        String csrfToken = "csrf-token";

        mockMvc.perform(patch("/api/v1/me/password")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, accessTokenService.createAccessToken(member)))
                        .cookie(new Cookie(CsrfTokenService.CSRF_COOKIE_NAME, csrfToken))
                        .header(CsrfTokenService.CSRF_HEADER_NAME, csrfToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "currentPassword": "password123!",
                                  "newPassword": "short"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    @DisplayName("PATCH /api/v1/me/password 요청은 CSRF 토큰이 없으면 403을 반환한다")
    void changeMyPasswordRejectsMissingCsrf() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member member = memberRepository.save(Member.approvedMember(
                department, "employee@ajt.com", "홍길동",
                passwordEncoder.encode("password123!"), "AJT-2026-0001"));

        mockMvc.perform(patch("/api/v1/me/password")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, accessTokenService.createAccessToken(member)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "currentPassword": "password123!",
                                  "newPassword": "newPassword123!"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_TOKEN_INVALID"));
    }

    @Test
    @DisplayName("GET /api/v1/signup-departments 요청은 로그인 없이 부서 목록을 반환한다")
    void signupDepartmentsReturnsItems() throws Exception {
        departmentRepository.save(new Department("개발부"));
        departmentRepository.save(new Department("인사부"));

        mockMvc.perform(get("/api/v1/signup-departments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].departmentId").isNotEmpty())
                .andExpect(jsonPath("$.items[0].name").isNotEmpty());
    }

    @Test
    @DisplayName("GET /api/v1/signup-departments 요청은 명목상 부서('최고관리자')를 제외한다(S15P11B106-183)")
    void signupDepartmentsExcludesNominalDepartment() throws Exception {
        departmentRepository.save(new Department(Department.NOMINAL_DEPARTMENT_NAME));
        departmentRepository.save(new Department("개발부"));

        mockMvc.perform(get("/api/v1/signup-departments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].name").value("개발부"));
    }

    @Test
    @DisplayName("POST /api/v1/auth/password-reset-requests 요청은 계정 존재 여부와 관계없이 같은 메시지를 반환한다")
    void passwordResetRequestReturnsGenericMessage() throws Exception {
        mockMvc.perform(post("/api/v1/auth/password-reset-requests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "unknown@ajt.com"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("입력한 이메일이 등록되어 있다면 비밀번호 재설정 안내를 전송했습니다."));
    }

    @Test
    @DisplayName("POST /api/v1/auth/password-resets 요청은 잘못된 인증번호면 400 오류를 반환한다")
    void passwordResetRejectsInvalidCode() throws Exception {
        mockMvc.perform(post("/api/v1/auth/password-resets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "unknown@ajt.com",
                                  "code": "000000",
                                  "newPassword": "newPassword123!"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_OR_EXPIRED_RESET_CODE"))
                .andExpect(jsonPath("$.message").value("인증번호가 올바르지 않거나 만료되었습니다."));
    }

    @Test
    @DisplayName("BCrypt 가 받지 못하는 72바이트 넘는 비밀번호는 500 이 아니라 400 으로 알린다")
    void rejectsPasswordLongerThanBcryptAccepts() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        // 27자지만 한글이 세 바이트씩이라 73바이트다.
        String password = "Aa1!" + "가".repeat(23);

        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "long@ajt.com", "password": "%s", "name": "홍길동", "departmentId": "%s"}
                                """.formatted(password, department.getId())))
                .andExpect(status().isBadRequest());

        Member member = memberRepository.save(Member.approvedMember(
                department, "member@ajt.com", "사원", passwordEncoder.encode("Password123!"), "AJT-1"));
        mockMvc.perform(patch("/api/v1/me/password")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME,
                                accessTokenService.createAccessToken(member)))
                        .cookie(new Cookie(CsrfTokenService.CSRF_COOKIE_NAME, "csrf"))
                        .header(CsrfTokenService.CSRF_HEADER_NAME, "csrf")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword": "Password123!", "newPassword": "%s"}
                                """.formatted(password)))
                .andExpect(status().isBadRequest());

        passwordResetCodeStore.save("member@ajt.com", "123456");
        mockMvc.perform(post("/api/v1/auth/password-resets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "member@ajt.com", "code": "123456", "newPassword": "%s"}
                                """.formatted(password)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("비밀번호를 바꾸거나 재설정할 때도 가입할 때와 같은 규칙을 지켜야 한다")
    void appliesSignupPasswordPolicyWhenChanging() throws Exception {
        passwordResetCodeStore.save("member@ajt.com", "123456");

        mockMvc.perform(post("/api/v1/auth/password-resets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "member@ajt.com", "code": "123456", "newPassword": "aaaaaaaa"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("newPassword"));
    }

    @Test
    @DisplayName("칸보다 긴 이메일은 「이미 신청했다」가 아니라 입력 오류로 알린다")
    void rejectsEmailLongerThanColumn() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        String email = "a".repeat(60) + "@" + ("b".repeat(60) + ".").repeat(4) + "com";

        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "Password123!", "name": "홍길동", "departmentId": "%s"}
                                """.formatted(email, department.getId())))
                .andExpect(status().isBadRequest());
    }
}
