package com.ajt.backend.global.time;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("회사 시간대")
class CompanyTimeTest {

    @AfterEach
    void restoreDefault() {
        CompanyTime.use(CompanyTime.DEFAULT_ZONE);
    }

    @Test
    @DisplayName("기본은 한국 시간이라 8월 3일은 8월 2일 15시(UTC)부터 8월 3일 15시 전까지다")
    void defaultDayIsKoreanDay() {
        LocalDate day = LocalDate.parse("2026-08-03");

        assertThat(CompanyTime.startOfDay(day)).isEqualTo(Instant.parse("2026-08-02T15:00:00Z"));
        assertThat(CompanyTime.endOfDayExclusive(day)).isEqualTo(Instant.parse("2026-08-03T15:00:00Z"));
    }

    @Test
    @DisplayName("설정으로 다른 시간대를 정하면 그 시간대의 하루로 읽는다")
    void configuredZoneIsUsed() {
        new CompanyTimeConfig(" Asia/Tokyo ");
        assertThat(CompanyTime.zone()).isEqualTo(ZoneId.of("Asia/Tokyo"));

        new CompanyTimeConfig("UTC");
        assertThat(CompanyTime.startOfDay(LocalDate.parse("2026-08-03")))
                .isEqualTo(Instant.parse("2026-08-03T00:00:00Z"));
    }

    @Test
    @DisplayName("없는 시간대 이름이면 서버가 뜨지 않는다")
    void rejectsUnknownZone() {
        assertThatThrownBy(() -> new CompanyTimeConfig("Seoul"))
                .isInstanceOf(DateTimeException.class);
    }
}
