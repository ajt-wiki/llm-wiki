package com.ajt.backend.global.ai.capability;

import com.ajt.backend.global.ai.config.AiApiProperties;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.error.SecurityErrorResponseWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class InternalApiKeyFilter extends OncePerRequestFilter {
    /** 주소를 풀어 읽는 규칙이 컨트롤러와 같아야 한다. 글자 그대로 견주면 /%69nternal 이 키 확인을 비켜 간다. */
    private static final RequestMatcher INTERNAL_API = PathPatternRequestMatcher.withDefaults().matcher("/internal/**");

    private final AiApiProperties properties;
    private final SecurityErrorResponseWriter responseWriter;
    public InternalApiKeyFilter(AiApiProperties properties, SecurityErrorResponseWriter responseWriter) {
        this.properties = properties;
        this.responseWriter = responseWriter;
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !INTERNAL_API.matches(request);
    }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!isInternalKey(request.getHeader("X-Internal-API-Key"))) {
            responseWriter.write(response, ErrorCode.UNAUTHORIZED, request.getRequestURI());
            return;
        }
        chain.doFilter(request, response);
    }
    /** 앞 글자가 몇 개 맞았는지가 걸린 시간으로 드러나지 않게, 토큰 서명처럼 끝까지 비교합니다. */
    private boolean isInternalKey(String given) {
        return given != null && MessageDigest.isEqual(
                properties.internalApiKey().getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8));
    }
}
