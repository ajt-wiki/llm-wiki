package com.ajt.backend.domain.space;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
@DisplayName("공간 API")
class SpaceControllerTest {

    private static final String CSRF_TOKEN = "csrf-token";

    @Autowired private MockMvc mockMvc;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private AccessTokenService accessTokenService;

    @Test
    @DisplayName("공간을 만들고 이름을 바꾸고 사람을 넣고 빼고 지운다")
    void managesSpace() throws Exception {
        Department company = departmentRepository.save(new Department("본사"));
        Member admin = memberRepository.save(Member.approved(
                company, "admin@ajt.com", "최고관리자", "h", "AJT-2026-9999", Role.SUPER_ADMIN));
        Member member = memberRepository.save(
                Member.approvedMember(company, "member@ajt.com", "홍길동", "h", "AJT-2026-0001"));

        String created = send(admin, post("/api/v1/spaces"), "{\"name\": \"신제품 출시\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("신제품 출시"))
                .andExpect(jsonPath("$.myRole").value("manager"))
                .andReturn().getResponse().getContentAsString();
        String space = "/api/v1/spaces/" + JsonPath.read(created, "$.scopeKey");

        send(admin, patch(space), "{\"name\": \"신제품\"}").andExpect(jsonPath("$.name").value("신제품"));
        send(admin, put(space + "/members/{id}", member.getId()), "{\"role\": \"member\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(String.valueOf(member.getId())))
                .andExpect(jsonPath("$.role").value("member"));
        mockMvc.perform(get("/api/v1/spaces").cookie(token(member)))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].canManage").value(false));
        mockMvc.perform(get(space + "/members").cookie(token(member)))
                .andExpect(jsonPath("$.items", hasSize(2)));
        send(admin, delete(space + "/members/{id}", member.getId()), null).andExpect(status().isNoContent());
        mockMvc.perform(get(space + "/members").cookie(token(member))).andExpect(status().isNotFound());
        send(admin, delete(space), null).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("빈 이름·모르는 역할은 400, 로그인하지 않으면 401을 돌려준다")
    void rejectsInvalidInput() throws Exception {
        Department company = departmentRepository.save(new Department("본사"));
        Member admin = memberRepository.save(Member.approved(
                company, "admin@ajt.com", "최고관리자", "h", "AJT-2026-9999", Role.SUPER_ADMIN));

        send(admin, post("/api/v1/spaces"), "{\"name\": \" \"}").andExpect(status().isBadRequest());
        send(admin, post("/api/v1/spaces"), "{\"name\": \"%s\"}".formatted("가".repeat(51)))
                .andExpect(status().isBadRequest());
        send(admin, put("/api/v1/spaces/D1/members/1"), "{\"role\": \"owner\"}").andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/spaces")).andExpect(status().isUnauthorized());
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
