package com.ajt.backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

// 회원은 member 테이블과 서명 토큰으로 확인한다. 빼지 않으면 스프링 부트가 쓰지도 않는 기본 계정(user)을 만들어 그 비밀번호를 로그에 남긴다.
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class BackendApplication {

	public static void main(String[] args) {
		SpringApplication.run(BackendApplication.class, args);
	}

}
