package com.ajt.backend.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.DocumentVersionRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.storage.DocumentStorageProperties;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

@DisplayName("더는 쓰지 않는 공개 파일 정리")
class PublicationFileCleanupTest {

    private static final String REFERENCED = "wiki/ALL/pages/.versions/a1/leave.md";
    private static final String UNREFERENCED = "wiki/ALL/pages/.versions/b2/leave.md";

    @TempDir
    Path root;

    private final DocumentRepository documents = mock(DocumentRepository.class);
    private final DocumentVersionRepository versions = mock(DocumentVersionRepository.class);
    private final WikiRepository wikis = mock(WikiRepository.class);
    private final WikiScopeRepository scopes = mock(WikiScopeRepository.class);
    private final AiJobRepository jobs = mock(AiJobRepository.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private PublicationFileCleanup cleanup;

    @BeforeEach
    void setUp() throws IOException {
        given(transactionManager.getTransaction(any())).willReturn(new SimpleTransactionStatus());
        given(wikis.existsByWikiPath(REFERENCED)).willReturn(true);
        cleanup = new PublicationFileCleanup(
                new DocumentStorageProperties(root), documents, versions, wikis, scopes, jobs, transactionManager);
        write(REFERENCED);
        write(UNREFERENCED);
    }

    @Test
    @DisplayName("DB 가 가리키는 파일은 지우지 않고, 아무도 가리키지 않는 파일만 지운다")
    void deletesOnlyUnreferencedFiles() throws IOException {
        cleanup.retire(List.of(REFERENCED, UNREFERENCED));
        ageQueueEntries(Duration.ofHours(2));

        cleanup.cleanupRetiredFiles();

        assertThat(root.resolve(REFERENCED)).exists();
        assertThat(root.resolve(UNREFERENCED)).doesNotExist();
        assertThat(queueEntries()).isEmpty();
    }

    @Test
    @DisplayName("파일을 지워 비게 된 버전 폴더도 지운다")
    void deletesEmptiedVersionDirectory() throws IOException {
        cleanup.retire(List.of(REFERENCED, UNREFERENCED));
        ageQueueEntries(Duration.ofHours(2));

        cleanup.cleanupRetiredFiles();

        assertThat(root.resolve("wiki/ALL/pages/.versions/b2")).doesNotExist();
        assertThat(root.resolve("wiki/ALL/pages/.versions/a1")).isDirectory();
        assertThat(root.resolve("wiki/ALL/pages/.versions")).isDirectory();
    }

    @Test
    @DisplayName("맡긴 지 한 시간이 지나지 않은 파일은 아직 읽는 요청이 있을 수 있어 그대로 둔다")
    void keepsRecentlyRetiredFiles() throws IOException {
        cleanup.retire(List.of(UNREFERENCED));

        cleanup.cleanupRetiredFiles();

        assertThat(root.resolve(UNREFERENCED)).exists();
        assertThat(queueEntries()).hasSize(1);
    }

    @Test
    @DisplayName("같은 파일을 나중에 다시 맡겼으면 나중에 맡긴 때부터 한 시간을 기다린다")
    void waitsFromTheLatestTimeTheFileWasRetired() throws IOException {
        cleanup.retire(List.of(UNREFERENCED));
        ageQueueEntries(Duration.ofHours(2));
        cleanup.retire(List.of(UNREFERENCED));

        cleanup.cleanupRetiredFiles();

        assertThat(root.resolve(UNREFERENCED)).exists();
        assertThat(queueEntries()).hasSize(1);

        ageQueueEntries(Duration.ofHours(2));
        cleanup.cleanupRetiredFiles();

        assertThat(root.resolve(UNREFERENCED)).doesNotExist();
        assertThat(queueEntries()).isEmpty();
    }

    private void write(String storedPath) throws IOException {
        Path file = root.resolve(storedPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "본문");
    }

    private void ageQueueEntries(Duration age) throws IOException {
        for (Path entry : queueEntries()) {
            Files.setLastModifiedTime(entry, FileTime.from(Instant.now().minus(age)));
        }
    }

    private List<Path> queueEntries() throws IOException {
        Path queue = root.resolve(".retired-publications");
        if (!Files.isDirectory(queue)) {
            return List.of();
        }
        try (var entries = Files.list(queue)) {
            return entries.toList();
        }
    }
}
