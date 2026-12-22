package com.ajt.backend.domain.question;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.question.dto.QuestionAskRequest;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.AnswerGenerationRequest;
import com.ajt.backend.global.ai.client.AnswerGenerationRequest.ConversationMessage;
import com.ajt.backend.global.ai.client.AnswerGenerationResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** 이어서 물을 때 AI 에 보내는 앞 대화가 맞는지, 대화가 길어져도 DB 를 더 읽지 않는지 확인합니다. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ajt_test_history;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"
                + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "ajt.local-data.enabled=false"
})
@DisplayName("챗봇의 앞 대화")
class QuestionConversationHistoryTest {

    @Autowired private QuestionAskService questions;
    @Autowired private QuestionAnswerTransactionService saving;
    @Autowired private MemberRepository members;
    @Autowired private DepartmentRepository departments;
    @Autowired private EntityManagerFactory entityManagerFactory;

    @MockitoBean private AiClient aiClient;

    @Test
    @DisplayName("답을 받은 최근 다섯 번의 질문과 답을 물은 순서대로 보내고, 실패한 질문은 뺀다")
    void sendsRecentAnsweredTurnsInOrder() {
        Member asker = member("history@ajt.com", "H0001");
        for (int turn = 1; turn <= 7; turn++) {
            answered(asker, "chat-1", turn);
        }
        long failed = saving.saveQuestion(asker, "chat-1", "실패한 질문").getId();
        saving.markFailed(failed, "시간 초과");
        answered(asker, "chat-other", 99);

        ask(asker, "chat-1");

        assertThat(sentHistory()).extracting(ConversationMessage::role, ConversationMessage::content)
                .containsExactly(
                        tuple("user", "질문 3"),
                        tuple("assistant", "답 3"),
                        tuple("user", "질문 4"),
                        tuple("assistant", "답 4"),
                        tuple("user", "질문 5"),
                        tuple("assistant", "답 5"),
                        tuple("user", "질문 6"),
                        tuple("assistant", "답 6"),
                        tuple("user", "질문 7"),
                        tuple("assistant", "답 7"));
    }

    @Test
    @DisplayName("대화가 길어져도 질문 한 번에 보내는 쿼리 수는 늘지 않는다")
    void queryCountDoesNotGrowWithConversation() {
        Member asker = member("history-long@ajt.com", "H0002");
        for (int turn = 1; turn <= 5; turn++) {
            answered(asker, "chat-short", turn);
        }
        for (int turn = 1; turn <= 30; turn++) {
            answered(asker, "chat-long", turn);
        }

        long shortConversation = statementsOf(() -> ask(asker, "chat-short"));
        long longConversation = statementsOf(() -> ask(asker, "chat-long"));

        assertThat(longConversation).isEqualTo(shortConversation);
    }

    private long statementsOf(Runnable request) {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        request.run();
        return statistics.getPrepareStatementCount();
    }

    private void ask(Member asker, String conversationKey) {
        given(aiClient.generateAnswer(any())).willReturn(new AnswerGenerationResponse("새 답", List.of(), "wiki"));
        questions.ask(new AuthenticatedMember(asker.getId(), asker.getEmail(), Role.MEMBER),
                new QuestionAskRequest(conversationKey, "이어서 묻기"));
    }

    private List<ConversationMessage> sentHistory() {
        ArgumentCaptor<AnswerGenerationRequest> sent = ArgumentCaptor.forClass(AnswerGenerationRequest.class);
        verify(aiClient).generateAnswer(sent.capture());
        return sent.getValue().conversationMessages();
    }

    private void answered(Member asker, String conversationKey, int turn) {
        long id = saving.saveQuestion(asker, conversationKey, "질문 " + turn).getId();
        saving.saveAnswer(id, conversationKey, new AnswerGenerationResponse("답 " + turn, List.of(), "wiki"),
                new QuestionAskService.AuthorizedSources(Map.of(), Set.of()), ids -> List.of());
    }

    private Member member(String email, String employeeNo) {
        Department department = departments.save(new Department("부서-" + employeeNo));
        return members.save(Member.approvedMember(department, email, "사원", "encoded", employeeNo));
    }
}
