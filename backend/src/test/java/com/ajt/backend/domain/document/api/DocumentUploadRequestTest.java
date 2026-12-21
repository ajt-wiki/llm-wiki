package com.ajt.backend.domain.document.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

@DisplayName("Wiki 원본문서 업로드 요청")
class DocumentUploadRequestTest {

    @Test
    @DisplayName("유효한 부서 공개 업로드 요청을 만든다")
    void createsDepartmentUploadRequest() {
        DocumentUploadRequest request = DocumentUploadRequest.of(
                List.of(file("rules.pdf", "application/pdf", 10)),
                3L,
                " D1-D2 "
        );

        assertThat(request.documentCategoryId()).isEqualTo(3L);
        assertThat(request.scopeKey()).isEqualTo("D1-D2");
        assertThat(request.files()).hasSize(1);
    }

    @Test
    @DisplayName("파일이 없으면 업로드 요청을 거부한다")
    void rejectsEmptyFiles() {
        assertThatThrownBy(() -> DocumentUploadRequest.of(List.of(), 3L, "ALL"))
                .isInstanceOf(DocumentUploadValidationException.class)
                .hasMessage("파일을 하나 이상 업로드해야 합니다.");
    }

    @Test
    @DisplayName("허용하지 않은 확장자의 파일을 거부한다")
    void rejectsUnsupportedExtension() {
        assertThatThrownBy(() -> DocumentUploadRequest.of(
                List.of(file("rules.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", 10)),
                3L,
                "ALL"
        )).isInstanceOf(DocumentUploadValidationException.class)
                .hasMessage("TXT, MD, PDF, DOCX 파일만 업로드할 수 있습니다.");
    }

    @Test
    @DisplayName("허용하지 않은 MIME 타입의 파일을 거부한다")
    void rejectsUnsupportedMimeType() {
        assertThatThrownBy(() -> DocumentUploadRequest.of(
                List.of(file("rules.pdf", "image/png", 10)),
                3L,
                "ALL"
        )).isInstanceOf(DocumentUploadValidationException.class)
                .hasMessage("TXT, MD, PDF, DOCX 파일만 업로드할 수 있습니다.");
    }

    @Test
    @DisplayName("파일 하나가 20MB를 초과하면 업로드 요청을 거부한다")
    void rejectsFileLargerThan20Mb() {
        assertThatThrownBy(() -> DocumentUploadRequest.of(
                List.of(file("rules.pdf", "application/pdf", 20 * 1024 * 1024 + 1)),
                3L,
                "ALL"
        )).isInstanceOf(DocumentUploadValidationException.class)
                .hasMessage("파일당 최대 크기는 20MB입니다.");
    }

    @Test
    @DisplayName("파일이 20개를 초과하면 업로드 요청을 거부한다")
    void rejectsMoreThan20Files() {
        List<MultipartFile> files = java.util.stream.IntStream.range(0, 21)
                .mapToObj(index -> file("rules-" + index + ".txt", "text/plain", 1))
                .toList();

        assertThatThrownBy(() -> DocumentUploadRequest.of(files, 3L, "ALL"))
                .isInstanceOf(DocumentUploadValidationException.class)
                .hasMessage("파일은 최대 20개까지 업로드할 수 있습니다.");
    }

    @Test
    @DisplayName("요청 전체 크기가 100MB를 초과하면 업로드 요청을 거부한다")
    void rejectsTotalSizeLargerThan100Mb() {
        List<MultipartFile> files = List.of(
                file("one.pdf", "application/pdf", 20 * 1024 * 1024),
                file("two.pdf", "application/pdf", 20 * 1024 * 1024),
                file("three.pdf", "application/pdf", 20 * 1024 * 1024),
                file("four.pdf", "application/pdf", 20 * 1024 * 1024),
                file("five.pdf", "application/pdf", 20 * 1024 * 1024),
                file("six.pdf", "application/pdf", 1)
        );

        assertThatThrownBy(() -> DocumentUploadRequest.of(files, 3L, "ALL"))
                .isInstanceOf(DocumentUploadValidationException.class)
                .hasMessage("요청 전체 파일 크기는 최대 100MB입니다.");
    }

    @Test
    @DisplayName("브라우저가 형식을 비우거나 octet-stream 으로 보내도, 내용이 그 확장자의 파일이면 받고 대표 형식으로 저장한다")
    void acceptsUnknownTypeWhenContentMatchesExtension() {
        DocumentUploadRequest request = DocumentUploadRequest.of(List.of(
                new MockMultipartFile("files", "연차규정.md", "application/octet-stream",
                        "# 연차\n3일 전에 신청".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("files", "휴가.txt", "", "팀장 승인".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("files", "규정.pdf", null, "%PDF-1.7\n...".getBytes(StandardCharsets.UTF_8))),
                null, null);

        assertThat(request.files()).extracting(MultipartFile::getContentType)
                .containsExactly("text/markdown", "text/plain", "application/pdf");
        assertThat(request.files()).extracting(MultipartFile::getOriginalFilename)
                .containsExactly("연차규정.md", "휴가.txt", "규정.pdf");
    }

    @Test
    @DisplayName("형식을 모르는 파일은 내용이 확장자와 다르면 거부한다")
    void rejectsUnknownTypeWhenContentDiffers() {
        assertThatThrownBy(() -> DocumentUploadRequest.of(List.of(new MockMultipartFile(
                "files", "규정.pdf", "application/octet-stream", "그냥 글".getBytes(StandardCharsets.UTF_8))), null, null))
                .isInstanceOf(DocumentUploadValidationException.class);
        assertThatThrownBy(() -> DocumentUploadRequest.of(List.of(new MockMultipartFile(
                "files", "프로그램.md", "application/octet-stream", new byte[] {0x4d, 0x5a, 0, 0, 1, 2})), null, null))
                .isInstanceOf(DocumentUploadValidationException.class);
    }

    @Test
    @DisplayName("이름이 255자를 넘는 파일은 저장할 칸에 들어가지 않아 알아듣게 거부한다")
    void rejectsTooLongFileName() {
        assertThatThrownBy(() -> DocumentUploadRequest.of(
                List.of(file("가".repeat(253) + ".md", "text/markdown", 10)), 3L, "ALL"))
                .isInstanceOf(DocumentUploadValidationException.class)
                .hasMessage("파일 이름이 너무 깁니다. 255자 이하로 줄여서 올려 주세요.");
    }

    private MultipartFile file(String name, String contentType, long size) {
        MultipartFile file = mock(MultipartFile.class);
        given(file.getOriginalFilename()).willReturn(name);
        given(file.getContentType()).willReturn(contentType);
        given(file.getSize()).willReturn(size);
        given(file.isEmpty()).willReturn(size == 0);
        return file;
    }
}
