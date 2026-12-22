package io.roadstream.collector;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 테스트용 Kafka 컨테이너. @ServiceConnection 이 spring.kafka.bootstrap-servers 를 자동으로 이 컨테이너로 맞춘다.
 * 로컬 compose 와 같은 Kafka 4.4.0 이고, 시작이 빠른 native(GraalVM) 이미지를 쓴다.
 */
@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

	@Bean
	@ServiceConnection
	KafkaContainer kafkaContainer() {
		return new KafkaContainer(DockerImageName.parse("apache/kafka-native:4.4.0"));
	}

}
