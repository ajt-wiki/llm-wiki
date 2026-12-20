package com.ajt.backend.global.file;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.web.multipart.MultipartFile;

/**
 * 올린 파일의 확장자와 형식을 맞춰 본다.
 *
 * <p>브라우저는 운영체제가 모르는 확장자(.md·.csv 등)의 형식을 비우거나 {@code application/octet-stream} 으로
 * 보낸다. 그때는 파일 앞부분이 그 확장자의 파일처럼 생겼는지 보고, 맞으면 그 확장자의 대표 형식으로 바꿔 둔다 —
 * 내려받을 때와 AI 가 읽을 때 쓰는 형식이 실제 파일과 같아야 한다.
 */
public final class UploadFileType {

    private static final String UNKNOWN = "application/octet-stream";
    private static final int SAMPLE_SIZE = 64 * 1024;
    private static final byte[] PDF_HEADER = "%PDF-".getBytes(StandardCharsets.US_ASCII);

    private UploadFileType() {
    }

    /**
     * 받을 수 있는 파일이면 형식을 그 확장자의 대표 형식으로 맞춘 파일을, 아니면 빈 값을 돌려준다.
     *
     * @param allowed 확장자(소문자)별로 받는 형식. 첫 값이 그 확장자의 대표 형식이다.
     */
    public static Optional<MultipartFile> check(MultipartFile file, Map<String, List<String>> allowed) {
        String extension = extensionOf(file.getOriginalFilename());
        List<String> types = extension == null ? List.of() : allowed.getOrDefault(extension, List.of());
        if (types.isEmpty()) {
            return Optional.empty();
        }
        String contentType = file.getContentType() == null ? "" : file.getContentType().trim().toLowerCase(Locale.ROOT);
        if (types.contains(contentType)) {
            return Optional.of(file);
        }
        if ((contentType.isEmpty() || contentType.equals(UNKNOWN)) && looksLike(extension, file)) {
            return Optional.of(new TypedFile(file, types.getFirst()));
        }
        return Optional.empty();
    }

    /** 이름의 마지막 점 뒤를 소문자로. 점으로 시작하거나 끝나면 확장자가 없다. */
    public static String extensionOf(String fileName) {
        if (fileName == null) {
            return null;
        }
        int start = fileName.lastIndexOf('.');
        if (start < 1 || start == fileName.length() - 1) {
            return null;
        }
        return fileName.substring(start + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean looksLike(String extension, MultipartFile file) {
        byte[] head;
        try (InputStream in = file.getInputStream()) {
            head = in.readNBytes(SAMPLE_SIZE);
        } catch (IOException exception) {
            return false;
        }
        return switch (extension) {
            case "pdf" -> contains(Arrays.copyOf(head, Math.min(head.length, 1024)), PDF_HEADER);
            case "docx", "xlsx" -> isZip(head);
            case "txt", "md", "csv" -> isText(head);
            default -> false;
        };
    }

    private static boolean isZip(byte[] head) {
        return head.length >= 4 && head[0] == 'P' && head[1] == 'K'
                && ((head[2] == 3 && head[3] == 4) || (head[2] == 5 && head[3] == 6) || (head[2] == 7 && head[3] == 8));
    }

    /** NUL 이 없고 제어 문자가 드물면 글이다(화면 검사와 같은 기준). */
    private static boolean isText(byte[] head) {
        int control = 0;
        for (byte value : head) {
            if (value == 0) {
                return false;
            }
            if (value >= 0 && value < 0x20 && value != '\t' && value != '\n' && value != '\f' && value != '\r') {
                control++;
            }
        }
        return head.length > 0 && control * 100 <= head.length;
    }

    private static boolean contains(byte[] bytes, byte[] signature) {
        for (int start = 0; start + signature.length <= bytes.length; start++) {
            if (Arrays.equals(bytes, start, start + signature.length, signature, 0, signature.length)) {
                return true;
            }
        }
        return false;
    }

    /** 형식만 바꿔 보여 주는 파일. 나머지는 원래 파일 그대로다. */
    private record TypedFile(MultipartFile file, String contentType) implements MultipartFile {

        @Override
        public String getName() {
            return file.getName();
        }

        @Override
        public String getOriginalFilename() {
            return file.getOriginalFilename();
        }

        @Override
        public String getContentType() {
            return contentType;
        }

        @Override
        public boolean isEmpty() {
            return file.isEmpty();
        }

        @Override
        public long getSize() {
            return file.getSize();
        }

        @Override
        public byte[] getBytes() throws IOException {
            return file.getBytes();
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return file.getInputStream();
        }

        @Override
        public void transferTo(File dest) throws IOException {
            file.transferTo(dest);
        }

        @Override
        public void transferTo(Path dest) throws IOException {
            file.transferTo(dest);
        }
    }
}
