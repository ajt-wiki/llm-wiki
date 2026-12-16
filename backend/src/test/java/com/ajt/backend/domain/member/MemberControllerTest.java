package com.ajt.backend.domain.member;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.space.SpaceMember;
import com.ajt.backend.domain.space.SpaceMemberRepository;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.global.auth.AccessTokenService;
import com.ajt.backend.global.auth.AuthCookieService;
import com.ajt.backend.global.auth.CsrfTokenService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@AutoConfigureMockMvc
@Transactional
class MemberControllerTest {

    private static final String CSRF_TOKEN = "csrf-token";
    private final MockMvc mockMvc;
    private final DepartmentRepository departmentRepository;
    private final MemberRepository memberRepository;
    private final WikiScopeRepository spaceRepository;
    private final SpaceMemberRepository spaceMemberRepository;
    private final PasswordEncoder passwordEncoder;
    private final AccessTokenService accessTokenService;


    @Autowired
    MemberControllerTest(
            MockMvc mockMvc,
            DepartmentRepository departmentRepository,
            MemberRepository memberRepository,
            WikiScopeRepository spaceRepository,
            SpaceMemberRepository spaceMemberRepository,
            PasswordEncoder passwordEncoder,
            AccessTokenService accessTokenService
    ) {
        this.mockMvc = mockMvc;
        this.departmentRepository = departmentRepository;
        this.memberRepository = memberRepository;
        this.spaceRepository = spaceRepository;
        this.spaceMemberRepository = spaceMemberRepository;
        this.passwordEncoder = passwordEncoder;
        this.accessTokenService = accessTokenService;
    }

    @Test
    @DisplayName("GET /api/v1/me는 로그인한 사용자 정보를 반환한다")
    void meReturnsAuthenticatedMember() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        mockMvc.perform(get("/api/v1/me")
                        .cookie(accessTokenCookie(employee)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("employee@ajt.com"))
                .andExpect(jsonPath("$.department.name").value("개발부"))
                .andExpect(jsonPath("$.signupStatus").value("approved"))
                .andExpect(jsonPath("$.accountStatus").value("active"))
                .andExpect(jsonPath("$.role").value("member"))
                .andExpect(jsonPath("$.spaces", hasSize(0)));
    }

    @Test
    @DisplayName("GET /api/v1/me는 명목상 부서('최고관리자') 소속이면 부서를 노출하지 않는다(S15P11B106-183)")
    void meHidesNominalDepartment() throws Exception {
        Department nominal = departmentRepository.save(new Department(Department.NOMINAL_DEPARTMENT_NAME));
        Member member = memberRepository.save(
                approvedMember(nominal, "superadmin@ajt.com", "최고관리자", "AJT-2026-9999"));

        mockMvc.perform(get("/api/v1/me")
                        .cookie(accessTokenCookie(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("superadmin@ajt.com"))
                // 명목상 부서 소속이어도 부서명이 노출되지 않는다(department = null).
                .andExpect(jsonPath("$.department").value(nullValue()));
    }

    @Test
    @DisplayName("GET /api/v1/me는 로그인 후 비활성화된 계정의 기존 토큰을 401로 거절한다(S15P11B106-198)")
    void meRejectsDeactivatedAccountWithExistingToken() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));
        Cookie token = accessTokenCookie(employee);
        // 로그인(토큰 발급) 이후 관리자가 계정을 비활성화한 상황을 재현한다.
        employee.updateByAdmin(null, null, null, AccountStatus.INACTIVE);
        memberRepository.save(employee);

