package io.roadstream.api.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@SecurityScheme(name = "ApiKey", type = SecuritySchemeType.APIKEY, in = SecuritySchemeIn.HEADER, paramName = "X-Api-Key") // Swagger UI 의 키 입력칸
public class AppConfig {

	/** 어느 구간이 최신인지 정하는 시계. 테스트에서 바꿔 끼울 수 있게 빈으로 둔다. */
	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}
}
