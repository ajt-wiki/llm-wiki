package com.ajt.backend.domain.schedule.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.domain.schedule.model.Schedule;
import com.ajt.backend.domain.schedule.model.ScheduleStatus;
import com.ajt.backend.domain.schedule.model.ScheduleVisibility;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

@DataJpaTest
class ScheduleRepositoryTest {

    private static final Instant START = Instant.parse("2026-08-03T01:00:00Z");
    private static final Instant END = Instant.parse("2026-08-03T03:00:00Z");

    @Autowired
    private ScheduleRepository scheduleRepository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    @DisplayName("일정을 저장하면 enum·Instant·공개 공간이 그대로 재조회된다")
    void persistsAndReloadsMapping() {
        Schedule schedule = Schedule.draft(
                10L, "프로젝트 회의", "주간 진행 공유", "개발부", "3층 회의실",
                ScheduleVisibility.SPACE, START, END);
        schedule.publishTo(List.of("D3", "D1", "D2"));

        Schedule saved = scheduleRepository.saveAndFlush(schedule);
        Long id = saved.id();
        entityManager.clear();

        Schedule found = scheduleRepository.findById(id).orElseThrow();
        assertThat(found.status()).isEqualTo(ScheduleStatus.DRAFT);
        assertThat(found.visibilityType()).isEqualTo(ScheduleVisibility.SPACE);
        assertThat(found.startAt()).isEqualTo(START);
        assertThat(found.endAt()).isEqualTo(END);
        assertThat(found.scopeKeys()).containsExactly("D1", "D2", "D3");
        assertThat(found.createdAt()).isNotNull();
        assertThat(found.updatedAt()).isNotNull();
    }

    @Test
    @DisplayName("공개 공간만 바꿔도 갱신 시각이 바뀌어 동시 수정을 알아챈다")
    void changingSpacesTouchesSchedule() {
        Schedule schedule = Schedule.draft(
                10L, "프로젝트 회의", null, null, null,
                ScheduleVisibility.SPACE, START, END);
        schedule.publishTo(List.of("D1", "D2"));
        Long id = scheduleRepository.saveAndFlush(schedule).id();
        entityManager.clear();

        Schedule found = scheduleRepository.findById(id).orElseThrow();
        Instant before = found.updatedAt();
        found.publishTo(List.of("D1", "D3"));
        scheduleRepository.saveAndFlush(found);
        entityManager.clear();

        Schedule changed = scheduleRepository.findById(id).orElseThrow();
        assertThat(changed.scopeKeys()).containsExactly("D1", "D3");
        assertThat(changed.updatedAt()).isAfter(before);
    }

    @Test
    @DisplayName("공개 공간이 없으면 빈 목록으로 저장·조회된다")
    void persistsEmptySpaces() {
        Schedule schedule = Schedule.create(
                10L, "개인 일정", null, null, null,
                ScheduleVisibility.PERSONAL, START, END);

        Long id = scheduleRepository.saveAndFlush(schedule).id();
        entityManager.clear();

        Schedule found = scheduleRepository.findById(id).orElseThrow();
        assertThat(found.status()).isEqualTo(ScheduleStatus.APPROVED);
        assertThat(found.scopeKeys()).isEmpty();
    }

    @Test
    @DisplayName("draft 승인 상태 전이가 영속화된다")
    void persistsApproveTransition() {
        Schedule schedule = scheduleRepository.saveAndFlush(Schedule.draft(
                10L, "회의", null, null, null,
                ScheduleVisibility.ALL, START, END));
        schedule.approve();
        Long id = scheduleRepository.saveAndFlush(schedule).id();
        entityManager.clear();

        Schedule found = scheduleRepository.findById(id).orElseThrow();
        assertThat(found.status()).isEqualTo(ScheduleStatus.APPROVED);
    }
}
