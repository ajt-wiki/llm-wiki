package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.DocumentVersionRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.storage.DocumentStorageProperties;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.storage.RetiredWikiFiles;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 공개 전환 전에 경로를 읽은 요청이 끝날 시간을 준 뒤, 더 이상 쓰지 않는 파일을 정리합니다. */
@Component
@EnableScheduling
class PublicationFileCleanup implements RetiredWikiFiles {

    private static final Logger log = LoggerFactory.getLogger(PublicationFileCleanup.class);
    private static final Duration READER_GRACE = Duration.ofHours(1);

    private final Path root;
    private final Path queue;
    private final DocumentRepository documents;
    private final DocumentVersionRepository versions;
    private final WikiRepository wikis;
    private final WikiScopeRepository scopes;
    private final TransactionTemplate transaction;

    PublicationFileCleanup(
            DocumentStorageProperties properties, DocumentRepository documents, DocumentVersionRepository versions,
            WikiRepository wikis,
            WikiScopeRepository scopes, PlatformTransactionManager transactionManager
    ) {
        this.root = properties.rootPath().toAbsolutePath().normalize();
        this.queue = root.resolve(".retired-publications");
        this.documents = documents;
        this.versions = versions;
        this.wikis = wikis;
        this.scopes = scopes;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public void retire(Collection<String> paths) {
        if (paths.isEmpty()) {
            return;
        }
        try {
            Files.createDirectories(queue);
            Files.write(queue.resolve(UUID.randomUUID() + ".txt"), paths);
        } catch (IOException exception) {
            log.warn("이전 공개 파일 정리를 예약하지 못했습니다", exception);
        }
    }

    @Scheduled(initialDelayString = "PT1H", fixedDelayString = "PT1H")
    void cleanupRetiredFiles() {
        if (!Files.isDirectory(queue)) {
            return;
        }
        Instant cutoff = Instant.now().minus(READER_GRACE);
        try (var entries = Files.newDirectoryStream(queue, "*.txt")) {
            for (Path entry : entries) {
                try {
                    if (Files.getLastModifiedTime(entry).toInstant().isBefore(cutoff)) {
                        for (String path : Files.readAllLines(entry)) {
                            deleteIfUnreferenced(path);
                        }
                        Files.deleteIfExists(entry);
                    }
                } catch (IOException | RuntimeException exception) {
                    log.warn("이전 공개 파일 정리 실패: {}", entry.getFileName(), exception);
                }
            }
        } catch (IOException exception) {
            log.warn("이전 공개 파일 정리 목록을 읽지 못했습니다", exception);
        }
    }

    private void deleteIfUnreferenced(String storedPath) {
        String[] parts = storedPath.split("/", 3);
        Path target = root.resolve(storedPath).normalize();
        if (parts.length != 3 || !"wiki".equals(parts[0]) || !target.startsWith(root.resolve("wiki"))) {
            throw new IllegalArgumentException("정리 대상 경로가 유효하지 않습니다");
        }
        transaction.executeWithoutResult(status -> {
            scopes.findByIdForUpdate(parts[1]);
            if (!documents.existsByOriginalPathOrParsedPath(storedPath, storedPath)
                    && !versions.existsByOriginalPathOrParsedPath(storedPath, storedPath)
                    && !wikis.existsByWikiPath(storedPath)
                    && !scopes.existsByIndexPath(storedPath)) {
                try {
                    Files.deleteIfExists(target);
                    deleteEmptyVersionDirectory(target.getParent());
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            }
        });
    }

    /** 위키 반영은 새 파일마다 {@code .versions/{id}/} 폴더를 만든다. 그 폴더가 비면 함께 지운다. */
    private static void deleteEmptyVersionDirectory(Path directory) throws IOException {
        Path parent = directory.getParent();
        if (parent == null || !".versions".equals(parent.getFileName().toString())) {
            return;
        }
        try {
            Files.deleteIfExists(directory);
        } catch (DirectoryNotEmptyException stillUsed) {
            // 같은 폴더에 아직 가리키는 파일이 남아 있다.
        }
    }
}
