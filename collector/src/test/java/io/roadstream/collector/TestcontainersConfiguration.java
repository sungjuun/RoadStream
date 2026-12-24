package io.roadstream.collector;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 테스트용 Kafka 컨테이너. @ServiceConnection 이 spring.kafka.bootstrap-servers 를 자동으로 이 컨테이너로 맞춘다.
 * compose 와 다른 모듈의 테스트가 쓰는 것과 같은 이미지다. 몇 초 빨리 뜨는 native 이미지도 있지만, 실제로 띄우는 것으로 시험한다.
 */
@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

	@Bean
	@ServiceConnection
	KafkaContainer kafkaContainer() {
		return new KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"));
	}

}
