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
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.inquiry.Inquiry;
import com.ajt.backend.domain.inquiry.InquiryPriority;
import com.ajt.backend.domain.inquiry.InquiryRepository;
import com.ajt.backend.domain.member.AccountStatus;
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
    @Autowired private InquiryRepository inquiryRepository;
    @Autowired private DocumentRepository documentRepository;
    @Autowired private DocumentCategoryRepository categoryRepository;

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

    @Test
    @DisplayName("공간을 지우지 못하면 그 때문에 문의를 맡을 수 없게 되는 사람을 모두, 남은 문의 수와 함께 알려 준다")
    void deletionConflictNamesEveryBlockedAssignee() throws Exception {
        Department company = departmentRepository.save(new Department("본사"));
        // 최고관리자는 어느 공간에도 들어가 있지 않다. 담당자 후보 목록으로는 누가 어느 공간을 관리하는지 모른다.
        Member admin = memberRepository.save(Member.approved(
                company, "admin@ajt.com", "최고관리자", "h", "AJT-2026-9999", Role.SUPER_ADMIN));
        Member kim = person(company, "kim", "김영업");
        Member lee = person(company, "lee", "이영업");
        Member park = person(company, "park", "박겸직");
        Member author = person(company, "author", "최직원");
        String sales = createSpace(admin, "영업");
        String support = createSpace(admin, "고객지원");
        for (Member manager : new Member[] {kim, lee, park}) {
            send(admin, put(sales + "/members/{id}", manager.getId()), "{\"role\": \"manager\"}");
        }
        send(admin, put(support + "/members/{id}", park.getId()), "{\"role\": \"manager\"}");
        send(admin, delete(sales + "/members/{id}", admin.getId()), null);
        send(admin, delete(support + "/members/{id}", admin.getId()), null);
        pendingInquiries(author, kim, 2);
        pendingInquiries(author, lee, 1);
        pendingInquiries(author, park, 3);

        // 박겸직은 고객지원을 관리하므로 영업이 없어져도 문의를 맡는다. 넘길 사람이 아니다.
        send(admin, delete(sales), null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INQUIRY_ASSIGNEE_HAS_PENDING"))
                .andExpect(jsonPath("$.pendingAssignees", hasSize(2)))
                .andExpect(jsonPath("$.pendingAssignees[0].userId").value(String.valueOf(kim.getId())))
                .andExpect(jsonPath("$.pendingAssignees[0].name").value("김영업"))
                .andExpect(jsonPath("$.pendingAssignees[0].pendingCount").value(2))
                .andExpect(jsonPath("$.pendingAssignees[1].userId").value(String.valueOf(lee.getId())))
                .andExpect(jsonPath("$.pendingAssignees[1].pendingCount").value(1));
    }

    @Test
    @DisplayName("관리자 해제나 비활성화가 맡은 문의 때문에 막혀도 누구의 문의가 몇 건인지 알려 준다")
    void demotionAndDeactivationConflictsNameTheAssignee() throws Exception {
        Department company = departmentRepository.save(new Department("본사"));
        Member admin = memberRepository.save(Member.approved(
                company, "admin@ajt.com", "최고관리자", "h", "AJT-2026-9999", Role.SUPER_ADMIN));
        Member kim = person(company, "kim", "김영업");
        String sales = createSpace(admin, "영업");
        send(admin, put(sales + "/members/{id}", kim.getId()), "{\"role\": \"manager\"}");
        pendingInquiries(person(company, "author", "최직원"), kim, 2);

        send(admin, put(sales + "/members/{id}", kim.getId()), "{\"role\": \"member\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.pendingAssignees[0].userId").value(String.valueOf(kim.getId())))
                .andExpect(jsonPath("$.pendingAssignees[0].pendingCount").value(2));
        send(admin, patch("/api/v1/users/{id}", kim.getId()), "{\"accountStatus\": \"inactive\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INQUIRY_ASSIGNEE_HAS_PENDING"))
                .andExpect(jsonPath("$.pendingAssignees", hasSize(1)))
                .andExpect(jsonPath("$.pendingAssignees[0].name").value("김영업"));
    }

    @Test
    @DisplayName("마지막 관리자를 막으면 관리자를 정해야 할 공간을 승인 대기 수와 함께 알려 주고, 맡은 문의가 있으면 그것을 먼저 알린다")
    void deactivationConflictNamesSpacesNeedingManager() throws Exception {
        Department company = departmentRepository.save(new Department("본사"));
        Member admin = memberRepository.save(Member.approved(
                company, "admin@ajt.com", "최고관리자", "h", "AJT-2026-9999", Role.SUPER_ADMIN));
        Member kim = person(company, "kim", "김영업");
        String sales = createSpace(admin, "영업");
        send(admin, put(sales + "/members/{id}", kim.getId()), "{\"role\": \"manager\"}");
        send(admin, delete(sales + "/members/{id}", admin.getId()), null).andExpect(status().isNoContent());
        String scopeKey = sales.substring(sales.lastIndexOf('/') + 1);
        long categoryId = categoryRepository.findAllByScopeKeyOrderByNameAsc(scopeKey).getFirst().id();
        for (int i = 0; i < 2; i++) {
            Document document = Document.uploaded(kim.getId(), categoryId, scopeKey,
                    "규정" + i + ".md", "wiki/" + scopeKey + "/sources/규정" + i + ".md", "text/markdown", 1L);
            document.requestApproval();
            documentRepository.saveAndFlush(document);
        }
        Inquiry inquiry = inquiryRepository.saveAndFlush(
                Inquiry.create(person(company, "author", "최직원"), kim, "문의", "내용", InquiryPriority.NORMAL));

        send(admin, patch("/api/v1/users/{id}", kim.getId()), "{\"accountStatus\": \"inactive\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INQUIRY_ASSIGNEE_HAS_PENDING"))
                .andExpect(jsonPath("$.spacesNeedingManager").doesNotExist());
        inquiry.markAnswered();
        inquiryRepository.saveAndFlush(inquiry);
        // 실패한 요청은 실제로는 되돌려진다. 이 시험은 한 트랜잭션이라 직접 되돌린다.
        kim.updateByAdmin(null, null, null, AccountStatus.ACTIVE);
        memberRepository.saveAndFlush(kim);

        send(admin, patch("/api/v1/users/{id}", kim.getId()), "{\"accountStatus\": \"inactive\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SPACE_MANAGER_REQUIRED"))
                .andExpect(jsonPath("$.pendingAssignees").doesNotExist())
                .andExpect(jsonPath("$.spacesNeedingManager", hasSize(1)))
                .andExpect(jsonPath("$.spacesNeedingManager[0].scopeKey").value(scopeKey))
                .andExpect(jsonPath("$.spacesNeedingManager[0].name").value("영업"))
                .andExpect(jsonPath("$.spacesNeedingManager[0].pendingCount").value(2));
        kim.updateByAdmin(null, null, null, AccountStatus.ACTIVE);
        memberRepository.saveAndFlush(kim);
        send(kim, delete(sales + "/members/{id}", kim.getId()), null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.spacesNeedingManager[0].pendingCount").value(2));
    }

    @Test
    @DisplayName("다른 오류에는 넘길 담당자 목록을 싣지 않는다")
    void otherErrorsCarryNoAssignees() throws Exception {
        Department company = departmentRepository.save(new Department("본사"));
        Member admin = memberRepository.save(Member.approved(
                company, "admin@ajt.com", "최고관리자", "h", "AJT-2026-9999", Role.SUPER_ADMIN));

        send(admin, delete("/api/v1/spaces/S000000000000"), null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.pendingAssignees").doesNotExist());
    }

    private Member person(Department company, String id, String name) {
        return memberRepository.save(Member.approvedMember(company, id + "@ajt.com", name, "h", "AJT-" + id));
    }

    private String createSpace(Member admin, String name) throws Exception {
        String created = send(admin, post("/api/v1/spaces"), "{\"name\": \"%s\"}".formatted(name))
                .andReturn().getResponse().getContentAsString();
        return "/api/v1/spaces/" + JsonPath.read(created, "$.scopeKey");
    }

    private void pendingInquiries(Member author, Member assignee, int count) {
        for (int i = 0; i < count; i++) {
            inquiryRepository.saveAndFlush(Inquiry.create(author, assignee, "문의 " + i, "내용", InquiryPriority.NORMAL));
        }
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
