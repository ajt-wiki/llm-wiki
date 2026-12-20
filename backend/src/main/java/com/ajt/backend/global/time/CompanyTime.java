package com.ajt.backend.global.time;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;

/**
 * 회사가 쓰는 시간대입니다. 날짜만 받는 조회 조건을 이 시간대의 하루로 읽습니다.
 *
 * <p>시각은 UTC 로 저장하지만 사용자는 회사 시간으로 날짜를 말한다. 「8월 3일」을 UTC 로 자르면
 * 한국 시간 아침 9시 전의 일은 전날로 잡혀, 홈의 「이번 주 일정」과 달력 첫 칸에서 빠지고 다음 날
 * 아침 일이 대신 들어온다. 그래서 날짜를 시각으로 바꾸는 곳은 모두 여기를 거친다.
 *
 * <p>시간대는 {@code ajt.company.time-zone}(기본 {@code Asia/Seoul})으로 정하고 서버가 뜰 때 한 번
 * {@link CompanyTimeConfig}가 넣는다. JVM 기본 시간대처럼 회사 전체에 하나뿐인 값이라 정적으로 둔다.
 */
public final class CompanyTime {

    public static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Seoul");

    private static volatile ZoneId zone = DEFAULT_ZONE;

    private CompanyTime() {
    }

    public static ZoneId zone() {
        return zone;
    }

    /** 그날 0시(회사 시간)입니다. 기간 조회의 시작(포함)으로 씁니다. */
    public static Instant startOfDay(LocalDate date) {
        return date.atStartOfDay(zone).toInstant();
    }

    /** 다음 날 0시(회사 시간)입니다. 기간 조회의 끝(포함하지 않음)으로 씁니다. */
    public static Instant endOfDayExclusive(LocalDate date) {
        return date.plusDays(1).atStartOfDay(zone).toInstant();
    }

    static void use(ZoneId companyZone) {
        zone = Objects.requireNonNull(companyZone, "회사 시간대는 비울 수 없습니다.");
    }
}
