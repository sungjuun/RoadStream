package io.roadstream.matcher;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/** 통합 테스트용 Kafka 와 PostGIS. 로컬 compose 와 같은 이미지와 같은 적재 SQL 을 쓴다. */
@TestConfiguration(proxyBeanMethods = false)
class TestInfrastructure {

	private static final String PASSWORD = "test-only";

	@Bean
	@ServiceConnection
	KafkaContainer kafka() {
		return new KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"));
	}

	/** 운영에서는 수집기가 만드는 토픽. */
	@Bean
	NewTopic rawTopic() {
		return new NewTopic("gps.raw.v1", 6, (short) 1);
	}

	@Bean(initMethod = "start", destroyMethod = "stop")
	PostgisContainer postgis() {
		return new PostgisContainer();
	}

	@Bean
	DynamicPropertyRegistrar networkDatabase(PostgisContainer postgis) {
		return registry -> {
			registry.add("roadstream.matcher.network.url", postgis::url);
			registry.add("roadstream.matcher.network.username", () -> "postgres");
			registry.add("roadstream.matcher.network.password", () -> PASSWORD);
		};
	}

	static final class PostgisContainer extends GenericContainer<PostgisContainer> {

		PostgisContainer() {
			super(DockerImageName.parse("postgis/postgis:16-3.5"));
			withEnv("POSTGRES_PASSWORD", PASSWORD);
			withExposedPorts(5432);
			withCopyFileToContainer(MountableFile.forHostPath("../infra/db"), "/sql");
			withCopyToContainer(Transferable.of(sampleLinks()), "/network/links.geojson");
			// 처음 뜰 때는 초기화용 서버가 한 번 떴다 내려가므로 두 번째 메시지까지 기다린다
			waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\n", 2));
		}

		@Override
		public void start() {
			super.start();
			try {
				ExecResult result = execInContainer("sh", "-c", "NETWORK_FILE=/network/links.geojson "
						+ "psql -U postgres -v ON_ERROR_STOP=1 -f /sql/road_link.sql -f /sql/load_road_link.sql");
				if (result.getExitCode() != 0) {
					throw new IllegalStateException("도로망 적재 실패: " + result.getStderr());
				}
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(e);
			}
		}

		String url() {
			return "jdbc:postgresql://" + getHost() + ":" + getMappedPort(5432) + "/postgres";
		}

		private static byte[] sampleLinks() {
			try (InputStream in = new GZIPInputStream(Files.newInputStream(Path.of("src/test/resources/sample/links.geojson.gz")))) {
				return in.readAllBytes();
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
	}
}
