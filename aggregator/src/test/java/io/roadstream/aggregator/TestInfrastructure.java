package io.roadstream.aggregator;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/** 통합 테스트용 Kafka. 로컬 compose 와 같은 이미지를 쓴다. */
@TestConfiguration(proxyBeanMethods = false)
class TestInfrastructure {

	@Bean
	@ServiceConnection
	KafkaContainer kafka() {
		return new KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"));
	}

	/** 운영에서는 맵매칭이 만드는 토픽. */
	@Bean
	NewTopic matchedTopic() {
		return new NewTopic("gps.matched.v1", 6, (short) 1);
	}
}
