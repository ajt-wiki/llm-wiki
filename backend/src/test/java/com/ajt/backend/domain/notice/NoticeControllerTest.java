package com.ajt.backend.domain.notice;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.global.auth.AccessTokenService;
import com.ajt.backend.global.auth.AuthCookieService;
import com.ajt.backend.global.auth.CsrfTokenService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@AutoConfigureMockMvc
@Transactional
@DisplayName("메뉴 알림 API")
class NoticeControllerTest {

    private static final String CSRF_TOKEN = "csrf-token";

    @Autowired private MockMvc mockMvc;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private AccessTokenService accessTokenService;

    @Test
    @DisplayName("GET /api/v1/me/notices 는 로그인한 사람의 새 답변·새 반려 수를 돌려준다")
    void findNotices() throws Exception {
        Member employee = employee();

        mockMvc.perform(get("/api/v1/me/notices").cookie(accessToken(employee)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadAnswerCount").value(0))
                .andExpect(jsonPath("$.newRejectionCount").value(0));
        mockMvc.perform(get("/api/v1/me/notices")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("POST /api/v1/me/notices/rejections/read 는 반려 알림을 지우고 204 를 돌려준다")
    void markRejectionsSeen() throws Exception {
        mockMvc.perform(post("/api/v1/me/notices/rejections/read")
                        .cookie(accessToken(employee()))
                        .cookie(new Cookie(CsrfTokenService.CSRF_COOKIE_NAME, CSRF_TOKEN))
                        .header(CsrfTokenService.CSRF_HEADER_NAME, CSRF_TOKEN))
                .andExpect(status().isNoContent());
    }

    private Member employee() {
        Department department = departmentRepository.save(new Department("인사부"));
        return memberRepository.save(Member.approvedMember(department, "emp@ajt.com", "홍길동", "h", "AJT-2026-0001"));
    }

    private Cookie accessToken(Member member) {
        return new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, accessTokenService.createAccessToken(member));
    }
}
