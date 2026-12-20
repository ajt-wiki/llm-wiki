package com.ajt.backend.domain.wiki.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 검색 결과에 보여 줄 본문 한 토막을 만듭니다. 마크다운 기호를 걷어내고 찾은 말 둘레만 남긴다.
 *
 * <p>색인 청크는 마크다운 원문이다(제목 줄·강조·링크·주석 표시가 섞여 있다). 직장인이 보는 미리보기에
 * {@code **}·{@code [^1]} 같은 기호가 보이면 안 된다.
 */
final class WikiSearchSnippet {

    private static final int BEFORE = 40;
    private static final int AFTER = 110;

    private static final Pattern HEADING = Pattern.compile("^\\s{0,3}#{1,6}\\s+");
    private static final Pattern TABLE_RULE = Pattern.compile("^\\s*\\|?\\s*:?-{3,}.*$");
    private static final Pattern FOOTNOTE_DEFINITION = Pattern.compile("^\\s*\\[\\^[^\\]]+\\]:\\s*");
    private static final Pattern LINE_MARKER = Pattern.compile("^\\s*(?:>\\s*)*(?:[-*+]\\s+|\\d+[.)]\\s+)?");
    private static final Pattern IMAGE_OR_LINK = Pattern.compile("!?\\[([^\\]]*)\\]\\([^)]*\\)");
    private static final Pattern FOOTNOTE_REFERENCE = Pattern.compile("\\[\\^[^\\]]+\\]");
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern EMPHASIS = Pattern.compile("\\*\\*|__|~~|`|\\*");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private WikiSearchSnippet() {
    }

    /** 찾은 말({@code lowerWords}, 소문자) 가운데 본문에서 가장 먼저 나오는 곳 둘레. 본문이 비면 null. */
    static String around(String markdown, Collection<String> lowerWords) {
        String text = plainText(markdown);
        if (text.isEmpty()) {
            return null;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        int at = lowerWords.stream()
                .mapToInt(lower::indexOf)
                .filter(index -> index >= 0)
                .min()
                .orElse(0);
        at = Math.min(at, text.length());
        int start = Math.max(0, at - BEFORE);
        int end = Math.min(text.length(), at + AFTER);
        return (start > 0 ? "…" : "") + text.substring(start, end).strip() + (end < text.length() ? "…" : "");
    }

    static String plainText(String markdown) {
        if (markdown == null) {
            return "";
        }
        List<String> body = new ArrayList<>();
        List<String> headings = new ArrayList<>();
        for (String line : markdown.split("\\R")) {
            if (TABLE_RULE.matcher(line).matches() && line.contains("-")) {
                continue;
            }
            if (HEADING.matcher(line).find()) {
                headings.add(HEADING.matcher(line).replaceFirst(""));
                continue;
            }
            body.add(line);
        }
        // 제목 줄만 있는 토막이면 그 제목이라도 보여 준다.
        List<String> lines = body.stream().anyMatch(line -> !line.isBlank()) ? body : headings;
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            String plain = FOOTNOTE_DEFINITION.matcher(line).replaceFirst("");
            plain = LINE_MARKER.matcher(plain).replaceFirst("");
            plain = IMAGE_OR_LINK.matcher(plain).replaceAll("$1");
            plain = FOOTNOTE_REFERENCE.matcher(plain).replaceAll("");
            plain = HTML_TAG.matcher(plain).replaceAll("");
            plain = EMPHASIS.matcher(plain).replaceAll("");
            plain = plain.replace('|', ' ');
            text.append(plain).append(' ');
        }
        return SPACES.matcher(text).replaceAll(" ").strip();
    }
}
