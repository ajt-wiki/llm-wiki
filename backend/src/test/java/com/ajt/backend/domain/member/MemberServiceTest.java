package com.ajt.backend.domain.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.inquiry.Inquiry;
import com.ajt.backend.domain.inquiry.InquiryPriority;
import com.ajt.backend.domain.inquiry.InquiryRepository;
import com.ajt.backend.domain.member.dto.SignupApprovalResponse;
import com.ajt.backend.domain.member.dto.SignupRejectionResponse;
import com.ajt.backend.domain.member.dto.SignupRequestListResponse;
import com.ajt.backend.domain.member.dto.UserListResponse;
import com.ajt.backend.domain.member.dto.UserResponse;
import com.ajt.backend.domain.member.dto.UserUpdateRequest;
import com.ajt.backend.domain.space.SpaceMember;
import com.ajt.backend.domain.space.SpaceMemberRepository;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.time.CompanyTime;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@Transactional
class MemberServiceTest {
    private final MemberService memberService;
    private final DepartmentRepository departmentRepository;
    private final MemberRepository memberRepository;
    private final WikiScopeRepository spaceRepository;
    private final SpaceMemberRepository spaceMemberRepository;
    private final InquiryRepository inquiryRepository;
    private final PasswordEncoder passwordEncoder;
    private final DocumentRepository documentRepository;
    private final DocumentCategoryRepository documentCategoryRepository;

    @Autowired
    MemberServiceTest(
            MemberService memberService,
            DepartmentRepository departmentRepository,
            MemberRepository memberRepository,
            WikiScopeRepository spaceRepository,
            SpaceMemberRepository spaceMemberRepository,
            InquiryRepository inquiryRepository,
            PasswordEncoder passwordEncoder,
            DocumentRepository documentRepository,
            DocumentCategoryRepository documentCategoryRepository
    ) {
        this.memberService = memberService;
        this.departmentRepository = departmentRepository;
        this.memberRepository = memberRepository;
        this.spaceRepository = spaceRepository;
        this.spaceMemberRepository = spaceMemberRepository;
        this.inquiryRepository = inquiryRepository;
        this.passwordEncoder = passwordEncoder;
        this.documentRepository = documentRepository;
        this.documentCategoryRepository = documentCategoryRepository;
    }

    @Test
    @DisplayName("내 정보 조회는 토큰의 회원 ID로 최신 회원 정보를 반환한다")
    void findMeReturnsCurrentMember() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member member = memberRepository.save(approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        UserResponse response = memberService.findMe(new AuthenticatedMember(member.getId(), member.getEmail(), Role.MEMBER));

        assertThat(response.userId()).isEqualTo(String.valueOf(member.getId()));
        assertThat(response.email()).isEqualTo("employee@ajt.com");
        assertThat(response.department().name()).isEqualTo("개발부");
        assertThat(response.signupStatus()).isEqualTo("approved");
        assertThat(response.accountStatus()).isEqualTo("active");
        assertThat(response.role()).isEqualTo("member");
        assertThat(response.spaces()).isEmpty();
    }

