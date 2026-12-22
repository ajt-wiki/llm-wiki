package com.ajt.backend.domain.question;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.question.dto.QuestionAskRequest;
import com.ajt.backend.domain.question.dto.QuestionAskResponse;
import com.ajt.backend.domain.question.dto.QuestionAskSourceResponse;
import com.ajt.backend.domain.schedule.model.Schedule;
import com.ajt.backend.domain.schedule.model.ScheduleVisibility;
import com.ajt.backend.domain.schedule.repository.ScheduleRepository;
import com.ajt.backend.domain.space.SpaceMember;
import com.ajt.backend.domain.space.SpaceMemberRepository;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.AnswerGenerationResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 챗봇 출처 권한 판정을 <b>트랜잭션 밖에서</b> 검증합니다. (S15P11B106-171)
 *
 * <p><b>이 테스트에 {@code @Transactional} 을 붙이면 안 된다.</b> 붙이면 세션이 열린 채로 남아
 * lazy 컬렉션이 그냥 채워지고, 바로 이 결함을 통과시킨다 — 실제 요청은 {@code ask()} 가
 * 트랜잭션 밖에서 도는데(AI HTTP 호출을 25초까지 품기 때문) `open-in-view: false` 라 세션이 없다.
 *
 * <p>결함: 공간 공개 일정이 출처에 끼면 공개 공간 목록을 채울 세션이 없어
 * {@code LazyInitializationException} 이 나고, AI 가 200 을 준 요청에 사용자에게 500 이 나갔다.
 */
@SpringBootTest(properties = {
        // 이 클래스만 쓰는 DB다. @Transactional 이 없어 저장이 실제로 커밋되는데, 공유 H2(ajt_test)는
        //   DB_CLOSE_DELAY=-1 로 컨텍스트 밖까지 남아 다른 테스트 픽스처의 UNIQUE 제약과 충돌한다.
        "spring.datasource.url=jdbc:h2:mem:ajt_test_171;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"
                + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.open-in-view=false",
        "ajt.local-data.enabled=false"
})
@DisplayName("챗봇 출처 권한 판정 — 트랜잭션 밖에서 부서 공개 일정을 다룬다")
class QuestionAskSourceAuthorizationIntegrationTest {

    @MockitoBean
    private AiClient aiClient;

    private final QuestionAskService questionAskService;
    private final MemberRepository memberRepository;
    private final DepartmentRepository departmentRepository;
    private final WikiScopeRepository spaceRepository;
    private final SpaceMemberRepository spaceMemberRepository;
    private final ScheduleRepository scheduleRepository;

    @Autowired
    QuestionAskSourceAuthorizationIntegrationTest(
            QuestionAskService questionAskService,
            MemberRepository memberRepository,
            DepartmentRepository departmentRepository,
            WikiScopeRepository spaceRepository,
            SpaceMemberRepository spaceMemberRepository,
            ScheduleRepository scheduleRepository
    ) {
        this.questionAskService = questionAskService;
        this.memberRepository = memberRepository;
        this.departmentRepository = departmentRepository;
        this.spaceRepository = spaceRepository;
        this.spaceMemberRepository = spaceMemberRepository;
        this.scheduleRepository = scheduleRepository;
    }

    @Test
    @DisplayName("공간 공개 일정이 출처면 200으로 돌아오고 그 일정이 출처에 남는다")
    void spaceScheduleSourceSurvivesOutsideATransaction() {
        Member asker = member("employee-171@ajt.com", "E1710");
        String space = space("개발", asker);
        Schedule sprint = spaceSchedule("스프린트 회의", space, asker.getId());
        givenAnswerFrom(sprint);

        QuestionAskResponse response = questionAskService.ask(
                employee(asker), new QuestionAskRequest(null, "스프린트 회의 언제예요?"));

        assertThat(response.answer()).isEqualTo("스프린트 회의는 8월 3일입니다.");
        assertThat(response.sources()).extracting(QuestionAskSourceResponse::title)
                .containsExactly("스프린트 회의");
    }

    @Test
    @DisplayName("그 공간에 들어가 있지 않은 사람에게는 일정이 출처에서 빠진다 — 자기가 만든 일정이어도 같다")
    void spaceScheduleIsDroppedForAnOutsider() {
        Member insider = member("insider-171@ajt.com", "E1712");
        Member outsider = member("outsider-171@ajt.com", "E1711");
        Schedule sprint = spaceSchedule("스프린트 회의", space("개발2", insider), outsider.getId());
        givenAnswerFrom(sprint);

        QuestionAskResponse response = questionAskService.ask(
                employee(outsider), new QuestionAskRequest(null, "스프린트 회의 언제예요?"));

        // 답변은 그대로 나가지만 볼 수 없는 일정은 출처로 인정하지 않는다.
        assertThat(response.sources()).isEmpty();
    }

