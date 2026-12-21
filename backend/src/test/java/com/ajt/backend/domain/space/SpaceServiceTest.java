package com.ajt.backend.domain.space;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.inquiry.Inquiry;
import com.ajt.backend.domain.inquiry.InquiryPriority;
import com.ajt.backend.domain.inquiry.InquiryRepository;
import com.ajt.backend.domain.member.AccountStatus;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.schedule.model.Schedule;
import com.ajt.backend.domain.schedule.model.ScheduleVisibility;
import com.ajt.backend.domain.schedule.repository.ScheduleRepository;
import com.ajt.backend.domain.space.dto.SpaceResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.time.Instant;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Transactional
@DisplayName("공간과 구성원 관리")
class SpaceServiceTest {

    @Autowired private SpaceService spaces;
    @Autowired private WikiScopeRepository spaceRepository;
    @Autowired private SpaceMemberRepository spaceMemberRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private DocumentRepository documentRepository;
    @Autowired private DocumentCategoryRepository categoryRepository;
    @Autowired private AiJobRepository aiJobRepository;
    @Autowired private ScheduleRepository scheduleRepository;
    @Autowired private InquiryRepository inquiryRepository;
    @Autowired private ActivityLogService activityLogs;

    private Department company;
    private Member superAdmin;
    private Member manager;
    private Member member;
    private Member outsider;
    private String sales;

    @BeforeEach
    void seed() {
        company = departmentRepository.save(new Department("본사"));
        superAdmin = memberRepository.save(Member.approved(
                company, "super@ajt.com", "최고관리자", "h", "AJT-2026-9999", Role.SUPER_ADMIN));
        manager = person("manager", "김관리");
        member = person("member", "이구성");
        outsider = person("outsider", "박외부");
        spaceRepository.save(WikiScope.all());
        sales = spaces.create(auth(superAdmin), "영업").scopeKey();
        spaces.putMember(auth(superAdmin), sales, manager.getId(), SpaceRole.MANAGER);
        spaces.putMember(auth(superAdmin), sales, member.getId(), SpaceRole.MEMBER);
        // 만든 사람은 첫 관리자로 들어간다. 여기서는 들어가지 않은 최고관리자로 본다.
        spaces.removeMember(auth(superAdmin), sales, superAdmin.getId());
    }

    @Test
    @DisplayName("공간을 만들면 만든 사람이 첫 관리자가 되고 기본 카테고리가 생긴다")
    void createMakesCreatorManager() {
        SpaceResponse created = spaces.create(auth(superAdmin), " 신제품 출시 ");

        assertThat(created.name()).isEqualTo("신제품 출시");
        assertThat(created.myRole()).isEqualTo("manager");
        assertThat(created.managerCount()).isEqualTo(1);
        assertThat(categoryRepository.findAllByScopeKeyOrderByNameAsc(created.scopeKey())).isNotEmpty();
    }

