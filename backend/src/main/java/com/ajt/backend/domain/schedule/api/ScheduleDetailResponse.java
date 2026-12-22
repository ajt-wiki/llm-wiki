package com.ajt.backend.domain.schedule.api;

import com.ajt.backend.domain.schedule.model.Schedule;
import java.time.Instant;
import java.util.List;

/**
 * SCH 일정 상세 응답입니다. (계약: scheduleId ~ status, sourceDocument)
 * 수동/개인 일정처럼 원본문서가 없으면 sourceDocument는 null입니다.
 */
public record ScheduleDetailResponse(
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
        // 수정(S15P11B106-87): 낙관적 동시성 토큰. 수정 화면은 이 값을 그대로 수정 요청의 expectedUpdatedAt으로 보낸다.
        //   수정 성공 응답에는 증가된 최신 값이 담긴다.
        Instant updatedAt,
        SourceDocument sourceDocument
) {

    public record SourceDocument(
            String originalFileName,
            String sourceFileUrl
    ) {

        /** 일정을 찾은 파일입니다. 손으로 넣은 일정이거나 보여 주지 않을 사람이면 null 입니다(FR-SCH-009). */
        static SourceDocument of(Schedule schedule, boolean include) {
            if (!include || !schedule.hasSourceDocument()) {
                return null;
            }
            return new SourceDocument(
                    schedule.sourceOriginalFileName(),
                    "/api/v1/schedules/%d/source-file".formatted(schedule.id()));
        }
    }

    /** @param includeSourceDocument 원본 파일명과 주소를 내려줄지. 일정을 관리하는 사람에게만 준다(FR-SCH-009) */
    public static ScheduleDetailResponse from(Schedule schedule, boolean includeSourceDocument) {
        SourceDocument sourceDocument = SourceDocument.of(schedule, includeSourceDocument);

        return new ScheduleDetailResponse(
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
                sourceDocument
        );
    }
}
