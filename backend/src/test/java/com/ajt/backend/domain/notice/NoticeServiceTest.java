package com.ajt.backend.domain.notice;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.inquiry.InquiryService;
import com.ajt.backend.domain.inquiry.dto.InquiryCreateRequest;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.space.SpaceMember;
import com.ajt.backend.domain.space.SpaceMemberRepository;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.global.auth.AuthenticatedMember;
import jakarta.persistence.EntityManager;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@Transactional
@DisplayName("직원에게 알릴 것")
class NoticeServiceTest {

    @Autowired private NoticeService notices;
    @Autowired private InquiryService inquiries;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private WikiScopeRepository spaceRepository;
    @Autowired private SpaceMemberRepository spaceMemberRepository;
    @Autowired private DocumentRepository documentRepository;
    @Autowired private EntityManager entityManager;

    private Member employee;
    private Member manager;

    @BeforeEach
    void seed() {
        Department department = departmentRepository.save(new Department("인사부"));
        employee = memberRepository.save(Member.approvedMember(department, "emp@ajt.com", "홍길동", "h", "AJT-2026-0001"));
        manager = memberRepository.save(Member.approvedMember(department, "admin@ajt.com", "김관리", "h", "AJT-2026-0002"));
        String scopeKey = spaceRepository.save(WikiScope.create("인사")).scopeKey();
        spaceMemberRepository.saveAndFlush(SpaceMember.of(scopeKey, manager.getId(), SpaceRole.MANAGER));
    }

    @Test
    @DisplayName("답이 오면 쓴 사람에게 알리고, 쓴 사람이 열어 보면 지우고, 답을 고치면 다시 알린다")
    void unreadAnswerUntilAuthorOpensIt() {
        long inquiryId = Long.parseLong(inquiries.create(auth(employee), InquiryCreateRequest.of(
                manager.getId(), "연차 문의", "남은 연차는 돈으로 받나요?", "normal", List.of())).inquiryId());
        assertThat(notices.find(auth(employee)).unreadAnswerCount()).isZero();

        inquiries.upsertAnswer(auth(manager), inquiryId, "네, 받습니다.");
        assertThat(notices.find(auth(employee)).unreadAnswerCount()).isEqualTo(1);
        assertThat(inquiries.findInquiries(auth(employee), 1, 20, null, null, null, null, null, null, null, null)
                .items().getFirst().unreadAnswer()).isTrue();

        // 담당자가 다시 열어 보는 것은 쓴 사람이 읽은 것이 아니다.
        inquiries.getInquiry(auth(manager), inquiryId);
        assertThat(notices.find(auth(employee)).unreadAnswerCount()).isEqualTo(1);

        inquiries.getInquiry(auth(employee), inquiryId);
        assertThat(notices.find(auth(employee)).unreadAnswerCount()).isZero();
        assertThat(inquiries.findInquiries(auth(employee), 1, 20, null, null, null, null, null, null, null, null)
                .items().getFirst().unreadAnswer()).isFalse();

        inquiries.upsertAnswer(auth(manager), inquiryId, "네, 연말에 받습니다.");
        assertThat(notices.find(auth(employee)).unreadAnswerCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("반려된 내 자료는 내 자료를 볼 때까지 알리고, 다시 반려되면 또 알린다")
    void newRejectionUntilSeen() {
        Document document = documentRepository.saveAndFlush(Document.uploaded(employee.getId(), null, WikiScope.ALL_KEY,
                "규정.md", "wiki/ALL/sources/규정.md", "text/markdown", 1L).approveOnUpload());
        document.requestApproval();
        document.reject(manager.getId(), "오래된 규정입니다.");
        documentRepository.saveAndFlush(document);
        assertThat(notices.find(auth(employee)).newRejectionCount()).isEqualTo(1);
        assertThat(notices.find(auth(manager)).newRejectionCount()).isZero();

        notices.markRejectionsSeen(auth(employee));
        assertThat(notices.find(auth(employee)).newRejectionCount()).isZero();

        Document again = documentRepository.findById(document.id()).orElseThrow();
        again.requestApproval();
        again.reject(manager.getId(), "아직 오래되었습니다.");
        documentRepository.saveAndFlush(again);
        entityManager.clear();
        assertThat(notices.find(auth(employee)).newRejectionCount()).isEqualTo(1);
    }

    private static AuthenticatedMember auth(Member member) {
        return new AuthenticatedMember(member.getId(), member.getEmail(), member.getRole());
    }
}
