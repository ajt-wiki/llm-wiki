package com.ajt.backend.global.auth;

import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.error.SecurityErrorResponseWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 요청 쿠키의 AJT_ACCESS_TOKEN을 확인해 현재 로그인 사용자를 Spring Security에 등록합니다.
 * 프론트는 토큰을 직접 저장하지 않고, 브라우저가 쿠키를 자동으로 보내는 방식으로 인증합니다.
 */
@Component
public class AccessTokenAuthenticationFilter extends OncePerRequestFilter {

    /**
     * 사람이 누르지 않았는데 화면이 저절로 다시 묻는 요청(메뉴 숫자·알림·AI 작업 진행 확인)에 붙는 표시입니다.
     * 이런 요청은 인증만 하고 쿠키 수명을 늘리지 않는다.
     */
    public static final String BACKGROUND_HEADER = "X-AJT-Background";

    private static final Logger log = LoggerFactory.getLogger(AccessTokenAuthenticationFilter.class);

    private final AccessTokenService accessTokenService;
    private final AuthCookieService authCookieService;
    private final SecurityErrorResponseWriter responseWriter;
    private final MemberRepository memberRepository;

    public AccessTokenAuthenticationFilter(
            AccessTokenService accessTokenService,
            AuthCookieService authCookieService,
            SecurityErrorResponseWriter responseWriter,
            MemberRepository memberRepository
    ) {
        this.accessTokenService = accessTokenService;
        this.authCookieService = authCookieService;
        this.responseWriter = responseWriter;
        this.memberRepository = memberRepository;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        var accessToken = authCookieService.readAccessToken(request);
        if (accessToken.isEmpty()) {
            filterChain.doFilter(request, response);
            return;
        }

        try {
            authenticate(accessToken.get(), request, response);
        } catch (RuntimeException exception) {
            // DB 를 읽지 못한 것 등이다. 로그인이 풀린 것처럼 알리면 화면이 모두를 로그아웃시키고 원인도 남지 않는다.
            log.error("로그인 상태를 확인하지 못했습니다: {}", request.getRequestURI(), exception);
            SecurityContextHolder.clearContext();
            responseWriter.write(response, ErrorCode.INTERNAL_SERVER_ERROR, request.getRequestURI());
            return;
        }

        // 수정: doFilter를 try 밖으로 이동. 인증 이후(컨트롤러 등)에서 난 예외가 토큰 오류(401)로
        //       오인되거나 응답이 이중 기록되는 문제를 막기 위함.
        filterChain.doFilter(request, response);
    }

    /**
     * 쿠키가 통하면 로그인 사용자를 등록합니다. 통하지 않으면 쿠키가 없는 것과 같이 두고, 로그인이 필요한 주소는 뒤에서
     * 401 로 막힌다.
     *
     * <p>통하지 않는 쿠키를 여기서 바로 401 로 끊으면 로그인 요청까지 막힌다. 다른 기기에서 비밀번호를 바꾼 사람은 쿠키가
     * 저절로 사라질 때까지 새 비밀번호로도 로그인하지 못한다. 쿠키를 지우라고 알리지도 않는다. 비밀번호를 바꾼 직후 끝난
     * 옛 요청의 응답이 방금 받은 새 쿠키를 지울 수 있다.
     */
    private void authenticate(String accessToken, HttpServletRequest request, HttpServletResponse response) {
        AccessTokenData tokenData;
        try {
            tokenData = accessTokenService.parse(accessToken);
        } catch (IllegalArgumentException invalidToken) {
            return;
        }
        // 수정(S15P11B106-198): 발급된 토큰이라도 매 요청마다 최신 계정 상태를 DB에서 확인한다.
        //   로그인 후 관리자가 계정을 비활성화(INACTIVE)·미승인/거부(PENDING/REJECTED) 처리했거나 회원이
        //   삭제된 경우, 남아 있는 쿠키만으로는 접근하지 못하도록 인증 실패로 처리한다.
        // 비밀번호를 바꾸거나 새로 정하기 전에 받은 쿠키도 받지 않는다. 그렇지 않으면 새어 나간 쿠키가
        //   비밀번호를 바꾼 뒤에도 활동할 때마다 갱신되며 계속 통한다.
        Member member = memberRepository.findById(tokenData.memberId())
                .filter(Member::isLoginAllowed)
                .filter(found -> found.getCredentialVersion() == tokenData.credentialVersion())
                .orElse(null);
        if (member == null) {
            return;
        }
        // 수정(S15P11B106-198): 인증 객체와 권한(GrantedAuthority)을 토큰이 아니라 DB의 최신 회원 기준으로 만든다.
        //   로그인 후 최고관리자가 역할을 잃으면, 기존 토큰에 super_admin이 남아 있어도 다음 요청부터
        //   DB의 현재 role로 처리돼 최고관리자 전용 API가 막힌다.
        AuthenticatedMember principal = new AuthenticatedMember(
                member.getId(),
                member.getEmail(),
                member.getRole()
        );
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                principal,
                null,
                List.of(new SimpleGrantedAuthority("ROLE_" + member.getRole().name()))
        ));
        // 수정(S15P11B106-206): 활동이 있으면 세션을 이어 준다. 남은 수명이 절반 아래면 쿠키를
        //   새로 내린다. 예전에는 발급 시점 기준 고정 수명이라 계속 쓰고 있어도 그 시간이 지나면
        //   끊겼다 — FR-USR-005는 「활동이 없는」 세션을 만료하라고 요구한다.
        //   refreshToken을 만들지 않는다(FR-USR-002 금지). 같은 accessToken 쿠키를 다시 내린다.
        // 화면이 저절로 다시 묻는 요청은 활동이 아니다. 이것으로 늘려 주면 켜 두기만 한 창이 영영 로그아웃되지
        //   않고, 비밀번호를 바꾼 직후 끝난 옛 요청이 옛 번호의 쿠키를 다시 내려 새 쿠키를 덮을 수도 있다.
        if (!isBackground(request) && accessTokenService.shouldRenew(tokenData)) {
            response.addHeader(
                    HttpHeaders.SET_COOKIE,
                    authCookieService.createAccessTokenCookie(
                            accessTokenService.createAccessToken(member)).toString());
        }
    }

    private static boolean isBackground(HttpServletRequest request) {
        String marker = request.getHeader(BACKGROUND_HEADER);
        return marker != null && !marker.isBlank();
    }
}
