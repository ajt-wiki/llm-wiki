package com.ajt.backend.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** 로그인 쿠키 말고 다른 길로는 인증되지 않고, 서버에 세션을 만들지 않는지 확인합니다. */
@SpringBootTest(properties = {
        "ajt.local-data.enabled=false",
        // 스프링 부트가 기본 계정(user)을 만들면 쓸 비밀번호. 정하지 않으면 켤 때마다 새로 만들어 로그에 남긴다.
        "spring.security.user.password=generated-password"
})
@AutoConfigureMockMvc
@DisplayName("인증 기본 설정")
class SecurityBaselineTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ApplicationContext context;

    @Test
    @DisplayName("스프링 부트의 기본 계정을 만들지 않고 HTTP Basic 인증도 받지 않는다")
    void defaultUserCannotAuthenticate() throws Exception {
        mockMvc.perform(get("/api/v1/no-such-path").with(httpBasic("user", "generated-password")))
                .andExpect(status().isUnauthorized());
        assertThat(context.getBeansOfType(UserDetailsService.class)).isEmpty();
    }

    @Test
    @DisplayName("로그인하지 않은 요청이 와도 서버 세션을 만들지 않는다")
    void unauthenticatedRequestCreatesNoSession() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/me")).andExpect(status().isUnauthorized()).andReturn();

        assertThat(result.getRequest().getSession(false)).isNull();
    }
}
