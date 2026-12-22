package com.ajt.backend.domain.inquiry.dto;

import com.ajt.backend.domain.member.Member;
import java.util.List;

/**
 * 문의를 맡길 수 있는 사람 한 명입니다.
 *
 * <p>이름과 부서만으로는 누가 무엇을 맡는지 알 수 없어, 관리하는 공간을 함께 준다. 묻는 사람이 들어가 있지
 * 않은 공간은 이름도 알리지 않는다.
 *
 * @param superAdmin    최고관리자인지. 전체 공개 공간을 관리하고 어느 문의든 맡을 수 있다
 * @param managedSpaces 관리하는 공간 가운데 묻는 사람이 볼 수 있는 것. 전체 공개 공간이 맨 앞이다
 */
public record InquiryAssigneeCandidateResponse(
        String assigneeId,
        String name,
        InquiryDepartmentResponse department,
        boolean superAdmin,
        List<InquiryManagedSpaceResponse> managedSpaces
) {
    public static InquiryAssigneeCandidateResponse of(Member member, List<InquiryManagedSpaceResponse> managedSpaces) {
        return new InquiryAssigneeCandidateResponse(
                String.valueOf(member.getId()),
                member.getName(),
                InquiryDepartmentResponse.from(member.getDepartment()),
                member.isSuperAdmin(),
                List.copyOf(managedSpaces)
        );
    }
}