        mockMvc.perform(get("/api/v1/me").cookie(token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_ACCESS_TOKEN"));
    }

    @Test
    @DisplayName("GET /api/v1/me는 미승인(PENDING) 계정의 토큰을 401로 거절한다(S15P11B106-198)")
    void meRejectsUnapprovedAccount() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member pending = memberRepository.save(
                Member.signup(department, "pending@ajt.com", "대기자", passwordEncoder.encode("password123!")));

        mockMvc.perform(get("/api/v1/me").cookie(accessTokenCookie(pending)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_ACCESS_TOKEN"));
    }

    @Test
    @DisplayName("GET /api/v1/me는 인증 쿠키가 없으면 401 INVALID_ACCESS_TOKEN을 반환한다")
    void meRejectsMissingToken() throws Exception {
        mockMvc.perform(get("/api/v1/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_ACCESS_TOKEN"))
                .andExpect(jsonPath("$.message").value("로그인이 필요합니다."));
    }

    @Test
    @DisplayName("GET /api/v1/users는 관리자에게 사용자 목록을 반환한다")
    void usersReturnsListForAdmin() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        memberRepository.save(approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        mockMvc.perform(get("/api/v1/users")
                        .param("signupStatus", "approved")
                        .param("keyword", "홍")
                        .cookie(accessTokenCookie(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].email").value("employee@ajt.com"))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalCount").value(1));
    }

    @Test
    @DisplayName("GET /api/v1/users는 일반 사용자에게 403 ADMIN_PERMISSION_REQUIRED를 반환한다")
    void usersRejectsEmployee() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        mockMvc.perform(get("/api/v1/users")
                        .cookie(accessTokenCookie(employee)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_PERMISSION_REQUIRED"))
                .andExpect(jsonPath("$.message").value("관리자 권한이 필요합니다."));
    }

    @Test
    @DisplayName("GET /api/v1/users는 로그인 후 사원으로 강등된 관리자의 기존 토큰을 403으로 거절한다(S15P11B106-198)")
    void adminApiRejectsDemotedAdminWithExistingToken() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        Cookie token = accessTokenCookie(admin);
        // 로그인(토큰 발급) 이후 최고관리자가 이 계정을 구성원으로 강등한 상황을 재현한다.
        admin.updateByAdmin(null, null, Role.MEMBER, null);
        memberRepository.save(admin);

        // 토큰에 admin이 남아 있어도, DB 최신 role(MEMBER) 기준으로 권한이 만들어져 관리자 전용 API가 막힌다.
        mockMvc.perform(get("/api/v1/users").cookie(token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_PERMISSION_REQUIRED"));
    }

    @Test
    @DisplayName("GET /api/v1/users는 공간 관리자에게도 목록을 반환한다(S15P11B106-104)")
    void usersReturnsListForSpaceManager() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member manager = spaceManager(department);
        memberRepository.save(approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        mockMvc.perform(get("/api/v1/users")
                        .cookie(accessTokenCookie(manager)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(2));
    }

    @Test
    @DisplayName("GET /api/v1/signup-requests는 공간 관리자에게 403을 반환한다(가입 신청은 최고관리자만)")
    void signupRequestsRejectsSpaceManager() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member manager = spaceManager(department);

        mockMvc.perform(get("/api/v1/signup-requests")
                        .cookie(accessTokenCookie(manager)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_PERMISSION_REQUIRED"));
    }

    @Test
    @DisplayName("GET /api/v1/users/{userId}는 최고관리자에게 사용자 단건 상세를 반환한다(S15P11B106-222)")
    void userDetailReturnsForSuperAdmin() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member superAdmin = memberRepository.save(superAdmin(department));
        Member employee = memberRepository.save(approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        mockMvc.perform(get("/api/v1/users/{userId}", employee.getId())
                        .cookie(accessTokenCookie(superAdmin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(String.valueOf(employee.getId())))
                .andExpect(jsonPath("$.email").value("employee@ajt.com"))
                .andExpect(jsonPath("$.department.name").value("개발부"));
    }

    @Test
    @DisplayName("GET /api/v1/users/{userId}는 공간 관리자에게 403을 반환한다(상세는 최고관리자만, S15P11B106-222)")
    void userDetailRejectsSpaceManager() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member manager = spaceManager(department);
        Member employee = memberRepository.save(approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        mockMvc.perform(get("/api/v1/users/{userId}", employee.getId())
                        .cookie(accessTokenCookie(manager)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_PERMISSION_REQUIRED"));
    }

    @Test
    @DisplayName("GET /api/v1/users/{userId}는 존재하지 않는 사용자에 404를 반환한다")
    void userDetailNotFound() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member superAdmin = memberRepository.save(superAdmin(department));

        mockMvc.perform(get("/api/v1/users/{userId}", Long.MAX_VALUE)
                        .cookie(accessTokenCookie(superAdmin)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MEMBER_NOT_FOUND"));
    }

    @Test
    @DisplayName("GET /api/v1/users/{userId}는 일반 사용자에게 403을 반환한다")
    void userDetailRejectsEmployee() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        mockMvc.perform(get("/api/v1/users/{userId}", employee.getId())
                        .cookie(accessTokenCookie(employee)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_PERMISSION_REQUIRED"));
    }

    @Test
    @DisplayName("PATCH /api/v1/users/{userId}는 공간 관리자에게 403을 반환한다(수정은 최고관리자만, S15P11B106-222)")
    void updateUserRejectsSpaceManager() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member manager = spaceManager(department);
        Member employee = memberRepository.save(approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        mockMvc.perform(patch("/api/v1/users/{userId}", employee.getId())
                        .cookie(accessTokenCookie(manager))
                        .cookie(csrfCookie())
                        .header(CsrfTokenService.CSRF_HEADER_NAME, CSRF_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "새이름"
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_PERMISSION_REQUIRED"));
    }

    @Test
    @DisplayName("PATCH /api/v1/users/{userId}는 최고관리자가 자기 자신을 사원으로 강등하면 409를 반환한다")
    void updateUserRejectsSelfDemotion() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));

        mockMvc.perform(patch("/api/v1/users/{userId}", admin.getId())
                        .cookie(accessTokenCookie(admin))
                        .cookie(csrfCookie())
                        .header(CsrfTokenService.CSRF_HEADER_NAME, CSRF_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "role": "member"
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SELF_PRIVILEGE_REMOVAL_FORBIDDEN"));
    }

    @Test
    @DisplayName("PATCH /api/v1/users/{userId}는 관리자가 사용자 정보를 수정한다")
    void updateUserChangesMember() throws Exception {
        Department beforeDepartment = departmentRepository.save(new Department("개발부"));
        Department afterDepartment = departmentRepository.save(new Department("인사부"));
        Member admin = memberRepository.save(superAdmin(beforeDepartment));
        Member employee = memberRepository.save(approvedMember(beforeDepartment, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        mockMvc.perform(patch("/api/v1/users/{userId}", employee.getId())
                        .cookie(accessTokenCookie(admin))
                        .cookie(csrfCookie())
                        .header(CsrfTokenService.CSRF_HEADER_NAME, CSRF_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "김관리",
                                  "role": "super_admin",
                                  "departmentId": "%s",
                                  "accountStatus": "inactive"
                                }
                                """.formatted(afterDepartment.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("김관리"))
                .andExpect(jsonPath("$.role").value("super_admin"))
                .andExpect(jsonPath("$.department.name").value("인사부"))
                .andExpect(jsonPath("$.accountStatus").value("inactive"));
    }

    @Test
    @DisplayName("PATCH /api/v1/users/{userId}는 잘못된 계정 상태를 한글 메시지로 거절한다")
    void updateUserRejectsInvalidAccountStatus() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        Member employee = memberRepository.save(approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        mockMvc.perform(patch("/api/v1/users/{userId}", employee.getId())
                        .cookie(accessTokenCookie(admin))
                        .cookie(csrfCookie())
                        .header(CsrfTokenService.CSRF_HEADER_NAME, CSRF_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "accountStatus": "sleep"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("계정 상태는 active 또는 inactive만 사용할 수 있습니다."));
    }

    @Test
    @DisplayName("GET /api/v1/signup-requests는 가입 신청 목록을 반환한다")
    void signupRequestsReturnsPendingMembers() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        memberRepository.save(Member.signup(department, "pending@ajt.com", "신청자", passwordEncoder.encode("password123!")));

        mockMvc.perform(get("/api/v1/signup-requests")
                        .cookie(accessTokenCookie(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].email").value("pending@ajt.com"))
                .andExpect(jsonPath("$.items[0].signupStatus").value("pending"));
    }

    @Test
    @DisplayName("POST /api/v1/signup-requests/{userId}/approve는 본문 없이도, 들어갈 공간을 함께 보내도 승인한다")
    void approveSignupRequestApprovesMember() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        Member first = memberRepository.save(Member.signup(department, "first@ajt.com", "신청자", "hash"));
        Member second = memberRepository.save(Member.signup(department, "second@ajt.com", "신청자", "hash"));
        String scopeKey = spaceRepository.save(WikiScope.create("신제품 출시")).scopeKey();

        mockMvc.perform(post("/api/v1/signup-requests/{userId}/approve", first.getId())
                        .cookie(accessTokenCookie(admin))
                        .cookie(csrfCookie())
                        .header(CsrfTokenService.CSRF_HEADER_NAME, CSRF_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeNo").isNotEmpty())
                .andExpect(jsonPath("$.signupStatus").value("approved"))
                .andExpect(jsonPath("$.accountStatus").value("active"));
        mockMvc.perform(post("/api/v1/signup-requests/{userId}/approve", second.getId())
                        .cookie(accessTokenCookie(admin))
                        .cookie(csrfCookie())
                        .header(CsrfTokenService.CSRF_HEADER_NAME, CSRF_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scopeKeys\": [\"%s\"]}".formatted(scopeKey)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/me").cookie(accessTokenCookie(second)))
                .andExpect(jsonPath("$.spaces[0].name").value("신제품 출시"))
                .andExpect(jsonPath("$.spaces[0].role").value("member"));
    }

    @Test
    @DisplayName("POST /api/v1/signup-requests/{userId}/reject는 가입 신청을 거부한다")
    void rejectSignupRequestRejectsMember() throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        Member pending = memberRepository.save(Member.signup(
                department,
                "pending@ajt.com",
                "신청자",
                passwordEncoder.encode("password123!")
        ));

        mockMvc.perform(post("/api/v1/signup-requests/{userId}/reject", pending.getId())
                        .cookie(accessTokenCookie(admin))
                        .cookie(csrfCookie())
                        .header(CsrfTokenService.CSRF_HEADER_NAME, CSRF_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.signupStatus").value("rejected"))
                .andExpect(jsonPath("$.accountStatus").value("inactive"));
    }

    private Cookie accessTokenCookie(Member member) {
        return new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, accessTokenService.createAccessToken(member));
    }

    private Cookie csrfCookie() {
        return new Cookie(CsrfTokenService.CSRF_COOKIE_NAME, CSRF_TOKEN);
    }

    private Member spaceManager(Department department) {
        Member manager = memberRepository.save(
                approvedMember(department, "manager@ajt.com", "공간 관리자", "AJT-2026-9999"));
        WikiScope space = spaceRepository.save(WikiScope.create("개발"));
        spaceMemberRepository.saveAndFlush(SpaceMember.of(space.scopeKey(), manager.getId(), SpaceRole.MANAGER));
        return manager;
    }

    private Member superAdmin(Department department) {
        return Member.approved(
                department,
                "superadmin@ajt.com",
                "최고관리자",
                passwordEncoder.encode("password123!"),
                "AJT-2026-9000",
                Role.SUPER_ADMIN
        );
    }

    private Member approvedMember(Department department, String email, String name, String employeeNo) {
        return Member.approvedMember(
                department,
                email,
                name,
                passwordEncoder.encode("password123!"),
                employeeNo
        );
    }
}