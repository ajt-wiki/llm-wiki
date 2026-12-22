package com.ajt.backend.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import com.ajt.backend.domain.auth.dto.PasswordResetRequest;
import com.ajt.backend.domain.auth.dto.PasswordResetRequestResponse;
import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.zaxxer.hikari.HikariDataSource;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** 메일 서버가 느리거나 답하지 않아도 재설정 요청과 다른 요청이 함께 멈추지 않는지 확인합니다. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ajt_test_reset_mail;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"
                + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.mail.username=sender@example.test",
        // 메일 상태 확인은 진짜 발송기만 받는다. 여기서는 가짜 발송기를 쓴다.
        "management.health.mail.enabled=false",
        "ajt.local-data.enabled=false"
})
@Timeout(60)
@DisplayName("비밀번호 재설정 메일")
class PasswordResetMailTest {

    @Autowired private AuthService auth;
    @Autowired private MemberRepository members;
    @Autowired private DepartmentRepository departments;
    @Autowired private HikariDataSource dataSource;
    @Autowired private Environment environment;

    @MockitoBean private JavaMailSender mailSender;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final CountDownLatch mailServerAnswers = new CountDownLatch(1);

    @AfterEach
    void stop() {
        mailServerAnswers.countDown();
        threads.shutdownNow();
    }

    @Test
    @DisplayName("메일 서버가 답하지 않는 동안에도 응답은 바로 나가고 DB 연결을 쥐지 않는다")
    void slowMailServerHoldsNeitherResponseNorConnection() throws Exception {
        member("slow@ajt.com", "M0001");
        CountDownLatch sending = new CountDownLatch(1);
        doAnswer(invocation -> {
            sending.countDown();
            mailServerAnswers.await();
            return null;
        }).when(mailSender).send(any(SimpleMailMessage.class));

        Future<?> request = threads.submit(() ->
                auth.requestPasswordReset(new PasswordResetRequest("slow@ajt.com"), "203.0.113.1"));

        assertThat(sending.await(10, TimeUnit.SECONDS)).as("메일을 보내기 시작했다").isTrue();
        assertThat(dataSource.getHikariPoolMXBean().getActiveConnections()).isZero();
        assertThatCode(() -> request.get(3, TimeUnit.SECONDS)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("로그인할 수 없는 계정에는 인증번호를 보내지 않고 응답은 똑같다")
    void sendsCodeOnlyToAccountsThatCanLogIn() {
        Department department = departments.save(new Department("가입 대기 부서"));
        members.save(Member.signup(department, "pending@ajt.com", "대기", "encoded"));
        member("active@ajt.com", "M0002");

        PasswordResetRequestResponse pending =
                auth.requestPasswordReset(new PasswordResetRequest("pending@ajt.com"), "203.0.113.2");
        PasswordResetRequestResponse active =
                auth.requestPasswordReset(new PasswordResetRequest("active@ajt.com"), "203.0.113.2");

        assertThat(pending).isEqualTo(active);
        // 발송은 따로 돈다. 나중에 요청한 메일이 나갔으면 먼저 요청한 것도 나갔을 때다.
        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender, timeout(10_000)).send(sent.capture());
        assertThat(sent.getValue().getTo()).containsExactly("active@ajt.com");
    }

    @Test
    @DisplayName("메일 서버와의 연결·읽기·쓰기에 시간 제한이 있다")
    void mailTimeoutsAreConfigured() {
        // JavaMail 은 이 값이 없으면 끝없이 기다린다.
        for (String name : new String[] {"connectiontimeout", "timeout", "writetimeout"}) {
            assertThat(environment.getProperty("spring.mail.properties.mail.smtp." + name, Integer.class))
                    .as(name).isNotNull().isPositive();
        }
    }

    @Test
    @DisplayName("막힌 접속 주소의 요청은 남의 이메일 한도를 대신 쓰지 못한다")
    void blockedAddressDoesNotSpendVictimsQuota() {
        for (int i = 0; i < 5; i++) {
            auth.requestPasswordReset(new PasswordResetRequest("nobody" + i + "@ajt.com"), "203.0.113.9");
        }
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() ->
                    auth.requestPasswordReset(new PasswordResetRequest("victim@ajt.com"), "203.0.113.9"))
                    .isInstanceOfSatisfying(BusinessException.class,
                            error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS));
        }

        assertThatCode(() -> auth.requestPasswordReset(new PasswordResetRequest("victim@ajt.com"), "203.0.113.10"))
                .doesNotThrowAnyException();
    }

    private void member(String email, String employeeNo) {
        Department department = departments.save(new Department("부서-" + employeeNo));
        members.save(Member.approvedMember(department, email, "사원", "encoded", employeeNo));
    }
}
