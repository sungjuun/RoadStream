package io.roadstream.aggregator.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.backoff.FixedBackOff;

/** 저장소에 쓰는 소비자와, 이력 표를 때맞춰 챙기는 일의 설정. 접속 정보는 application.yml 에 있다. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class StoreConfig {

	private static final long RETRY_INTERVAL_MS = 5_000;

	/** 저장소가 멈췄으면 되살아날 때까지 같은 묶음을 다시 쓴다. 몇 번 해 보고 건너뛰면 그 구간의 이력이 영영 비게 된다. */
	@Bean
	CommonErrorHandler retryUntilStored() {
		return new DefaultErrorHandler(new FixedBackOff(RETRY_INTERVAL_MS, FixedBackOff.UNLIMITED_ATTEMPTS));
	}

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}
}