    @Test
    @DisplayName("관리자 사용자 목록 조회는 필터와 검색어에 맞는 사용자만 반환한다")
    void findUsersFiltersByStatusRoleAndKeyword() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        memberRepository.save(approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));
        memberRepository.save(Member.signup(department, "pending@ajt.com", "신청자", passwordEncoder.encode("password123!")));

        UserListResponse response = memberService.findUsers(
                new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN),
                1,
                20,
                "active",
                "approved",
                "member",
                null,
                "홍",
                "createdAt,desc"
        );

        assertThat(response.totalCount()).isEqualTo(1);
        assertThat(response.items().getFirst().email()).isEqualTo("employee@ajt.com");
    }

    @Test
    @DisplayName("직원 현황 검색은 소속 부서명으로도 조회된다(S15P11B106-146)")
    void findUsersSearchesByDepartmentName() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Department hr = departmentRepository.save(new Department("인사부"));
        Member admin = memberRepository.save(superAdmin(dev)); // admin@ajt.com, 개발부
        memberRepository.save(approvedMember(dev, "dev.emp@ajt.com", "김개발", "AJT-2026-1001"));
        memberRepository.save(approvedMember(hr, "hr.emp@ajt.com", "이인사", "AJT-2026-1002"));

        UserListResponse response = memberService.findUsers(
                new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN),
                1, 20, null, null, null, null, "개발부", null);

        // 개발부 소속(관리자 + 김개발)만 조회되고 인사부 소속(이인사)은 제외된다.
        assertThat(response.items()).extracting("email")
                .contains("superadmin@ajt.com", "dev.emp@ajt.com")
                .doesNotContain("hr.emp@ajt.com");
    }

    @Test
    @DisplayName("직원 현황 검색은 이메일로도 조회된다(기존 유지, S15P11B106-146)")
    void findUsersSearchesByEmail() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(dev));
        memberRepository.save(approvedMember(dev, "special.person@ajt.com", "김개발", "AJT-2026-1001"));

        UserListResponse response = memberService.findUsers(
                new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN),
                1, 20, null, null, null, null, "special.person", null);

        assertThat(response.items()).extracting("email")
                .contains("special.person@ajt.com")
                .doesNotContain("superadmin@ajt.com");
    }

    @Test
    @DisplayName("사용자 목록은 departmentId로 해당 부서 소속만 조회한다(S15P11B106-260)")
    void findUsersFiltersByDepartmentId() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Department hr = departmentRepository.save(new Department("인사부"));
        Member admin = memberRepository.save(superAdmin(dev)); // admin@ajt.com, 개발부
        memberRepository.save(approvedMember(dev, "dev.emp@ajt.com", "김개발", "AJT-2026-1001"));
        memberRepository.save(approvedMember(hr, "hr.emp@ajt.com", "이인사", "AJT-2026-1002"));

        UserListResponse response = memberService.findUsers(
                new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN),
                1, 20, null, null, null, String.valueOf(dev.getId()), null, null);

        assertThat(response.items()).extracting("email")
                .contains("superadmin@ajt.com", "dev.emp@ajt.com")
                .doesNotContain("hr.emp@ajt.com");
    }

    @Test
    @DisplayName("departmentId가 숫자가 아니면 400으로 거절한다(S15P11B106-260)")
    void findUsersRejectsNonNumericDepartmentId() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(dev));
        AuthenticatedMember actor = new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN);

        assertThatThrownBy(() ->
                memberService.findUsers(actor, 1, 20, null, null, null, "abc", null, null))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_REQUEST);
    }

    @Test
    @DisplayName("사용자 수정은 전달된 필드만 변경한다")
    void updateUserChangesOnlyRequestedFields() {
        Department beforeDepartment = departmentRepository.save(new Department("개발부"));
        Department afterDepartment = departmentRepository.save(new Department("인사부"));
        Member admin = memberRepository.save(superAdmin(beforeDepartment));
        Member employee = memberRepository.save(approvedMember(beforeDepartment, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        UserResponse response = memberService.updateUser(
                new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN),
                employee.getId(),
                UserUpdateRequest.of("김싸피", "super_admin", String.valueOf(afterDepartment.getId()), "inactive")
        );

        assertThat(response.name()).isEqualTo("김싸피");
        assertThat(response.role()).isEqualTo("super_admin");
        assertThat(response.department().name()).isEqualTo("인사부");
        assertThat(response.accountStatus()).isEqualTo("inactive");
    }

    @Test
    @DisplayName("사용자 수정에서 필수 필드에 명시적 null을 보내면 400")
    void updateUserRejectsExplicitNull() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        Member employee = memberRepository.save(
                approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));
        AuthenticatedMember adminMember = new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN);
        // role 키가 전달됐지만 값이 null(명시적 null) → 필수 필드라 400
        UserUpdateRequest request =
                UserUpdateRequest.of("김싸피", null, String.valueOf(department.getId()), "active");

        assertThatThrownBy(() -> memberService.updateUser(adminMember, employee.getId(), request))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_REQUEST);
    }

    @Test
    @DisplayName("가입 승인되지 않은(PENDING) 계정은 사용자 수정 API로 수정할 수 없다(409)")
    void updateUserRejectsNonApprovedTarget() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        Member pending = memberRepository.save(Member.signup(
                department, "pending@ajt.com", "신청자", passwordEncoder.encode("password123!")));
        AuthenticatedMember actor = new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN);
        // 승인 절차 우회 시도: PENDING 계정을 곧바로 활성 관리자로 바꾸려 함
        UserUpdateRequest request = UserUpdateRequest.of(null, "super_admin", null, "active");

        assertThatThrownBy(() -> memberService.updateUser(actor, pending.getId(), request))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.USER_NOT_MODIFIABLE);
    }

    @Test
    @DisplayName("가입 신청 승인은 사번을 발급하고 approved active 상태로 바꾼다")
    void approveSignupRequestActivatesMember() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        Member pending = memberRepository.save(Member.signup(
                department,
                "pending@ajt.com",
                "신청자",
                passwordEncoder.encode("password123!")
        ));

        SignupApprovalResponse response = memberService.approveSignupRequest(
                new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN),
                pending.getId(),
                List.of()
        );

        assertThat(response.employeeNo()).startsWith("AJT-");
        assertThat(response.signupStatus()).isEqualTo("approved");
        assertThat(response.accountStatus()).isEqualTo("active");
        assertThat(pending.getSignupStatus()).isEqualTo(SignupStatus.APPROVED);
        assertThat(pending.getAccountStatus()).isEqualTo(AccountStatus.ACTIVE);
    }

    @Test
    @DisplayName("사번은 그해 가장 큰 번호의 다음이다 — 9999번을 넘어도 이어진다")
    void employeeNoFollowsTheLargestOfTheYear() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        String year = "AJT-%d-".formatted(LocalDate.now(CompanyTime.zone()).getYear());
        memberRepository.save(approvedMember(department, "a@ajt.com", "가", year + "0001"));
        memberRepository.save(approvedMember(department, "b@ajt.com", "나", year + "9999"));
        memberRepository.save(approvedMember(department, "c@ajt.com", "다", year + "10000"));
        memberRepository.save(approvedMember(department, "d@ajt.com", "라", "AJT-2020-20000"));
        Member pending = memberRepository.save(Member.signup(department, "pending@ajt.com", "신청자", "hash"));

        SignupApprovalResponse response = memberService.approveSignupRequest(
                new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN), pending.getId(), List.of());

        assertThat(response.employeeNo()).isEqualTo(year + "10001");
    }

    @Test
    @DisplayName("가입 신청 목록은 승인 완료 항목에 발급된 사번을 담고, 대기 항목은 사번이 null이다")
    void signupRequestListIncludesEmployeeNo() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        AuthenticatedMember actor = new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN);
        Member pending = memberRepository.save(Member.signup(
                department, "pending@ajt.com", "신청자", passwordEncoder.encode("password123!")));
        memberService.approveSignupRequest(actor, pending.getId(), List.of());

        // 승인 완료 탭: 발급된 사번이 응답에 포함된다
        SignupRequestListResponse approved = memberService.findSignupRequests(actor, 1, 20, "approved", "신청자");
        assertThat(approved.items()).hasSize(1);
        assertThat(approved.items().get(0).employeeNo()).startsWith("AJT-");

        // 대기 탭: 아직 사번이 없으므로 null
        memberRepository.save(Member.signup(
                department, "pending2@ajt.com", "대기자", passwordEncoder.encode("password123!")));
        SignupRequestListResponse pendingList = memberService.findSignupRequests(actor, 1, 20, "pending", "대기자");
        assertThat(pendingList.items()).hasSize(1);
        assertThat(pendingList.items().get(0).employeeNo()).isNull();
    }

    @Test
    @DisplayName("가입을 승인하면서 고른 공간에 구성원으로 넣는다")
    void approveSignupRequestJoinsSpaces() {
        Department department = departmentRepository.save(new Department("개발부"));
        AuthenticatedMember actor = auth(memberRepository.save(superAdmin(department)));
        Member pending = memberRepository.save(Member.signup(department, "pending@ajt.com", "신청자", "hash"));
        String first = spaceRepository.save(WikiScope.create("개발")).scopeKey();
        String second = spaceRepository.save(WikiScope.create("신제품 출시")).scopeKey();

        memberService.approveSignupRequest(actor, pending.getId(), List.of(second, first, second));

        assertThat(memberService.findMe(auth(pending)).spaces()).extracting("name", "role")
                .containsExactly(tuple("개발", "member"), tuple("신제품 출시", "member"));
    }

    @Test
    @DisplayName("최고관리자는 다른 사람을 최고관리자로 올리고 내릴 수 있고, 자신은 내릴 수 없어 한 명은 늘 남는다")
    void superAdminRoleCanBeGivenAndTaken() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member first = memberRepository.save(superAdmin(department));
        Member second = memberRepository.save(approvedMember(department, "second@ajt.com", "둘째", "AJT-2026-0002"));
        UserUpdateRequest promote = new UserUpdateRequest();
        promote.setRole("super_admin");
        UserUpdateRequest demote = new UserUpdateRequest();
        demote.setRole("member");

        assertThat(memberService.updateUser(auth(first), second.getId(), promote).role()).isEqualTo("super_admin");
        assertThat(memberService.updateUser(auth(second), first.getId(), demote).role()).isEqualTo("member");
        // 토큰에는 아직 최고관리자로 남아 있어도 DB 의 지금 역할로 막는다.
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED, () -> memberService.updateUser(
                new AuthenticatedMember(first.getId(), first.getEmail(), Role.SUPER_ADMIN), second.getId(), demote));
        assertError(ErrorCode.SELF_PRIVILEGE_REMOVAL_FORBIDDEN,
                () -> memberService.updateUser(auth(second), second.getId(), demote));
    }

    @Test
    @DisplayName("공간 관리자는 넣을 사람을 찾을 수 있지만 남의 공간은 보지 못하고 회원 정보를 고치지 못한다")
    void spaceManagerFindsUsersOnly() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member manager = spaceManager(department, "개발");
        Member other = spaceManager(department, "인사 평가");
        UserUpdateRequest request = new UserUpdateRequest();
        request.setName("새이름");

        UserListResponse found = memberService.findUsers(auth(manager), 1, 20, null, null, null, null, null, null);

        assertThat(found.items()).hasSize(2).allSatisfy(user -> assertThat(user.spaces()).isEmpty());
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED, () -> memberService.findUser(auth(manager), other.getId()));
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> memberService.updateUser(auth(manager), other.getId(), request));
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> memberService.findSignupRequests(auth(manager), 1, 20, "pending", null));
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> memberService.approveSignupRequest(auth(manager), other.getId(), List.of()));
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> memberService.rejectSignupRequest(auth(manager), other.getId()));
    }

    @Test
    @DisplayName("답하지 않은 문의를 맡은 공간 관리자는 비활성화할 수 없고, 답한 뒤에는 된다")
    void deactivationWaitsForPendingInquiry() {
        Department department = departmentRepository.save(new Department("개발부"));
        AuthenticatedMember actor = auth(memberRepository.save(superAdmin(department)));
        Member manager = spaceManager(department, "개발");
        Member author = memberRepository.save(
                approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));
        Inquiry inquiry = inquiryRepository.save(
                Inquiry.create(author, manager, "문의 제목", "문의 내용", InquiryPriority.NORMAL));
        UserUpdateRequest deactivate = new UserUpdateRequest();
        deactivate.setAccountStatus("inactive");

        assertThatThrownBy(() -> memberService.updateUser(actor, manager.getId(), deactivate))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.errorCode()).isEqualTo(ErrorCode.INQUIRY_ASSIGNEE_HAS_PENDING);
                    // 무엇이 막는지와 어떻게 풀면 되는지를 함께 알려 준다.
                    assertThat(exception.getMessage()).contains("공간 관리자", "1건", "넘긴 뒤");
                });
        inquiry.markAnswered();
        inquiryRepository.saveAndFlush(inquiry);
        assertThat(memberService.updateUser(actor, manager.getId(), deactivate).accountStatus())
                .isEqualTo("inactive");
    }

    @Test
    @DisplayName("승인을 기다리는 자료가 있는 공간의 마지막 관리자는 비활성화할 수 없고, 다른 관리자가 있으면 된다")
    void deactivationWaitsForAnotherManager() {
        Department department = departmentRepository.save(new Department("개발부"));
        AuthenticatedMember actor = auth(memberRepository.save(superAdmin(department)));
        Member manager = spaceManager(department, "개발");
        String scopeKey = spaceMemberRepository.findAllByMemberId(manager.getId()).getFirst().scopeKey();
        long categoryId = documentCategoryRepository.save(DocumentCategory.create(scopeKey, "규정", null)).id();
        Document pending = Document.uploaded(manager.getId(), categoryId, scopeKey,
                "출장 규정.md", "wiki/" + scopeKey + "/sources/출장 규정.md", "text/markdown", 1L);
        pending.requestApproval();
        documentRepository.saveAndFlush(pending);
        UserUpdateRequest deactivate = new UserUpdateRequest();
        deactivate.setAccountStatus("inactive");

        assertThatThrownBy(() -> memberService.updateUser(actor, manager.getId(), deactivate))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.errorCode().name()).isEqualTo("SPACE_MANAGER_REQUIRED");
                    assertThat(exception.getMessage()).contains("개발", "1건");
                });
        // 실패한 요청은 실제로는 되돌려진다. 이 시험은 한 트랜잭션이라 직접 되돌린다.
        manager.updateByAdmin(null, null, null, AccountStatus.ACTIVE);
        memberRepository.saveAndFlush(manager);

        Member another = memberRepository.save(approvedMember(department, "another@ajt.com", "다른 관리자", "AJT-2026-0009"));
        spaceMemberRepository.saveAndFlush(SpaceMember.of(scopeKey, another.getId(), SpaceRole.MANAGER));
        assertThat(memberService.updateUser(actor, manager.getId(), deactivate).accountStatus()).isEqualTo("inactive");
    }

    private Member spaceManager(Department department, String spaceName) {
        String email = "manager%d@ajt.com".formatted(memberRepository.count());
        Member manager = memberRepository.save(approvedMember(department, email, "공간 관리자", email));
        String scopeKey = spaceRepository.save(WikiScope.create(spaceName)).scopeKey();
        spaceMemberRepository.saveAndFlush(SpaceMember.of(scopeKey, manager.getId(), SpaceRole.MANAGER));
        return manager;
    }

    private static AuthenticatedMember auth(Member member) {
        return new AuthenticatedMember(member.getId(), member.getEmail(), member.getRole());
    }

    private static void assertError(ErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.errorCode()).isEqualTo(code));
    }

    @Test
    @DisplayName("가입 신청 거절은 rejected inactive 상태로 바꾼다")
    void rejectSignupRequestInactivatesMember() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        Member pending = memberRepository.save(Member.signup(
                department,
                "pending@ajt.com",
                "신청자",
                passwordEncoder.encode("password123!")
        ));

        SignupRejectionResponse response = memberService.rejectSignupRequest(
                new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN),
                pending.getId()
        );

        assertThat(response.signupStatus()).isEqualTo("rejected");
        assertThat(response.accountStatus()).isEqualTo("inactive");
        assertThat(pending.getSignupStatus()).isEqualTo(SignupStatus.REJECTED);
        assertThat(pending.getAccountStatus()).isEqualTo(AccountStatus.INACTIVE);
    }

    @Test
    @DisplayName("회원 생성 시 createdAt과 updatedAt이 모두 채워지고 서로 같다")
    void memberCreationSetsCreatedAndUpdatedAtEqual() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member member = memberRepository.save(
                approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));
        memberRepository.flush(); // @PrePersist 반영

        assertThat(member.getCreatedAt()).isNotNull();
        assertThat(member.getUpdatedAt()).isNotNull();
        assertThat(member.getUpdatedAt()).isEqualTo(member.getCreatedAt());
    }

    @Test
    @DisplayName("사용자 수정 시 updatedAt이 생성 시각 이후로 갱신된다")
    void updateRefreshesUpdatedAt() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        Member employee = memberRepository.save(
                approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));
        memberRepository.flush();
        Instant createdUpdatedAt = employee.getUpdatedAt();
        AuthenticatedMember actor = new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN);
        UserUpdateRequest request = new UserUpdateRequest();
        request.setName("새이름");

        memberService.updateUser(actor, employee.getId(), request);
        memberRepository.flush(); // @PreUpdate/touch 반영

        assertThat(employee.getUpdatedAt()).isNotNull();
        assertThat(employee.getUpdatedAt()).isAfterOrEqualTo(createdUpdatedAt);
    }

    @Test
    @DisplayName("최고관리자는 사용자 단건 조회로 대상 사용자 상세를 받는다(S15P11B106-222)")
    void findUserReturnsDetail() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        Member employee = memberRepository.save(
                approvedMember(department, "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        UserResponse response = memberService.findUser(
                new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN), employee.getId());

        assertThat(response.userId()).isEqualTo(String.valueOf(employee.getId()));
        assertThat(response.email()).isEqualTo("employee@ajt.com");
        assertThat(response.department().name()).isEqualTo("개발부");
    }

    @Test
    @DisplayName("존재하지 않는 사용자 단건 조회는 404")
    void findUserNotFound() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));

        assertThatThrownBy(() -> memberService.findUser(
                new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN), Long.MAX_VALUE))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.MEMBER_NOT_FOUND);
    }

    @Test
    @DisplayName("최고관리자가 자기 자신을 사원으로 강등하려 하면 409")
    void updateUserRejectsSelfDemotion() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        AuthenticatedMember self = new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN);
        UserUpdateRequest request = new UserUpdateRequest();
        request.setRole("member");

        assertThatThrownBy(() -> memberService.updateUser(self, admin.getId(), request))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SELF_PRIVILEGE_REMOVAL_FORBIDDEN);
    }

    @Test
    @DisplayName("최고관리자가 자기 자신을 비활성화하려 하면 409")
    void updateUserRejectsSelfDeactivation() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        AuthenticatedMember self = new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN);
        UserUpdateRequest request = new UserUpdateRequest();
        request.setAccountStatus("inactive");

        assertThatThrownBy(() -> memberService.updateUser(self, admin.getId(), request))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SELF_PRIVILEGE_REMOVAL_FORBIDDEN);
    }

    @Test
    @DisplayName("최고관리자가 자기 자신의 이름 등 안전한 필드는 수정할 수 있다")
    void updateUserAllowsSelfSafeFieldEdit() {
        Department department = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(superAdmin(department));
        AuthenticatedMember self = new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN);
        UserUpdateRequest request = new UserUpdateRequest();
        request.setName("새관리자이름");

        UserResponse response = memberService.updateUser(self, admin.getId(), request);

        assertThat(response.name()).isEqualTo("새관리자이름");
        assertThat(response.role()).isEqualTo("super_admin");
        assertThat(response.accountStatus()).isEqualTo("active");
    }

    @Test
    @DisplayName("관리하는 공간이 없는 사람은 사용자를 찾을 수도 볼 수도 없다(403)")
    void memberCannotAccessUserManagement() {
        Member member = memberRepository.save(approvedMember(
                departmentRepository.save(new Department("개발부")), "employee@ajt.com", "홍길동", "AJT-2026-0001"));

        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> memberService.findUsers(auth(member), 1, 20, null, null, null, null, null, null));
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED, () -> memberService.findUser(auth(member), member.getId()));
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
