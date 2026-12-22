package com.ajt.backend.domain.document.api;

import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * 자료 목록의 올린 기간을 회사 시간(한국)의 하루로 읽는지 확인합니다.
 *
 * <p>시각은 UTC 로 저장되는데 날짜를 UTC 로 자르면, 한국 시간 아침 9시 전에 올린 자료가 그날이 아니라
 * 전날 자료로 잡혀 「오늘 올린 자료」에서 빠진다.
 */
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@AutoConfigureMockMvc
@Transactional
@DisplayName("자료 목록의 올린 기간")
class DocumentUploadedDateFilterTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private DepartmentRepository departments;
    @Autowired private MemberRepository members;
    @Autowired private WikiScopeRepository scopes;
    @Autowired private DocumentCategoryRepository categories;
    @Autowired private DocumentRepository documents;
    @Autowired private AccessTokenService accessTokens;

    @Test
    @DisplayName("그날 아침 8시에 올린 자료는 그날 목록에 나오고, 다음 날 아침 8시에 올린 자료는 나오지 않는다")
    void readsUploadedDatesInCompanyTimeZone() throws Exception {
        Member admin = members.save(Member.approved(departments.save(new Department("인사부")),
                "boss@example.test", "홍길동", "x", "AJT-2026-0001", Role.SUPER_ADMIN));
        scopes.save(WikiScope.all());
        long category = categories.save(DocumentCategory.create("ALL", "규정", null)).id();
        // 8월 3일 아침 8시 KST = 8월 2일 23시 UTC.
        uploadedAt(admin, category, "3일 아침.md", Instant.parse("2026-08-02T23:00:00Z"));
        // 8월 4일 아침 8시 KST = 8월 3일 23시 UTC.
        uploadedAt(admin, category, "4일 아침.md", Instant.parse("2026-08-03T23:00:00Z"));

        mockMvc.perform(get("/api/v1/documents")
                        .param("uploadedFrom", "2026-08-03")
                        .param("uploadedTo", "2026-08-03")
                        .cookie(new Cookie(AuthCookieService.ACCESS_TOKEN_COOKIE_NAME,
                                accessTokens.createAccessToken(admin))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].originalFileName", contains("3일 아침.md")));
    }

    private void uploadedAt(Member uploader, long category, String fileName, Instant at) {
        Document document = documents.save(Document.uploaded(
                uploader.getId(), category, "ALL", fileName, "wiki/ALL/sources/" + fileName, "text/markdown", 10).approveOnUpload());
        ReflectionTestUtils.setField(document, "createdAt", at);
        documents.flush();
    }
}
