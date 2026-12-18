package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.repository.AiJobRepository;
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
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 공개 전환 전에 경로를 읽은 요청이 끝날 시간을 준 뒤, 더 이상 쓰지 않는 파일을 정리합니다.
 *
 * <p>지운 자료와 옛 버전의 파일도 여기에 적는다. 적어 둔 파일은 DB 가 더는 가리키지 않을 때만 지우므로, 적은 일이
 * 롤백되어도 쓰던 파일은 남는다.
 */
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
    private final AiJobRepository jobs;
    private final TransactionTemplate transaction;

    PublicationFileCleanup(
            DocumentStorageProperties properties, DocumentRepository documents, DocumentVersionRepository versions,
            WikiRepository wikis,
            WikiScopeRepository scopes, AiJobRepository jobs, PlatformTransactionManager transactionManager
    ) {
        this.root = properties.rootPath().toAbsolutePath().normalize();
        this.queue = root.resolve(".retired-publications");
        this.documents = documents;
        this.versions = versions;
        this.wikis = wikis;
        this.scopes = scopes;
        this.jobs = jobs;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public void retire(Collection<String> paths) {
        try {
            retireOrFail(paths);
        } catch (UncheckedIOException exception) {
            log.warn("이전 공개 파일 정리를 예약하지 못했습니다", exception);
        }
    }

    /**
     * 행을 지우거나 바꾸는 트랜잭션이 커밋하기 전에 부릅니다. 커밋한 뒤 바로 지우지 못하거나 그 사이 서버가 꺼져도
     * 여기 적은 파일은 나중에 지워진다. 적지 못하면 예외를 던져 커밋을 막는다.
     */
    void retireOrFail(Collection<String> paths) {
        if (paths.isEmpty()) {
            return;
        }
        try {
            Files.createDirectories(queue);
            Files.write(queue.resolve(UUID.randomUUID() + ".txt"), paths);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @Scheduled(initialDelayString = "PT1H", fixedDelayString = "PT1H")
    void cleanupRetiredFiles() {
        if (!Files.isDirectory(queue)) {
            return;
        }
        Instant cutoff = Instant.now().minus(READER_GRACE);
        Map<Path, Instant> entries = new LinkedHashMap<>();
        Map<String, Instant> lastRetired = new HashMap<>();
        try (var stream = Files.newDirectoryStream(queue, "*.txt")) {
            for (Path entry : stream) {
                try {
                    Instant retiredAt = Files.getLastModifiedTime(entry).toInstant();
                    entries.put(entry, retiredAt);
                    for (String path : Files.readAllLines(entry)) {
                        lastRetired.merge(path, retiredAt, (a, b) -> a.isAfter(b) ? a : b);
                    }
                } catch (IOException exception) {
                    log.warn("이전 공개 파일 정리 목록을 읽지 못했습니다: {}", entry.getFileName(), exception);
                }
            }
        } catch (IOException exception) {
            log.warn("이전 공개 파일 정리 목록을 읽지 못했습니다", exception);
            return;
        }
        entries.forEach((entry, retiredAt) -> {
            if (!retiredAt.isBefore(cutoff)) {
                return;
            }
            try {
                for (String path : Files.readAllLines(entry)) {
                    // 같은 파일을 나중에 다시 맡겼으면(새로 만든 파일이 곧 교체된 경우) 그 목록이 한 시간을 채울 때 지운다.
                    if (lastRetired.getOrDefault(path, retiredAt).isBefore(cutoff)) {
                        deleteIfUnreferenced(path);
                    }
                }
                Files.deleteIfExists(entry);
            } catch (IOException | RuntimeException exception) {
                log.warn("이전 공개 파일 정리 실패: {}", entry.getFileName(), exception);
            }
        });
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
                    && !versions.existsWithFile(storedPath)
                    && !wikis.existsByWikiPath(storedPath)
                    && !scopes.existsByIndexPath(storedPath)
                    && !isAwaitingRetry(storedPath)) {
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

    /**
     * 실패해 다시 시도를 기다리는 교체 후보의 파일인지 봅니다. 후보는 어느 자료·버전 행에도 없고, 그 자료를 마지막으로
     * 다룬 작업만 가리킨다. 다시 시도하면 이 파일을 쓴다.
     */
    private boolean isAwaitingRetry(String storedPath) {
        // wiki/{공간}/sources/{자료}/versions/{후보}/{파일}
        String[] parts = storedPath.split("/");
        if (parts.length != 7 || !"sources".equals(parts[2]) || !"versions".equals(parts[4])) {
            return false;
        }
        long documentId;
        try {
            documentId = Long.parseLong(parts[3]);
        } catch (NumberFormatException exception) {
            return false;
        }
        String candidate = String.join("/", Arrays.copyOf(parts, 6)) + "/";
        return documents.findById(documentId)
                .filter(document -> parts[1].equals(document.scopeKey()))
                .filter(document -> !document.originalPath().startsWith(candidate))
                .flatMap(document -> LastJob.of(jobs, document.scopeKey(), documentId))
                .filter(job -> job.workspacePath() != null && job.workspacePath().startsWith(candidate))
                .isPresent();
    }
}
