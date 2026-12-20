package com.ajt.backend.domain.space;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.global.auth.AccessTokenService;
import com.ajt.backend.global.auth.AuthCookieService;
import com.ajt.backend.global.auth.CsrfTokenService;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "ajt.local-data.enabled=false")
@AutoConfigureMockMvc
@Transactional
@DisplayName("공간 찾기와 들어가기 요청 API")
class SpaceJoinRequestControllerTest {

    private static final String CSRF_TOKEN = "csrf-token";

    @Autowired private MockMvc mockMvc;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private AccessTokenService accessTokenService;

    private Member admin;
    private Member employee;
    private String space;

    @BeforeEach
    void seed() throws Exception {
        Department company = departmentRepository.save(new Department("본사"));
        admin = memberRepository.save(Member.approved(
                company, "admin@ajt.com", "최고관리자", "h", "AJT-2026-9999", Role.SUPER_ADMIN));
        employee = memberRepository.save(
                Member.approvedMember(company, "member@ajt.com", "홍길동", "h", "AJT-2026-0001"));
        String created = send(admin, post("/api/v1/spaces"), "{\"name\": \"영업\"}")
                .andReturn().getResponse().getContentAsString();
        space = "/api/v1/spaces/" + JsonPath.read(created, "$.scopeKey");
    }

    @Test
    @DisplayName("공간을 찾아 이유와 함께 요청하고, 관리자가 승인하면 들어가며 알림이 뜬다")
    void requestAndApprove() throws Exception {
        mockMvc.perform(get("/api/v1/company-spaces").cookie(token(employee)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].name").value("영업"))
                .andExpect(jsonPath("$.items[0].managers[0].name").value("최고관리자"))
                .andExpect(jsonPath("$.items[0].managers[0].userId").value(String.valueOf(admin.getId())))
                .andExpect(jsonPath("$.items[0].memberCount").value(1))
                .andExpect(jsonPath("$.items[0].myStatus").value("none"))
                .andExpect(jsonPath("$.items[0].myRequest").isEmpty())
                .andExpect(jsonPath("$.items[0].canRequest").value(true));

        String created = send(employee, post(space + "/join-requests"), "{\"reason\": \"견적서를 봐야 합니다.\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("pending"))
                .andExpect(jsonPath("$.reason").value("견적서를 봐야 합니다."))
                .andReturn().getResponse().getContentAsString();
        String requestId = JsonPath.read(created, "$.requestId");

        send(employee, post(space + "/join-requests"), "{}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SPACE_JOIN_ALREADY_REQUESTED"));
        mockMvc.perform(get(space + "/join-requests").cookie(token(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].requestId").value(requestId))
                .andExpect(jsonPath("$.items[0].userId").value(String.valueOf(employee.getId())))
                .andExpect(jsonPath("$.items[0].name").value("홍길동"))
                .andExpect(jsonPath("$.items[0].reason").value("견적서를 봐야 합니다."));
        mockMvc.perform(get("/api/v1/me/notices").cookie(token(admin)))
                .andExpect(jsonPath("$.pendingJoinRequestCount").value(1))
                .andExpect(jsonPath("$.joinRequestResultCount").value(0));

        send(admin, post("/api/v1/space-join-requests/{id}/approve", requestId), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("approved"))
                .andExpect(jsonPath("$.decidedByName").value("최고관리자"));
        mockMvc.perform(get(space + "/members").cookie(token(employee))).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/me/notices").cookie(token(employee)))
                .andExpect(jsonPath("$.joinRequestResultCount").value(1));
        send(employee, post("/api/v1/me/notices/join-requests/read"), null).andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/me/notices").cookie(token(employee)))
                .andExpect(jsonPath("$.joinRequestResultCount").value(0));
    }

    @Test
    @DisplayName("요청한 사람은 취소하고, 관리자는 거절하고, 숨긴 공간은 찾기에 나오지 않는다")
    void cancelRejectAndHide() throws Exception {
        String first = JsonPath.read(send(employee, post(space + "/join-requests"), "{}")
                .andReturn().getResponse().getContentAsString(), "$.requestId");
        send(employee, delete("/api/v1/space-join-requests/{id}", first), null).andExpect(status().isNoContent());

        String second = JsonPath.read(send(employee, post(space + "/join-requests"), null)
                .andReturn().getResponse().getContentAsString(), "$.requestId");
        send(admin, post("/api/v1/space-join-requests/{id}/reject", second), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("rejected"));
        send(admin, post("/api/v1/space-join-requests/{id}/approve", second), null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SPACE_JOIN_REQUEST_DECIDED"));
        send(admin, post("/api/v1/space-join-requests/{id}/approve", first), null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SPACE_JOIN_REQUEST_NOT_FOUND"));

        send(admin, put(space + "/visibility"), "{\"hidden\": true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hidden").value(true));
        mockMvc.perform(get("/api/v1/spaces").cookie(token(admin)))
                .andExpect(jsonPath("$.items[0].hidden").value(true))
                .andExpect(jsonPath("$.items[0].joinRequestCount").value(0));
        // 거절 결과를 아직 보지 않았으면 숨겨도 그 결과는 보인다.
        mockMvc.perform(get("/api/v1/company-spaces").cookie(token(employee)))
                .andExpect(jsonPath("$.items[0].myStatus").value("rejected"))
                .andExpect(jsonPath("$.items[0].canRequest").value(false));
        send(employee, post("/api/v1/me/notices/join-requests/read"), null);
        mockMvc.perform(get("/api/v1/company-spaces").cookie(token(employee)))
                .andExpect(jsonPath("$.items", hasSize(0)));
        send(employee, post(space + "/join-requests"), "{}").andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("이유가 200자를 넘거나 숨김 값이 없으면 400, 로그인하지 않으면 401")
    void rejectsInvalidInput() throws Exception {
        send(employee, post(space + "/join-requests"), "{\"reason\": \"%s\"}".formatted("가".repeat(201)))
                .andExpect(status().isBadRequest());
        send(admin, put(space + "/visibility"), "{}").andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/company-spaces")).andExpect(status().isUnauthorized());
    }

    private ResultActions send(Member login, MockHttpServletRequestBuilder request, String body) throws Exception {
        request.cookie(token(login), new Cookie(CsrfTokenService.CSRF_COOKIE_NAME, CSRF_TOKEN))
                .header(CsrfTokenService.CSRF_HEADER_NAME, CSRF_TOKEN);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(request);
    }

    private Cookie token(Member member) {
        return new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, accessTokenService.createAccessToken(member));
    }
}
