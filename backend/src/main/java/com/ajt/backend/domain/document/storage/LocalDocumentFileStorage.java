package com.ajt.backend.domain.document.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.InputStreamSource;
import org.springframework.core.io.Resource;
import org.springframework.web.multipart.MultipartFile;

public class LocalDocumentFileStorage implements DocumentFileStorage {

    private final Path storageRoot;

    public LocalDocumentFileStorage(Path storageRoot) {
        this.storageRoot = storageRoot.toAbsolutePath().normalize();
    }

    @Override
    public String storeOriginal(String scopeKey, long documentId, MultipartFile file) throws IOException {
        String extension = extensionOf(file.getOriginalFilename());
        String storedPath = "wiki/" + scopeKey + "/sources/" + documentId + "/original." + extension;
        Path target = resolve(storedPath);
        Files.createDirectories(target.getParent());
        try (InputStream inputStream = file.getInputStream()) {
            Files.copy(inputStream, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return storedPath;
    }

    @Override
    public String storeReplacementOriginal(String scopeKey, long documentId, MultipartFile file) throws IOException {
        return storeReplacement(scopeKey, documentId, file, extensionOf(file.getOriginalFilename()));
    }

    @Override
    public String copyAsReplacement(String scopeKey, long documentId, String storedPath) throws IOException {
        return storeReplacement(scopeKey, documentId, load(storedPath), extensionOf(storedPath));
    }

    private String storeReplacement(String scopeKey, long documentId, InputStreamSource file, String extension)
            throws IOException {
        String path = "wiki/" + scopeKey + "/sources/" + documentId + "/versions/" + UUID.randomUUID()
                + "/original." + extension;
        Path target = resolve(path);
        Files.createDirectories(target.getParent());
        try (InputStream inputStream = file.getInputStream()) {
            Files.copy(inputStream, target);
        } catch (IOException exception) {
            Files.deleteIfExists(target);
            throw exception;
        }
        return path;
    }

    @Override
    public void writeText(String storedPath, String content) throws IOException {
        Path target = resolve(storedPath);
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), ".source-", ".tmp");
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public String storeParsedMarkdown(String scopeKey, long documentId, String parsedMarkdown) throws IOException {
        String storedPath = "wiki/" + scopeKey + "/sources/" + documentId + "/parsed.md";
        Path target = resolve(storedPath);
        Files.createDirectories(target.getParent());
        Files.writeString(target, parsedMarkdown, StandardCharsets.UTF_8);
        return storedPath;
    }

    @Override
    public String storeSynthesizedOriginal(String scopeKey, long documentId, String markdown) throws IOException {
        String storedPath = "wiki/" + scopeKey + "/sources/" + documentId + "/original.md";
        Path target = resolve(storedPath);
        Files.createDirectories(target.getParent());
        Files.writeString(target, markdown, StandardCharsets.UTF_8);
        return storedPath;
    }

    @Override
    public String readText(String storedPath) throws IOException {
        return Files.readString(resolve(storedPath), StandardCharsets.UTF_8);
    }

    @Override
    public Resource load(String storedPath) {
        return new FileSystemResource(resolve(storedPath));
    }

    @Override
    public void delete(String storedPath) throws IOException {
        Files.deleteIfExists(resolve(storedPath));
    }

    private Path resolve(String storedPath) {
        Path path = storageRoot.resolve(storedPath).normalize();
        if (!path.startsWith(storageRoot)) {
            throw new IllegalArgumentException("저장 경로가 유효하지 않습니다.");
        }
        return path;
    }

    private String extensionOf(String fileName) {
        int extensionStart = fileName.lastIndexOf('.');
        return fileName.substring(extensionStart + 1);
    }
}
