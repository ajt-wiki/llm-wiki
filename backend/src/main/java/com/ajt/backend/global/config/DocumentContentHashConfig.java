package com.ajt.backend.global.config;

import com.ajt.backend.domain.document.service.DocumentContentHashBackfill;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 시작할 때 내용 값이 없는 옛 자료를 채웁니다. 채울 것이 없으면 아무 일도 하지 않는다. */
@Configuration
public class DocumentContentHashConfig {

    private static final Logger log = LoggerFactory.getLogger(DocumentContentHashConfig.class);

    @Bean
    ApplicationRunner fillDocumentContentHash(DocumentContentHashBackfill backfill) {
        return args -> {
            int filled = backfill.fillMissing();
            if (filled > 0) {
                log.info("자료 {}건의 내용 값을 채웠습니다.", filled);
            }
        };
    }
}
