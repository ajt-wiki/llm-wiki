package com.ajt.backend.domain.schedule.service;

import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.schedule.model.Schedule;
import com.ajt.backend.domain.schedule.model.ScheduleStatus;
import com.ajt.backend.domain.schedule.model.ScheduleVisibility;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.Collection;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 일정을 누가 보고 고치는지 판정합니다. 화면과 챗봇, AI 에이전트용 조회가 모두 이 판정을 씁니다.
 *
 * <p>개인 일정은 본인만 다룬다. 나머지는 문서와 같다 — 공개된 공간에 들어가 있으면 승인된 일정을 보고,
 * 그 공간의 관리자면 초안까지 보고 고친다. 전체 공개 일정은 최고관리자가 관리한다.
 */
@Component
public class ScheduleAccessPolicy {

    public boolean canRead(Schedule schedule, long memberId, SpaceAccess access) {
        return isAnswerSource(schedule, memberId, access) || canManage(schedule, memberId, access);
    }

    /** 여러 공간에 함께 공개한 일정은 그중 한 공간의 관리자면 고칠 수 있습니다. */
    public boolean canManage(Schedule schedule, long memberId, SpaceAccess access) {
        return switch (schedule.visibilityType()) {
            case PERSONAL -> schedule.authorId() == memberId;
            case ALL -> access.isSuperAdmin();
            case SPACE -> access.canManageAny(schedule.scopeKeys());
        };
    }

    /** 챗봇이 근거로 쓸 수 있는 일정입니다. 관리자가 물어도 승인 전 초안은 근거가 되지 않는다(FR-SCH). */
    public boolean isAnswerSource(Schedule schedule, long memberId, SpaceAccess access) {
        return schedule.status() == ScheduleStatus.APPROVED && switch (schedule.visibilityType()) {
            case PERSONAL -> schedule.authorId() == memberId;
            case ALL -> true;
            case SPACE -> access.canReadAny(schedule.scopeKeys());
        };
    }

    /**
     * 요청이 고른 공간을 확인합니다. 새로 공개할 공간은 모두 관리하는 공간이어야 합니다.
     *
     * @param current 이미 공개 중인 공간. 관리하지 않는 공간이 있어도 그대로 두는 것은 허용한다
     */
    List<String> requirePublishable(
            ScheduleVisibility visibility,
            List<String> requested,
            Collection<String> current,
            SpaceAccess access,
            ErrorCode invalidCode
    ) {
        boolean hasValues = requested != null && !requested.isEmpty();
        if (visibility != ScheduleVisibility.SPACE) {
            if (hasValues) {
                throw new BusinessException(invalidCode, "공간 공개가 아닐 때는 공간을 지정할 수 없습니다.");
            }
            if (visibility == ScheduleVisibility.ALL && !access.isSuperAdmin()) {
                throw new BusinessException(
                        ErrorCode.ADMIN_PERMISSION_REQUIRED, "전체 공개 일정은 최고관리자만 관리할 수 있습니다.");
            }
            return List.of();
        }
        if (!hasValues) {
            throw new BusinessException(invalidCode, "공간 공개 일정은 공간을 하나 이상 지정해야 합니다.");
        }
        List<String> scopeKeys = requested.stream().distinct().toList();
        if (scopeKeys.contains(WikiScope.ALL_KEY)) {
            throw new BusinessException(invalidCode, "전체 공개 일정은 공개 범위를 all로 지정해주세요.");
        }
        if (!access.canManageAll(scopeKeys.stream().filter(key -> !current.contains(key)).toList())) {
            throw new BusinessException(
                    ErrorCode.ADMIN_PERMISSION_REQUIRED, "관리하는 공간에만 일정을 공개할 수 있습니다.");
        }
        return scopeKeys;
    }
}
