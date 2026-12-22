package com.ajt.backend.global.page;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.global.auth.AccessTokenService;
import com.ajt.backend.global.auth.AuthCookieService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 건너뛸 줄 수가 int를 넘는 페이지 번호는 서버 오류(500)가 아니라 잘못된 요청(400)이다. */
@SpringBootTest(properties = {
        // 예시 자료를 넣는 시험과 DB 를 나눠 쓰면, 그 시험이 먼저 돌았을 때 부서 이름이 겹친다.
        "spring.datasource.url=jdbc:h2:mem:ajt_test_huge_page;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"
                + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@AutoConfigureMockMvc
@Transactional
class HugePageNumberTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private DepartmentRepository departmentRepository;
    @Autowired
    private MemberRepository memberRepository;
    @Autowired
    private AccessTokenService accessTokenService;

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/v1/users", "/api/v1/signup-requests", "/api/v1/documents", "/api/v1/wikis",
            "/api/v1/wiki-search?keyword=연차", "/api/v1/questions", "/api/v1/inquiries",
            "/api/v1/activity-logs", "/api/v1/ai-jobs"
    })
    @DisplayName("아주 큰 페이지 번호는 400으로 거절한다")
    void rejectsPageNumberThatOverflowsOffset(String path) throws Exception {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(Member.approved(
                department, "page-admin@ajt.com", "최고관리자", "hash", "AJT-2026-9100", Role.SUPER_ADMIN));
        Cookie cookie = new Cookie(
                AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, accessTokenService.createAccessToken(admin));

        mockMvc.perform(get(path).param("page", "2147483647").param("size", "100").cookie(cookie))
                .andExpect(status().isBadRequest());
    }
}
