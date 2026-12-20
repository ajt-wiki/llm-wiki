package com.ajt.backend.domain.department;

import com.ajt.backend.domain.department.dto.DepartmentListResponse;
import com.ajt.backend.domain.department.dto.DepartmentNameRequest;
import com.ajt.backend.domain.department.dto.DepartmentResponse;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 부서는 누가 어디 소속인지만 나타냅니다. 자료를 볼 수 있는지는 공간이 정하므로, 부서를 만들거나 지워도
 * 문서와 위키는 그대로다.
 */
@Service
public class DepartmentService {

    private final DepartmentRepository departmentRepository;
    private final MemberRepository memberRepository;

    public DepartmentService(DepartmentRepository departmentRepository, MemberRepository memberRepository) {
        this.departmentRepository = departmentRepository;
        this.memberRepository = memberRepository;
    }

    /** 명목상 부서('최고관리자')는 실제 조직 부서가 아니므로 응답에서 제외합니다(S15P11B106-183). */
    @Transactional(readOnly = true)
    public DepartmentListResponse findDepartments() {
        List<Department> visibleDepartments = departmentRepository.findAllByOrderByNameAsc().stream()
                .filter(department -> !department.isNominal())
                .toList();
        Map<Long, Long> memberCounts = departmentRepository.countMembersByDepartment().stream()
                .collect(Collectors.toMap(
                        DepartmentRepository.MemberCount::getDepartmentId,
                        DepartmentRepository.MemberCount::getMemberCount));
        return DepartmentListResponse.from(visibleDepartments, memberCounts);
    }

    @Transactional
    public DepartmentResponse createDepartment(AuthenticatedMember loginMember, DepartmentNameRequest request) {
        requireSuperAdmin(loginMember);
        String name = normalizeName(request.name());
        if (departmentRepository.existsByName(name)) {
            throw new BusinessException(ErrorCode.DEPARTMENT_NAME_DUPLICATED);
        }
        return DepartmentResponse.from(departmentRepository.save(new Department(name)), 0L);
    }

    @Transactional
    public DepartmentResponse renameDepartment(
            AuthenticatedMember loginMember,
            Long departmentId,
            DepartmentNameRequest request
    ) {
        requireSuperAdmin(loginMember);
        Department department = findDepartment(departmentId);
        String name = normalizeName(request.name());
        // 기본 부서('미지정')는 이름을 실제로 바꾸는 요청만 거절한다(같은 이름 재전송은 허용, S15P11B106-146).
        if (department.isDefault() && !Department.DEFAULT_NAME.equals(name)) {
            throw new BusinessException(ErrorCode.DEFAULT_DEPARTMENT_PROTECTED);
        }
        if (departmentRepository.existsByNameAndIdNot(name, department.getId())) {
            throw new BusinessException(ErrorCode.DEPARTMENT_NAME_DUPLICATED);
        }
        department.changeName(name);
        return DepartmentResponse.from(department, departmentRepository.countMembers(department.getId()));
    }

    @Transactional
    public void deleteDepartment(AuthenticatedMember loginMember, Long departmentId) {
        requireSuperAdmin(loginMember);
        Department department = findDepartment(departmentId);
        if (department.isDefault()) {
            throw new BusinessException(ErrorCode.DEFAULT_DEPARTMENT_PROTECTED);
        }
        if (memberRepository.existsByDepartment_Id(department.getId())) {
            throw new BusinessException(ErrorCode.DEPARTMENT_IN_USE);
        }
        departmentRepository.delete(department);
    }

    private Department findDepartment(Long departmentId) {
        return departmentRepository.findById(departmentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEPARTMENT_RESOURCE_NOT_FOUND));
    }

    private void requireSuperAdmin(AuthenticatedMember loginMember) {
        if (loginMember == null || !loginMember.isSuperAdmin()) {
            throw new BusinessException(ErrorCode.ADMIN_PERMISSION_REQUIRED, "부서 관리는 최고관리자만 할 수 있습니다.");
        }
    }

    private String normalizeName(String name) {
        if (name == null || name.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "부서명을 입력해주세요.");
        }
        String trimmedName = name.trim();
        if (trimmedName.length() > 50) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "부서명은 50자 이하로 입력해주세요.");
        }
        return trimmedName;
    }
}
