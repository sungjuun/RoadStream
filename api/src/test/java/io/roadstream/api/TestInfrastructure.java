package io.roadstream.api;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/** 통합 테스트용 Redis 와 PostgreSQL. 로컬 compose 와 같은 이미지와 같은 표 생성 SQL 을 쓴다. */
@TestConfiguration(proxyBeanMethods = false)
class TestInfrastructure {

	private static final String PASSWORD = "test-only";
	private static final String INIT = "/docker-entrypoint-initdb.d/";

	/** 테스트가 마음대로 옮기는 시계. */
	static class MovableClock extends Clock {

		private volatile Instant now = Instant.EPOCH;

		void moveTo(String time) {
			now = Instant.parse(time);
		}

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			throw new UnsupportedOperationException();
		}
	}

	@Bean
	@Primary
	MovableClock testClock() {
		return new MovableClock();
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
				.withCopyFileToContainer(MountableFile.forHostPath("../infra/db/road_link.sql"), INIT + "20-road-link.sql")
				.withCopyFileToContainer(MountableFile.forHostPath("../infra/db/link_speed.sql"), INIT + "21-link-speed.sql")
				.withCopyFileToContainer(MountableFile.forHostPath("../infra/db/api_key.sql"), INIT + "22-api-key.sql")
				.withCopyFileToContainer(MountableFile.forClasspathResource("test-links.sql"), INIT + "30-test-links.sql")
				// 처음 뜰 때는 초기화용 서버가 한 번 떴다 내려가므로 두 번째 메시지까지 기다린다
				.waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\n", 2));
	}

	@Bean
	DynamicPropertyRegistrar database(GenericContainer<?> postgres) {
		return registry -> {
			registry.add("spring.datasource.url", () -> "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/postgres");
			registry.add("spring.datasource.username", () -> "postgres");
			registry.add("spring.datasource.password", () -> PASSWORD);
		};
	}
}
