package com.ajt.backend.domain.department;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ajt.backend.domain.department.dto.DepartmentNameRequest;
import com.ajt.backend.domain.department.dto.DepartmentResponse;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false",
        // 부서 개수를 직접 단언하고 '미지정' 부서를 테스트에서 직접 만들므로 시작 시 자동 생성은 끈다(S15P11B106-146).
        "ajt.default-department.enabled=false"
})
@Transactional
@DisplayName("부서 서비스")
class DepartmentServiceTest {

    private static final AuthenticatedMember SUPER_ADMIN =
            new AuthenticatedMember(1L, "superadmin@ajt.com", Role.SUPER_ADMIN);
    private static final AuthenticatedMember MEMBER = new AuthenticatedMember(2L, "member@ajt.com", Role.MEMBER);

    @Autowired private DepartmentService departmentService;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private MemberRepository memberRepository;

    @Test
    @DisplayName("목록은 이름순이고 명목상 부서('최고관리자')만 빼고 보여 준다(S15P11B106-183)")
    void findDepartmentsExcludesNominalButKeepsDefault() {
        departmentRepository.save(new Department("영업부"));
        departmentRepository.save(new Department("개발부"));
        departmentRepository.save(new Department(Department.DEFAULT_NAME));
        departmentRepository.save(new Department(Department.NOMINAL_DEPARTMENT_NAME));

        assertThat(departmentService.findDepartments().items())
                .extracting(DepartmentResponse::name)
                .containsExactly("개발부", Department.DEFAULT_NAME, "영업부");
    }

    @Test
    @DisplayName("목록은 부서마다 소속된 사람 수를 준다 — 지울 수 있는지와 같게 가입 신청 중인 사람도 센다")
    void findDepartmentsCountsMembersLikeDeleteRule() {
        Department sales = departmentRepository.save(new Department("영업부"));
        Department dev = departmentRepository.save(new Department("개발부"));
        departmentRepository.save(new Department("기획부"));
        memberRepository.save(Member.approvedMember(sales, "s1@ajt.com", "영업사원", "hash", "AJT-2026-0001"));
        memberRepository.save(Member.signup(sales, "s2@ajt.com", "신입사원", "hash"));
        memberRepository.save(Member.approvedMember(dev, "d1@ajt.com", "개발자", "hash", "AJT-2026-0002"));

        assertThat(departmentService.findDepartments().items())
                .extracting(DepartmentResponse::name, DepartmentResponse::memberCount)
                .containsExactly(tuple("개발부", 1L), tuple("기획부", 0L), tuple("영업부", 2L));
        assertError(ErrorCode.DEPARTMENT_IN_USE, () -> departmentService.deleteDepartment(SUPER_ADMIN, sales.getId()));
    }

    @Test
    @DisplayName("부서를 만들고 이름을 바꾸고 지우는 것은 최고관리자만 한다")
    void onlySuperAdminManagesDepartments() {
        Department sales = departmentRepository.save(new Department("영업부"));

        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> departmentService.createDepartment(MEMBER, new DepartmentNameRequest("새부서")));
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> departmentService.renameDepartment(MEMBER, sales.getId(), new DepartmentNameRequest("바꿈")));
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> departmentService.deleteDepartment(MEMBER, sales.getId()));

        assertThat(departmentService.createDepartment(SUPER_ADMIN, new DepartmentNameRequest(" 새부서 ")).name())
                .isEqualTo("새부서");
        assertThat(departmentService.renameDepartment(
                SUPER_ADMIN, sales.getId(), new DepartmentNameRequest("국내영업부")).name()).isEqualTo("국내영업부");
        departmentService.deleteDepartment(SUPER_ADMIN, sales.getId());
        assertThat(departmentRepository.findById(sales.getId())).isEmpty();
    }

    @Test
    @DisplayName("같은 이름의 부서는 만들거나 바꿀 수 없다")
    void rejectsDuplicateName() {
        departmentRepository.save(new Department("개발부"));
        Department other = departmentRepository.save(new Department("영업부"));

        assertError(ErrorCode.DEPARTMENT_NAME_DUPLICATED,
                () -> departmentService.createDepartment(SUPER_ADMIN, new DepartmentNameRequest("개발부")));
        assertError(ErrorCode.DEPARTMENT_NAME_DUPLICATED,
                () -> departmentService.renameDepartment(
                        SUPER_ADMIN, other.getId(), new DepartmentNameRequest("개발부")));
    }

    @Test
    @DisplayName("기본 부서('미지정')는 이름을 바꾸거나 지울 수 없다(S15P11B106-146)")
    void defaultDepartmentIsProtected() {
        Department base = departmentRepository.save(new Department(Department.DEFAULT_NAME));

        assertError(ErrorCode.DEFAULT_DEPARTMENT_PROTECTED,
                () -> departmentService.deleteDepartment(SUPER_ADMIN, base.getId()));
        assertError(ErrorCode.DEFAULT_DEPARTMENT_PROTECTED,
                () -> departmentService.renameDepartment(
                        SUPER_ADMIN, base.getId(), new DepartmentNameRequest("전사")));
        assertThat(departmentRepository.findById(base.getId()).orElseThrow().getName())
                .isEqualTo(Department.DEFAULT_NAME);
    }

    @Test
    @DisplayName("소속된 사람이 있는 부서는 지울 수 없다")
    void deleteRejectsDepartmentInUse() {
        Department sales = departmentRepository.save(new Department("영업부"));
        memberRepository.save(Member.approvedMember(sales, "e@ajt.com", "영업사원", "hash", "AJT-2026-0001"));

        assertError(ErrorCode.DEPARTMENT_IN_USE,
                () -> departmentService.deleteDepartment(SUPER_ADMIN, sales.getId()));
    }

    private static void assertError(ErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.errorCode()).isEqualTo(code));
    }
}
