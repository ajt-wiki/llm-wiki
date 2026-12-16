package com.ajt.backend.domain.document.service;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 파일 이름에서 버전을 나타내는 말을 걷어 내고 남은 이름으로 같은 자료인지 짐작합니다.
 *
 * <p>정리되지 않은 폴더에는 {@code 취업규칙_최종_v2(1).hwp} 같은 이름이 흔하다. 짐작일 뿐이라 이 결과로
 * 자동으로 합치지 않고, 후보로 보여 준 뒤 사람이 고르게 한다.
 */
final class DocumentName {

    private static final Pattern EXTENSION = Pattern.compile("\\.[a-z0-9]{1,5}$");
    private static final Pattern DATE = Pattern.compile(
            "(?<!\\d)(?:(?:19|20)\\d{2}|\\d{2})\\s*[년.\\-_/ ]?\\s*(?:0?[1-9]|1[0-2])\\s*[월.\\-_/ ]?\\s*"
                    + "(?:0[1-9]|[12]\\d|3[01]|[1-9](?=일))\\s*일?(?!\\d)"
                    + "|(?<!\\d)(?:19|20)\\d{2}\\s*[년.\\-_/ ]\\s*(?:0?[1-9]|1[0-2])\\s*월?(?!\\d)"
                    + "|(?<!\\d)(?:19|20)\\d{2}\\s*(?:년도|년|학년도)?(?!\\d)");
    private static final Pattern NUMBERED_COPY = Pattern.compile("[(\\[]\\s*\\d{1,3}\\s*[)\\]]");
    private static final Pattern VERSION = Pattern.compile(
            "(?<![a-z])(?:version|ver|v|rev|r)\\s*[._-]?\\s*\\d+(?:\\.\\d+)*(?![a-z0-9])"
                    + "|(?:버전|개정)\\s*\\d+(?:\\.\\d+)*|\\d+\\s*(?:차|번째)?\\s*(?:수정|개정|버전)(?:본|안|판)?");
    private static final Pattern STATE = Pattern.compile(
            "(?:진짜|찐|완전)*\\s*최종\\s*(?:본|안|판)?|(?:수정|개정|변경|확정)\\s*(?:본|안|판)|복사본|사본|임시\\s*저장"
                    + "|(?<![a-z])(?:final|fin|copy|new|old|draft|backup|bak)(?![a-z])");
    private static final Pattern SEPARATOR = Pattern.compile("[\\s_\\-.,()\\[\\]{}~+&·]+");
    private static final double SIMILAR = 0.7;

    private DocumentName() {
    }

    /** 버전 표시를 걷어 낸 이름입니다. 남는 것이 없으면 확장자만 뗀 이름을 씁니다. */
    static String core(String fileName) {
        String name = Normalizer.normalize(fileName == null ? "" : fileName, Normalizer.Form.NFC)
                .toLowerCase(Locale.ROOT).strip();
        name = EXTENSION.matcher(name).replaceFirst("");
        String core = name;
        for (Pattern noise : new Pattern[] {DATE, NUMBERED_COPY, VERSION, STATE}) {
            core = noise.matcher(core).replaceAll(" ");
        }
        core = SEPARATOR.matcher(core).replaceAll("");
        return core.isEmpty() ? SEPARATOR.matcher(name).replaceAll("") : core;
    }

    /** 1 이면 버전 표시만 다른 이름이고, 0 이면 겹치는 글자가 없습니다. */
    static double similarity(String left, String right) {
        String a = core(left);
        String b = core(right);
        if (a.equals(b)) {
            return 1;
        }
        if (a.length() < 2 || b.length() < 2) {
            return 0;
        }
        Map<String, Integer> pairs = new HashMap<>();
        for (int i = 0; i < a.length() - 1; i++) {
            pairs.merge(a.substring(i, i + 2), 1, Integer::sum);
        }
        int shared = 0;
        for (int i = 0; i < b.length() - 1; i++) {
            String pair = b.substring(i, i + 2);
            int left1 = pairs.getOrDefault(pair, 0);
            if (left1 > 0) {
                pairs.put(pair, left1 - 1);
                shared++;
            }
        }
        // 완전히 같은 이름(1)과 구별되게 한다.
        return Math.min(0.99, 2.0 * shared / (a.length() + b.length() - 2));
    }

    static boolean isSimilar(double similarity) {
        return similarity >= SIMILAR;
    }
}
