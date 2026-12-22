package com.ajt.backend.domain.document.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.global.auth.AccessTokenService;
import com.ajt.backend.global.auth.AuthCookieService;
import com.ajt.backend.global.auth.CsrfTokenService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@AutoConfigureMockMvc
@Transactional
@DisplayName("옛 버전 보관 API")
class VersionRetentionControllerTest {

    private static final String CSRF_TOKEN = "csrf-token";

    @Autowired private MockMvc mockMvc;
    @Autowired private DepartmentRepository departments;
    @Autowired private MemberRepository members;
    @Autowired private WikiScopeRepository scopes;
    @Autowired private DocumentCategoryRepository categories;
    @Autowired private DocumentRepository documents;
    @Autowired private AccessTokenService accessTokens;

    private Member superAdmin;
    private Member employee;

    @BeforeEach
    void seed() {
        Department department = departments.save(new Department("인사부"));
        superAdmin = members.save(member(department, "boss@example.test", Role.SUPER_ADMIN));
        employee = members.save(member(department, "staff@example.test", Role.MEMBER));
    }

    @Test
    @DisplayName("정하기 전에는 모두 보관이고, 정하면 누가 정했는지와 함께 돌려준다")
    void changesRetention() throws Exception {
        mockMvc.perform(get("/api/v1/version-retention").cookie(accessToken(superAdmin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keepCount").isEmpty())
                .andExpect(jsonPath("$.minimumAgeDays").value(30))
                .andExpect(jsonPath("$.stored.count").value(0))
                .andExpect(jsonPath("$.stored.bytes").value(0));
        mockMvc.perform(get("/api/v1/version-retention/preview").param("keepCount", "10")
                        .cookie(accessToken(superAdmin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(0));

        mockMvc.perform(withBody(put("/api/v1/version-retention"), superAdmin, "{\"keepCount\": 10}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keepCount").value(10))
                .andExpect(jsonPath("$.updatedByName").value("홍길동"));
        mockMvc.perform(withBody(put("/api/v1/version-retention"), superAdmin, "{\"keepCount\": null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keepCount").isEmpty());
    }

    @Test
    @DisplayName("최고관리자가 아니면 403, 개수가 범위를 벗어나면 400이다")
    void rejectsInvalidRequests() throws Exception {
        mockMvc.perform(get("/api/v1/version-retention").cookie(accessToken(employee)))
                .andExpect(status().isForbidden());
        mockMvc.perform(withBody(put("/api/v1/version-retention"), employee, "{\"keepCount\": 10}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(withBody(put("/api/v1/version-retention"), superAdmin, "{\"keepCount\": 0}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("켤지 끌지 보내지 않으면 400이다")
    void rejectsMissingKeepAll() throws Exception {
        mockMvc.perform(withBody(put("/api/v1/documents/1/version-retention"), superAdmin, "{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("자료마다 모든 버전 보관을 켜고 끈다")
    void changesKeepAllOfDocument() throws Exception {
        scopes.save(WikiScope.all());
        long category = categories.save(DocumentCategory.create("ALL", "규정", null)).id();
        long id = documents.save(Document.uploaded(
                superAdmin.getId(), category, "ALL", "계약서.md", "wiki/ALL/sources/1/original.md", "text/markdown", 10).approveOnUpload())
                .id();

        mockMvc.perform(withBody(put("/api/v1/documents/{id}/version-retention", id), superAdmin,
                        "{\"keepAll\": true}"))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/documents/{id}/versions", id).cookie(accessToken(superAdmin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keepAllVersions").value(true))
                .andExpect(jsonPath("$.items[0].fileRemoved").value(false));
        mockMvc.perform(withBody(put("/api/v1/documents/{id}/version-retention", id), employee,
                        "{\"keepAll\": false}"))
                .andExpect(status().isForbidden());
    }

    private MockHttpServletRequestBuilder withBody(MockHttpServletRequestBuilder request, Member member, String body) {
        return request.cookie(accessToken(member), new Cookie(CsrfTokenService.CSRF_COOKIE_NAME, CSRF_TOKEN))
                .header(CsrfTokenService.CSRF_HEADER_NAME, CSRF_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private Cookie accessToken(Member member) {
        return new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME, accessTokens.createAccessToken(member));
    }

    private static Member member(Department department, String email, Role role) {
        return Member.approved(department, email, "홍길동", "x", "AJT-" + email.hashCode(), role);
    }
}
