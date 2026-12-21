package com.ajt.backend.global.text;

/**
 * 바깥(AI 서버 응답, 오류 본문 등)에서 온 글을 길이가 정해진 칸에 맞춥니다.
 *
 * <p>사람이 적은 글은 잘라 넣지 않고 400 으로 알린다. 이 도구는 사람이 고칠 수 없는 글에만 쓴다 — 칸을 넘으면 저장 자체가
 * 실패해, 실패 이유조차 남지 않고 자료가 「처리 중」으로 굳는다.
 */
public final class TextLimit {

    private static final String ELLIPSIS = "…";

    private TextLimit() {
    }

    /**
     * {@code maxLength} 자를 넘으면 앞부분만 남기고 끝에 「…」를 붙여 꼭 {@code maxLength} 자로 만듭니다.
     * 넘지 않거나 {@code null} 이면 그대로 돌려준다. 이모지처럼 두 칸을 쓰는 글자는 반으로 자르지 않는다.
     */
    public static String cut(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) {
            return text;
        }
        int end = maxLength - ELLIPSIS.length();
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + ELLIPSIS;
    }
}
