package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.Properties;

/**
 * 교체 작업이 참조하는 파일과 공개 시점에 반영할 원본 메타데이터.
 *
 * @param restoredVersionNo 지난 버전으로 되돌리는 것이면 그 버전 번호. 아니면 {@code null}
 * @param merged            따로 올린 자료를 합치는 것인지. 합친 일은 합칠 때 이미 기록에 남는다
 */
record DocumentReplacement(
        String originalPath,
        String previousOriginalPath,
        String previousParsedPath,
        String fileName,
        String mimeType,
        long fileSize,
        String contentHash,
        Long uploaderId,
        Integer restoredVersionNo,
        boolean merged
) {
    static boolean isReplacement(AiJob job, long documentId) {
        return isVersionedSource(job.scopeKey(), documentId, job.workspacePath());
    }

    static boolean isVersionedSource(String scopeKey, long documentId, String path) {
        return path != null && path.startsWith("wiki/" + scopeKey + "/sources/" + documentId + "/versions/");
    }

    static DocumentReplacement read(DocumentFileStorage storage, String path) throws IOException {
        Properties properties = new Properties();
        properties.load(new StringReader(storage.readText(manifestPathOf(path))));
        return new DocumentReplacement(
                path,
                properties.getProperty("previousOriginalPath"),
                properties.getProperty("previousParsedPath"),
                properties.getProperty("fileName"),
                properties.getProperty("mimeType"),
                Long.parseLong(properties.getProperty("fileSize")),
                // 내용 값과 올린 사람은 그 값을 적기 전에 만들어진 후보에는 없다.
                properties.getProperty("contentHash"),
                properties.containsKey("uploaderId") ? Long.valueOf(properties.getProperty("uploaderId")) : null,
                properties.containsKey("restoredVersionNo")
                        ? Integer.valueOf(properties.getProperty("restoredVersionNo")) : null,
                Boolean.parseBoolean(properties.getProperty("merged"))
        );
    }

    void save(DocumentFileStorage storage) throws IOException {
        Properties properties = new Properties();
        properties.setProperty("previousOriginalPath", previousOriginalPath);
        if (previousParsedPath != null) {
            properties.setProperty("previousParsedPath", previousParsedPath);
        }
        properties.setProperty("fileName", fileName);
        properties.setProperty("mimeType", mimeType);
        properties.setProperty("fileSize", Long.toString(fileSize));
        if (contentHash != null) {
            properties.setProperty("contentHash", contentHash);
        }
        if (uploaderId != null) {
            properties.setProperty("uploaderId", Long.toString(uploaderId));
        }
        if (restoredVersionNo != null) {
            properties.setProperty("restoredVersionNo", Integer.toString(restoredVersionNo));
        }
        if (merged) {
            properties.setProperty("merged", "true");
        }
        StringWriter output = new StringWriter();
        properties.store(output, null);
        storage.writeText(manifestPathOf(originalPath), output.toString());
    }

    static String manifestPathOf(String path) {
        return path + ".properties";
    }

    static String parsedPathOf(String path) {
        return path.substring(0, path.lastIndexOf('/') + 1) + "parsed.md";
    }

    String parsedPath() {
        return parsedPathOf(originalPath);
    }
}
