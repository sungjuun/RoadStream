package io.roadstream.api.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AppConfig {

	/** 어느 구간이 최신인지 정하는 시계. 테스트에서 바꿔 끼울 수 있게 빈으로 둔다. */
	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}
}
