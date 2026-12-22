package io.roadstream.collector.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AppConfig {

	/** 수신 시각의 기준. 테스트에서 고정 시계로 바꿔 끼울 수 있게 빈으로 둔다. */
	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}
}
