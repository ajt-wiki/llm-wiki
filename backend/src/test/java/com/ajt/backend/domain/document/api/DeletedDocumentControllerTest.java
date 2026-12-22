package com.ajt.backend.domain.document.api;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ajt.backend.domain.document.service.DeletedDocumentService;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.error.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@DisplayName("지운 자료 API")
class DeletedDocumentControllerTest {

    private final DeletedDocumentService service = Mockito.mock(DeletedDocumentService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new DeletedDocumentController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("지운 자료와 언제 완전히 지워지는지 돌려준다")
    void listsDeletedDocuments() throws Exception {
        given(service.findDeleted()).willReturn(new DeletedDocumentListResponse(List.of(
                new DeletedDocumentListResponse.Item("15", "취업규칙.md", "text/markdown", 2048L, 2, "규정",
                        "ALL", "전체 공개", new DocumentUploaderResponse("1", "김관리"),
                        Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-31T00:00:00Z")))));

        mockMvc.perform(get("/api/v1/deleted-documents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].documentId").value("15"))
                .andExpect(jsonPath("$.items[0].spaceName").value("전체 공개"))
                .andExpect(jsonPath("$.items[0].deletedBy.name").value("김관리"))
                .andExpect(jsonPath("$.items[0].purgeAt").value("2026-12-31T00:00:00Z"));
    }

    @Test
    @DisplayName("되살리면 202와 AI 가 다시 읽는 작업을 돌려준다")
    void restores() throws Exception {
        given(service.restore(15L)).willReturn(new DeletedDocumentRestoreResponse("15", "42", "waiting"));

        mockMvc.perform(post("/api/v1/deleted-documents/{documentId}/restore", 15L))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").value("42"))
                .andExpect(jsonPath("$.status").value("waiting"));
    }

    @Test
    @DisplayName("같은 파일이 그사이 올라왔으면 409 로 알린다")
    void rejectsDuplicateRestore() throws Exception {
        given(service.restore(15L)).willThrow(new BusinessException(ErrorCode.DUPLICATE_DOCUMENT, "같은 파일이 있습니다."));

        mockMvc.perform(post("/api/v1/deleted-documents/{documentId}/restore", 15L))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_DOCUMENT"));
    }

    @Test
    @DisplayName("완전히 지우면 204")
    void erases() throws Exception {
        mockMvc.perform(delete("/api/v1/deleted-documents/{documentId}", 15L))
                .andExpect(status().isNoContent());
        verify(service).erase(15L);
    }
}