    @Test
    @DisplayName("만들기·이름 바꾸기·지우기는 최고관리자만 하고, 같은 이름은 쓸 수 없다")
    void onlySuperAdminChangesSpaces() {
        for (Member other : List.of(manager, member, outsider)) {
            assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED, () -> spaces.create(auth(other), "새 공간"));
            assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED, () -> spaces.rename(auth(other), sales, "새 이름"));
            assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED, () -> spaces.delete(auth(other), sales));
        }
        String hr = spaces.create(auth(superAdmin), "인사").scopeKey();
        assertError(ErrorCode.SPACE_NAME_DUPLICATED, () -> spaces.create(auth(superAdmin), "영업"));
        assertError(ErrorCode.SPACE_NAME_DUPLICATED, () -> spaces.rename(auth(superAdmin), hr, "영업"));
        assertThat(spaces.rename(auth(superAdmin), hr, "인사 평가").name()).isEqualTo("인사 평가");
        assertThat(spaces.rename(auth(superAdmin), hr, "인사 평가").name()).isEqualTo("인사 평가");
    }

    @Test
    @DisplayName("전체 공개 공간은 이름을 바꾸거나 지우거나 사람을 넣을 수 없다")
    void allSpaceIsProtected() {
        AuthenticatedMember login = auth(superAdmin);
        assertError(ErrorCode.SPACE_PROTECTED, () -> spaces.rename(login, WikiScope.ALL_KEY, "전사"));
        assertError(ErrorCode.SPACE_PROTECTED, () -> spaces.delete(login, WikiScope.ALL_KEY));
        assertError(ErrorCode.SPACE_PROTECTED,
                () -> spaces.putMember(login, WikiScope.ALL_KEY, outsider.getId(), SpaceRole.MANAGER));
    }

    @Test
    @DisplayName("공간 목록에는 들어가 있는 공간만 보이고, 최고관리자에게는 들어가지 않은 공간도 이름과 인원이 보인다")
    void listShowsJoinedSpaces() {
        assertThat(spaces.findSpaces(auth(manager)).items())
                .extracting(SpaceResponse::name, SpaceResponse::myRole, SpaceResponse::canManage)
                .containsExactly(tuple("전체 공개", null, false), tuple("영업", "manager", true));
        assertThat(spaces.findSpaces(auth(outsider)).items()).extracting(SpaceResponse::name)
                .containsExactly("전체 공개");
        assertThat(spaces.findSpaces(auth(superAdmin)).items())
                .extracting(SpaceResponse::name, SpaceResponse::myRole, SpaceResponse::canManage,
                        SpaceResponse::memberCount, SpaceResponse::managerCount)
                .containsExactly(tuple("전체 공개", null, true, 0L, 0L), tuple("영업", null, false, 2L, 1L));
    }

    @Test
    @DisplayName("공간 관리자는 구성원을 넣고 빼지만, 관리자를 정하거나 내리지는 못한다")
    void managerAddsMembersOnly() {
        AuthenticatedMember login = auth(manager);
        assertThat(spaces.putMember(login, sales, outsider.getId(), SpaceRole.MEMBER).role()).isEqualTo("member");
        spaces.removeMember(login, sales, outsider.getId());

        assertError(ErrorCode.FORBIDDEN, () -> spaces.putMember(login, sales, member.getId(), SpaceRole.MANAGER));
        assertError(ErrorCode.FORBIDDEN, () -> spaces.putMember(login, sales, manager.getId(), SpaceRole.MEMBER));
        spaces.putMember(auth(superAdmin), sales, outsider.getId(), SpaceRole.MANAGER);
        assertError(ErrorCode.FORBIDDEN, () -> spaces.removeMember(login, sales, outsider.getId()));
        assertThat(roleOf(outsider)).isEqualTo(SpaceRole.MANAGER);
    }

    @Test
    @DisplayName("막힌 계정은 승인할 관리자로 세지 않고, 구성원 목록에 계정 상태를 적는다")
    void inactiveManagerIsNotCounted() {
        manager.updateByAdmin(null, null, null, AccountStatus.INACTIVE);
        memberRepository.saveAndFlush(manager);
        AuthenticatedMember login = auth(superAdmin);

        SpaceResponse space = spaces.findSpaces(login).items().stream()
                .filter(item -> item.scopeKey().equals(sales)).findFirst().orElseThrow();
        assertThat(space.managerCount()).isZero();
        assertThat(space.memberCount()).isEqualTo(2);
        assertThat(spaces.findMembers(login, sales).items()).extracting("name", "accountStatus")
                .containsExactly(tuple("김관리", "inactive"), tuple("이구성", "active"));
    }

    @Test
    @DisplayName("구성원은 누가 있는지 보고 스스로 나갈 수 있지만 남을 넣거나 뺄 수 없다")
    void memberOnlyLeaves() {
        AuthenticatedMember login = auth(member);
        assertThat(spaces.findMembers(login, sales).items()).extracting("name", "role")
                .containsExactly(tuple("김관리", "manager"), tuple("이구성", "member"));
        assertError(ErrorCode.FORBIDDEN, () -> spaces.putMember(login, sales, outsider.getId(), SpaceRole.MEMBER));
        assertError(ErrorCode.FORBIDDEN, () -> spaces.putMember(login, sales, member.getId(), SpaceRole.MANAGER));
        assertError(ErrorCode.FORBIDDEN, () -> spaces.removeMember(login, sales, manager.getId()));

        spaces.removeMember(login, sales, member.getId());

        assertError(ErrorCode.SPACE_NOT_FOUND, () -> spaces.findMembers(login, sales));
    }

    @Test
    @DisplayName("들어가 있지 않은 사람에게는 공간이 있다는 것도 알리지 않는다")
    void spaceIsHiddenFromOutsider() {
        AuthenticatedMember login = auth(outsider);
        assertError(ErrorCode.SPACE_NOT_FOUND, () -> spaces.findMembers(login, sales));
        assertError(ErrorCode.SPACE_NOT_FOUND,
                () -> spaces.putMember(login, sales, outsider.getId(), SpaceRole.MEMBER));
        assertError(ErrorCode.SPACE_NOT_FOUND, () -> spaces.removeMember(login, sales, member.getId()));
        assertError(ErrorCode.SPACE_NOT_FOUND, () -> spaces.findMembers(auth(superAdmin), "S없는공간"));
    }

    @Test
    @DisplayName("가입 승인 전이거나 비활성인 사람은 넣을 수 없다")
    void onlyActiveMembersJoin() {
        Member pending = memberRepository.save(Member.signup(company, "pending@ajt.com", "신청자", "h"));
        outsider.updateByAdmin(null, null, null, AccountStatus.INACTIVE);

        for (Long userId : List.of(pending.getId(), outsider.getId(), 999_999L)) {
            assertError(ErrorCode.SPACE_MEMBER_NOT_ELIGIBLE,
                    () -> spaces.putMember(auth(superAdmin), sales, userId, SpaceRole.MEMBER));
        }
        assertError(ErrorCode.SPACE_MEMBER_NOT_FOUND,
                () -> spaces.removeMember(auth(superAdmin), sales, outsider.getId()));
    }

    @Test
    @DisplayName("공간을 지우면 자료와 이 공간에만 있던 일정이 지워지고, 다른 공간에도 공개한 일정은 남는다")
    void deleteRemovesOnlyItsContent() {
        String hr = spaces.create(auth(superAdmin), "인사").scopeKey();
        long salesDocument = document(sales);
        long hrDocument = document(hr);
        long salesOnly = schedule(sales);
        long shared = schedule(sales, hr);

        spaces.delete(auth(superAdmin), sales);

        assertThat(spaceRepository.findById(sales)).isEmpty();
        assertThat(spaceMemberRepository.findAllByScopeKey(sales)).isEmpty();
        assertThat(categoryRepository.findAllByScopeKeyOrderByNameAsc(sales)).isEmpty();
        assertThat(documentRepository.findById(salesDocument)).isEmpty();
        assertThat(documentRepository.findById(hrDocument)).isPresent();
        assertThat(scheduleRepository.findById(salesOnly)).isEmpty();
        assertThat(scheduleRepository.findById(shared).orElseThrow().scopeKeys()).containsExactly(hr);
    }

    @Test
    @DisplayName("AI 가 처리 중인 공간은 지울 수 없다")
    void deleteWaitsForRunningJob() {
        long documentId = document(sales);
        aiJobRepository.saveAndFlush(AiJob.waiting(manager.getId(), sales, sales + "/jobs/1", List.of(documentId)));

        assertError(ErrorCode.WIKI_EDIT_IN_PROGRESS, () -> spaces.delete(auth(superAdmin), sales));

        assertThat(documentRepository.findById(documentId)).isPresent();
    }

    @Test
    @DisplayName("답하지 않은 문의를 맡은 사람은 마지막 관리 공간에서 내리거나 빼지 못한다")
    void managerWithPendingInquiryStays() {
        Inquiry inquiry = inquiryRepository.saveAndFlush(
                Inquiry.create(member, manager, "제목", "내용", InquiryPriority.NORMAL));
        AuthenticatedMember login = auth(superAdmin);

        assertError(ErrorCode.INQUIRY_ASSIGNEE_HAS_PENDING,
                () -> spaces.putMember(login, sales, manager.getId(), SpaceRole.MEMBER));
        // 실패한 요청은 실제로는 되돌려진다. 이 시험은 한 트랜잭션이라 직접 되돌린다.
        spaces.putMember(login, sales, manager.getId(), SpaceRole.MANAGER);
        String hr = spaces.create(login, "인사").scopeKey();
        spaces.putMember(login, hr, manager.getId(), SpaceRole.MANAGER);
        assertThatCode(() -> spaces.removeMember(login, hr, manager.getId())).doesNotThrowAnyException();

        inquiry.markAnswered();
        inquiryRepository.saveAndFlush(inquiry);
        assertThatCode(() -> spaces.removeMember(login, sales, manager.getId())).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("최고관리자가 스스로 공간에 들어가면 그 공간의 관리자도 볼 수 있는 기록이 남는다")
    void superAdminEntryIsRecorded() {
        spaces.putMember(auth(superAdmin), sales, superAdmin.getId(), SpaceRole.MEMBER);

        var latest = activityLogs.find(auth(manager), 1, 20, sales).items().getFirst();

        assertThat(latest.action()).isEqualTo("space_entered");
        assertThat(latest.actorName()).isEqualTo("최고관리자");
        assertThat(latest.spaceName()).isEqualTo("영업");
        assertThat(latest.detail()).isEqualTo("구성원");
    }

    @Test
    @DisplayName("같은 역할로 다시 보내면 바뀐 것이 없어 역할 변경 기록을 한 번만 남긴다")
    void samePutRecordsRoleChangeOnce() {
        AuthenticatedMember login = auth(superAdmin);
        spaces.putMember(login, sales, member.getId(), SpaceRole.MANAGER);
        spaces.putMember(login, sales, member.getId(), SpaceRole.MANAGER);
        spaces.putMember(auth(manager), sales, outsider.getId(), SpaceRole.MEMBER);
        spaces.putMember(auth(manager), sales, outsider.getId(), SpaceRole.MEMBER);

        assertThat(activityLogs.find(login, 1, 100, sales).items())
                .filteredOn(item -> item.action().equals("space_member_role_changed"))
                .extracting("target", "detail")
                .containsExactly(tuple("이구성 (member@ajt.com)", "공간 관리자"));
    }

    @Test
    @DisplayName("사람을 넣을 수 없는 사람에게는 넣으려던 사람이 있는지·활성인지 같은 오류로 가린다")
    void putMemberDoesNotRevealPeopleToThoseWhoCannotAdd() {
        Member pending = memberRepository.save(Member.signup(company, "pending@ajt.com", "신청자", "h"));
        Member inactive = person("inactive", "최퇴사");
        inactive.updateByAdmin(null, null, null, AccountStatus.INACTIVE);
        memberRepository.saveAndFlush(inactive);
        List<Long> targets = List.of(outsider.getId(), pending.getId(), inactive.getId(), 999_999L);

        for (Member caller : List.of(member, manager)) {
            for (SpaceRole role : SpaceRole.values()) {
                if (caller == manager && role == SpaceRole.MEMBER) {
                    continue;  // 관리자는 구성원을 넣을 수 있다. 누구를 넣을 수 있는지는 사용자 목록에서도 보인다.
                }
                List<String> answers = targets.stream()
                        .map(userId -> answerOf(() -> spaces.putMember(auth(caller), sales, userId, role)))
                        .distinct()
                        .toList();
                assertThat(answers).as("%s 이(가) %s 로 넣을 때", caller.getName(), role)
                        .singleElement().asString().startsWith("FORBIDDEN");
            }
        }
    }

    private static String answerOf(ThrowingCallable call) {
        try {
            call.call();
            return "성공";
        } catch (BusinessException exception) {
            return exception.errorCode() + ": " + exception.getMessage();
        } catch (Throwable other) {
            return other.toString();
        }
    }

    @Test
    @DisplayName("승인을 기다리는 자료가 있으면 마지막 관리자는 나가지 못한다. 들어가지 않은 최고관리자는 관리자로 세지 않는다")
    void lastManagerCannotLeaveWhileApprovalsWait() {
        pendingDocument(sales);

        assertNeedsManager(() -> spaces.removeMember(auth(manager), sales, manager.getId()));
    }

    @Test
    @DisplayName("승인을 기다리는 자료가 있으면 최고관리자도 마지막 관리자를 빼지 못한다")
    void superAdminCannotRemoveLastManager() {
        pendingDocument(sales);

        assertNeedsManager(() -> spaces.removeMember(auth(superAdmin), sales, manager.getId()));
    }

    @Test
    @DisplayName("승인을 기다리는 자료가 있으면 최고관리자도 마지막 관리자를 구성원으로 내리지 못한다")
    void superAdminCannotDemoteLastManager() {
        pendingDocument(sales);

        assertNeedsManager(() -> spaces.putMember(auth(superAdmin), sales, manager.getId(), SpaceRole.MEMBER));
    }

    @Test
    @DisplayName("막힌 관리자는 승인할 사람으로 세지 않는다")
    void inactiveManagerDoesNotKeepSpaceManaged() {
        spaces.putMember(auth(superAdmin), sales, outsider.getId(), SpaceRole.MANAGER);
        outsider.updateByAdmin(null, null, null, AccountStatus.INACTIVE);
        memberRepository.saveAndFlush(outsider);
        pendingDocument(sales);

        assertNeedsManager(() -> spaces.removeMember(auth(manager), sales, manager.getId()));
    }

    @Test
    @DisplayName("다른 활성 관리자가 있거나 승인을 기다리는 자료가 없으면 관리자도 나가고, 이미 막힌 관리자는 언제든 뺄 수 있다")
    void managerLeavesWhenNothingIsStranded() {
        spaces.putMember(auth(superAdmin), sales, outsider.getId(), SpaceRole.MANAGER);
        pendingDocument(sales);
        assertThatCode(() -> spaces.removeMember(auth(manager), sales, manager.getId())).doesNotThrowAnyException();

        outsider.updateByAdmin(null, null, null, AccountStatus.INACTIVE);
        memberRepository.saveAndFlush(outsider);
        assertThatCode(() -> spaces.removeMember(auth(superAdmin), sales, outsider.getId()))
                .as("막힌 관리자를 빼도 승인할 사람이 줄지 않는다").doesNotThrowAnyException();

        String hr = spaces.create(auth(superAdmin), "인사").scopeKey();
        spaces.putMember(auth(superAdmin), hr, manager.getId(), SpaceRole.MANAGER);
        spaces.removeMember(auth(superAdmin), hr, superAdmin.getId());
        assertThatCode(() -> spaces.removeMember(auth(manager), hr, manager.getId()))
                .as("승인을 기다리는 자료가 없는 공간").doesNotThrowAnyException();
    }

    private Member person(String id, String name) {
        return memberRepository.save(Member.approvedMember(company, id + "@ajt.com", name, "h", id));
    }

    private void pendingDocument(String scopeKey) {
        DocumentCategory category = categoryRepository.findAllByScopeKeyOrderByNameAsc(scopeKey).getFirst();
        Document document = Document.uploaded(member.getId(), category.id(), scopeKey,
                "출장 규정.md", "wiki/" + scopeKey + "/sources/출장 규정.md", "text/markdown", 1L);
        document.requestApproval();
        documentRepository.saveAndFlush(document);
    }

    private static void assertNeedsManager(ThrowingCallable lastManagerGoes) {
        assertThatThrownBy(lastManagerGoes).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.errorCode().name()).isEqualTo("SPACE_MANAGER_REQUIRED");
            assertThat(exception.getMessage()).contains("영업", "1건");
        });
    }

    private SpaceRole roleOf(Member target) {
        return spaceMemberRepository.findByScopeKeyAndMemberId(sales, target.getId()).orElseThrow().role();
    }

    private long document(String scopeKey) {
        DocumentCategory category = categoryRepository.findAllByScopeKeyOrderByNameAsc(scopeKey).getFirst();
        return documentRepository.saveAndFlush(Document.uploaded(manager.getId(), category.id(), scopeKey,
                "규정.md", "wiki/" + scopeKey + "/sources/규정.md", "text/markdown", 1L).approveOnUpload()).id();
    }

    private long schedule(String... scopeKeys) {
        Schedule schedule = Schedule.create(manager.getId(), "일정", null, null, null, ScheduleVisibility.SPACE,
                Instant.parse("2026-12-20T00:00:00Z"), Instant.parse("2026-12-20T01:00:00Z"));
        schedule.publishTo(List.of(scopeKeys));
        return scheduleRepository.saveAndFlush(schedule).id();
    }

    private static AuthenticatedMember auth(Member target) {
        return new AuthenticatedMember(target.getId(), target.getEmail(), target.getRole());
    }

    private static void assertError(ErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.errorCode()).isEqualTo(code));
    }
}
