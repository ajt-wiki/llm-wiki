package com.ajt.backend.global.time;

import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * 설정의 회사 시간대({@code ajt.company.time-zone})를 {@link CompanyTime}에 넣습니다.
 * 잘못된 이름이면 서버가 뜨지 않게 해 날짜가 조용히 어긋나는 일을 막습니다.
 */
@Configuration
public class CompanyTimeConfig {

    public CompanyTimeConfig(@Value("${ajt.company.time-zone:Asia/Seoul}") String timeZone) {
        CompanyTime.use(ZoneId.of(timeZone.trim()));
    }
}
