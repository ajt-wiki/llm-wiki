package com.ajt.backend.domain.schedule.api;

import com.ajt.backend.domain.schedule.model.Schedule;
import java.time.Instant;
import java.util.List;
import java.util.function.Predicate;

/**
 * SCH 일정 목록 응답입니다. (계약: items 배열, 페이지네이션 없음)
 */
public record ScheduleListResponse(List<Item> items) {

    // TODO(계약/페이로드 검토): 계약 예시에 따라 목록 아이템에 content(TEXT)를 포함한다.
    //  달력 목록에서 항목마다 본문 전체를 내리면 페이로드가 커질 수 있어, 요약 필드만 내릴지 계약과 함께 재검토 필요.
    public record Item(
            String scheduleId,
            String title,
            String content,
            String targetText,
            String location,
            String visibilityType,
            List<String> scopeKeys,
            Instant startAt,
            Instant endAt,
            String status,
            // 수정(S15P11B106-87): 낙관적 동시성 토큰. 수정 폼이 목록 아이템으로 편집을 시작하므로, 목록에도
            //   담아 수정 요청의 expectedUpdatedAt으로 그대로 실어 보낼 수 있게 한다.
            Instant updatedAt,
            // 일정을 찾은 파일. 상세와 같은 규칙으로 그 일정을 고칠 수 있는 사람에게만 준다(FR-SCH-006).
            //   승인 대기 목록이 어느 파일에서 나온 일정인지 보여 주려고 목록에도 담는다.
            ScheduleDetailResponse.SourceDocument sourceDocument
    ) {
    }

    /** @param canSeeSource 그 일정을 고칠 수 있어 찾은 파일을 보여 줄지 */
    public static ScheduleListResponse from(List<Schedule> schedules, Predicate<Schedule> canSeeSource) {
        List<Item> items = schedules.stream()
                .map(schedule -> toItem(schedule, canSeeSource.test(schedule)))
                .toList();
        return new ScheduleListResponse(items);
    }

    private static Item toItem(Schedule schedule, boolean includeSourceDocument) {
        return new Item(
                String.valueOf(schedule.id()),
                schedule.title(),
                schedule.content(),
                schedule.targetText(),
                schedule.location(),
                schedule.visibilityType().apiValue(),
                schedule.scopeKeys(),
                schedule.startAt(),
                schedule.endAt(),
                schedule.status().apiValue(),
                schedule.updatedAt(),
                ScheduleDetailResponse.SourceDocument.of(schedule, includeSourceDocument)
        );
    }
}
