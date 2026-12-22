package com.ajt.backend.domain.document.storage;

import java.io.IOException;
import org.springframework.core.io.Resource;
import org.springframework.web.multipart.MultipartFile;

public interface DocumentFileStorage {

    String storeOriginal(String scopeKey, long documentId, MultipartFile file) throws IOException;

    String storeReplacementOriginal(String scopeKey, long documentId, MultipartFile file) throws IOException;

    /** 이미 저장된 파일을 교체 후보로 복사합니다. 원래 파일은 그대로 둔다. */
    String copyAsReplacement(String scopeKey, long documentId, String storedPath) throws IOException;

    void writeText(String storedPath, String content) throws IOException;

    String storeParsedMarkdown(String scopeKey, long documentId, String parsedMarkdown) throws IOException;

    String storeSynthesizedOriginal(String scopeKey, long documentId, String markdown) throws IOException;

    String readText(String storedPath) throws IOException;

    Resource load(String storedPath);

    void delete(String storedPath) throws IOException;
}