    @Test
    @DisplayName("AI가 출처 제목을 비워 보내도 답변을 잃지 않고 일정의 실제 제목으로 채운다")
    void blankSourceTitleFallsBackToTheScheduleTitle() {
        Member asker = member("blank-title-171@ajt.com", "E1713");
        String space = space("개발3", asker);
        Schedule sprint = spaceSchedule("스프린트 회의", space, asker.getId());
        Schedule retro = spaceSchedule("회고", space, asker.getId());
        given(aiClient.generateAnswer(any())).willReturn(new AnswerGenerationResponse(
                "스프린트 회의는 8월 3일, 회고는 그 다음 날입니다.",
                List.of(
                        new AnswerGenerationResponse.Source("schedule", null, String.valueOf(sprint.id()), null),
                        new AnswerGenerationResponse.Source("schedule", null, String.valueOf(retro.id()), "  ")),
                "schedule"));

        QuestionAskResponse response = questionAskService.ask(
                employee(asker), new QuestionAskRequest(null, "이번 주 회의 언제예요?"));

        assertThat(response.answer()).isEqualTo("스프린트 회의는 8월 3일, 회고는 그 다음 날입니다.");
        assertThat(response.sources()).extracting(QuestionAskSourceResponse::title)
                .containsExactly("스프린트 회의", "회고");
    }

    @Test
    @DisplayName("AI가 모르는 질문 유형을 보내도 답변을 잃지 않고 출처로 유형을 정한다")
    void unknownQuestionTypeFallsBackToTheSources() {
        Member asker = member("odd-type-171@ajt.com", "E1714");
        Schedule sprint = spaceSchedule("스프린트 회의", space("개발4", asker), asker.getId());
        given(aiClient.generateAnswer(any())).willReturn(new AnswerGenerationResponse(
                "스프린트 회의는 8월 3일입니다.",
                List.of(new AnswerGenerationResponse.Source(
                        "schedule", null, String.valueOf(sprint.id()), "스프린트 회의")),
                "general"));

        QuestionAskResponse response = questionAskService.ask(
                employee(asker), new QuestionAskRequest(null, "스프린트 회의 언제예요?"));

        assertThat(response.answer()).isEqualTo("스프린트 회의는 8월 3일입니다.");
        assertThat(response.questionType()).isEqualTo("schedule");
    }

    private void givenAnswerFrom(Schedule schedule) {
        given(aiClient.generateAnswer(any())).willReturn(new AnswerGenerationResponse(
                "스프린트 회의는 8월 3일입니다.",
                List.of(new AnswerGenerationResponse.Source(
                        "schedule", null, String.valueOf(schedule.id()), schedule.title())),
                "schedule"));
    }

    private Member member(String email, String employeeNo) {
        Department department = departmentRepository.save(new Department("부서-" + employeeNo));
        return memberRepository.save(Member.approvedMember(department, email, "사원", "encoded", employeeNo));
    }

    private String space(String name, Member member) {
        String scopeKey = spaceRepository.save(WikiScope.create(name)).scopeKey();
        spaceMemberRepository.save(SpaceMember.of(scopeKey, member.getId(), SpaceRole.MEMBER));
        return scopeKey;
    }

    /**
     * 공간 공개 일정을 저장합니다. 저장 트랜잭션이 끝나면 공개 공간 목록은 detached 가 되고,
     * 그 상태를 읽는 것이 이 테스트의 핵심이다.
     */
    private Schedule spaceSchedule(String title, String scopeKey, long authorId) {
        Schedule schedule = Schedule.create(
                authorId, title, "스프린트 계획 논의", "개발부", "회의실",
                ScheduleVisibility.SPACE,
                Instant.parse("2026-08-03T01:00:00Z"), Instant.parse("2026-08-03T03:00:00Z"));
        schedule.publishTo(List.of(scopeKey));
        return scheduleRepository.save(schedule);
    }

    private AuthenticatedMember employee(Member member) {
        return new AuthenticatedMember(member.getId(), member.getEmail(), Role.MEMBER);
    }
}
