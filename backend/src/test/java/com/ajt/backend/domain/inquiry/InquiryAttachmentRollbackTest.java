package com.ajt.backend.domain.inquiry;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.inquiry.dto.InquiryCreateRequest;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.global.auth.AuthenticatedMember;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** 문의 등록이 끝내 취소되면 이미 저장한 첨부 파일도 남지 않는지 확인합니다. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ajt_test_inquiry_files;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"
                + ";DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@DisplayName("문의 등록 취소와 첨부 파일")
class InquiryAttachmentRollbackTest {

    private static Path root;

    @Autowired private InquiryService inquiries;
    @Autowired private InquiryRepository inquiryRepository;
    @Autowired private MemberRepository members;
    @Autowired private DepartmentRepository departments;
    @Autowired private TransactionTemplate transactions;

    private Member admin;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        try {
            root = Files.createTempDirectory("ajt-inquiry-rollback-test");
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        registry.add("ajt.inquiry.storage.root-path", () -> root.toString());
    }

    @BeforeEach
    void seed() {
        admin = members.findByEmail("admin@ajt.com").orElseGet(() -> members.save(Member.approved(
                departments.save(new Department("본사")), "admin@ajt.com", "최고관리자", "x", "AJT-2026-0001",
                Role.SUPER_ADMIN)));
    }

    @Test
    @DisplayName("등록이 취소되면 저장한 첨부를 지우고, 등록되면 남긴다")
    void attachmentsFollowTheTransaction() throws IOException {
        transactions.executeWithoutResult(status -> {
            create();
            assertThat(storedFiles()).as("등록하는 중에는 저장돼 있다").isEqualTo(1);
            status.setRollbackOnly();
        });

        assertThat(inquiryRepository.count()).isZero();
        assertThat(storedFiles()).isZero();

        create();

        assertThat(inquiryRepository.count()).isEqualTo(1);
        assertThat(storedFiles()).isEqualTo(1);
    }

    private void create() {
        inquiries.create(new AuthenticatedMember(admin.getId(), admin.getEmail(), Role.SUPER_ADMIN),
                new InquiryCreateRequest(admin.getId(), "노트북 문의", "화면이 안 켜져요.", InquiryPriority.NORMAL,
                        List.of(new MockMultipartFile("attachments", "photo.png", "image/png", new byte[]{1, 2, 3}))));
    }

    private static long storedFiles() {
        try (var files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).count();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
