package io.roadstream.aggregator;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/** 통합 테스트용 Kafka, Redis, PostgreSQL. 로컬 compose 와 같은 이미지와 같은 표 생성 SQL 을 쓴다. */
@TestConfiguration(proxyBeanMethods = false)
class TestInfrastructure {

	private static final String PASSWORD = "test-only";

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

	@Bean
	@ServiceConnection(name = "redis")
	GenericContainer<?> redis() {
		return new GenericContainer<>(DockerImageName.parse("redis:8")).withExposedPorts(6379);
	}

	@Bean(initMethod = "start", destroyMethod = "stop")
	GenericContainer<?> postgres() {
		return new GenericContainer<>(DockerImageName.parse("postgis/postgis:16-3.5"))
				.withEnv("POSTGRES_PASSWORD", PASSWORD)
				.withExposedPorts(5432)
				.withCopyFileToContainer(MountableFile.forHostPath("../infra/db/link_speed.sql"), "/docker-entrypoint-initdb.d/20-link-speed.sql")
				// 처음 뜰 때는 초기화용 서버가 한 번 떴다 내려가므로 두 번째 메시지까지 기다린다
				.waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\n", 2));
	}

	@Bean
	DynamicPropertyRegistrar speedDatabase(GenericContainer<?> postgres) {
		return registry -> {
			registry.add("spring.datasource.url", () -> "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/postgres");
			registry.add("spring.datasource.username", () -> "postgres");
			registry.add("spring.datasource.password", () -> PASSWORD);
		};
	}
}
