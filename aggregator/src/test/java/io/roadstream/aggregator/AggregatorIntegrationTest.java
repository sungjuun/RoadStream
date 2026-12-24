package io.roadstream.aggregator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.StreamsBuilderFactoryBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.roadstream.aggregator.eval.MatchedPoint;
import io.roadstream.aggregator.speed.LinkWindow;
import io.roadstream.aggregator.store.LatestSpeedStore;
import io.roadstream.aggregator.store.SpeedHistoryStore;
import io.roadstream.aggregator.stream.LinkSpeed;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 진짜 Kafka, Redis, PostgreSQL 을 띄워 끝까지 확인한다. Docker 가 필요하다.
 * 앞 구간에서 빌려 오면 구간끼리 얽혀 재시작이 더 까다로우므로, 차의 10%만 GPS 를 보내는 것으로 둔다.
 */
@Import(TestInfrastructure.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "PROBE_SHARE=" + AggregatorIntegrationTest.PROBE_SHARE)
class AggregatorIntegrationTest {

	static final double PROBE_SHARE = 0.1;

	/** 15분 전쯤에 시작한 5분 구간. 끝난 지 1분이 넘어, 점을 더하는 대로 5초마다 공개된다. */
	static final long RECENT = LinkWindow.at("", System.currentTimeMillis() - Duration.ofMinutes(15).toMillis()).startMs();

	@Autowired
	KafkaContainer kafka;

	@Autowired
	GenericContainer<?> postgres;

	@Autowired
	StreamsBuilderFactoryBean streams;

	@Autowired
	LatestSpeedStore latest;

	@Autowired
	SpeedHistoryStore history;

	@Autowired
	StringRedisTemplate redis;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	MeterRegistry metrics;

	@Value("${local.server.port}")
	int port;

	@Test
	void restartInTheMiddleChangesNothing() throws Exception {
		List<MatchedPoint> points = moveToRecentPast(SampleData.POINTS);
		Map<LinkWindow, String> expected = SampleData.expected(points, PROBE_SHARE);

		send(points.subList(0, points.size() / 2));
		await().atMost(Duration.ofSeconds(60)).until(() -> !inPostgres().isEmpty()); // 더하는 중에 첫 값이 나왔다
		streams.stop(); // 메모리에 있던 합계가 모두 사라진다
		send(points.subList(points.size() / 2, points.size()));
		streams.start(); // 백업 토픽에서 합계를 되살려 이어 더한다

		// 점 수까지 같으므로 빠지거나 두 번 더한 점이 없다
		await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
			assertThat(inPostgres()).isEqualTo(expected);
			assertThat(inRedis()).isEqualTo(expected);
		});
		assertThat(get("/actuator/health/readiness")).contains("\"stream\"").contains("RUNNING");
		assertThat(get("/actuator/prometheus")).contains("roadstream_aggregate_points_total", "roadstream_aggregate_too_late_total",
				"roadstream_aggregate_published_total{correction=\"true\"}", "roadstream_aggregate_publish_delay_ms", "roadstream_aggregate_windows",
				"spring_kafka_listener_seconds_count{"); // 저장소에 쓴 횟수와 실패한 횟수는 Spring 이 이미 센다
	}

	@Test
	void historyKeepsTheMostCompleteValue() {
		history.write(List.of(speed("TEST-A", RECENT, 40, 10)));
		history.write(List.of(speed("TEST-A", RECENT, 35, 12), speed("TEST-A", RECENT, 34, 13))); // 늦은 점으로 두 번 고쳐졌다
		history.write(List.of(speed("TEST-A", RECENT, 31, 13))); // 앞 구간이 바뀌어 다시 냈다. 점 수는 그대로다
		history.write(List.of(speed("TEST-A", RECENT, 40, 10))); // 토픽을 처음부터 다시 읽었다

		assertThat(jdbc.queryForList("SELECT speed_kmh, point_count, window_start FROM link_speed_5m WHERE link_id = 'TEST-A'")).singleElement()
				.satisfies(row -> {
					assertThat(row).containsEntry("speed_kmh", 31.0).containsEntry("point_count", 13);
					assertThat(((java.sql.Timestamp) row.get("window_start")).getTime()).isEqualTo(RECENT);
				});
	}

	@Test
	void latestValuesDisappearAnHourAfterTheirWindow() {
		long old = RECENT - Duration.ofHours(1).toMillis();
		latest.write(List.of(speed("TEST-B", RECENT, 50, 5), speed("TEST-B", old, 20, 5)));

		assertThat(redis.hasKey("speed:5m:" + old)).isFalse(); // 밀린 값을 뒤늦게 썼지만 이미 볼 일이 없는 구간이다
		long left = RECENT + LinkWindow.SIZE_MS + Duration.ofHours(1).toMillis() - System.currentTimeMillis();
		assertThat(redis.getExpire("speed:5m:" + RECENT)).isCloseTo(left / 1000, within(2L));
	}

	@Test
	void postgresOutageLeavesNoHoleAndDoesNotStopRedis() throws Exception {
		var docker = postgres.getDockerClient();
		docker.pauseContainerCmd(postgres.getContainerId()).exec(); // 응답 없이 멈춘다
		try {
			publish(speed("TEST-C", RECENT, 44, 7));
			await().atMost(Duration.ofSeconds(20)).until(() -> redis.opsForHash().hasKey("speed:5m:" + RECENT, "TEST-C"));
			await().atMost(Duration.ofSeconds(30)).until(() -> failedWrites() > 0); // 응답을 10초 기다린 뒤 실패로 본다
		} finally {
			docker.unpauseContainerCmd(postgres.getContainerId()).exec();
		}
		await().atMost(Duration.ofSeconds(60)).until(() -> jdbc.queryForObject(
				"SELECT count(*) FROM link_speed_5m WHERE link_id = 'TEST-C'", Integer.class) == 1);
	}

	@Test
	void unusableMessagesDoNotBlockTheOnesBehind() {
		String withoutLink = new JsonMapper().writeValueAsString(speed("TEST-D", RECENT, 1, 1)).replace("\"TEST-D\"", "null");
		produce(Stream.of("{ 깨진 메시지", null, "{}", withoutLink)
				.map(message -> new ProducerRecord<>("link.speed.5m.v1", "TEST-D", message)).toList());
		publish(speed("TEST-D", RECENT, 33, 3));

		await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
			assertThat(jdbc.queryForList("SELECT speed_kmh FROM link_speed_5m WHERE link_id = 'TEST-D'", Double.class)).containsExactly(33.0);
			assertThat(redis.opsForHash().hasKey("speed:5m:" + RECENT, "TEST-D")).isTrue();
		});
	}

	private double failedWrites() {
		return metrics.find("spring.kafka.listener").tag("name", "postgres-writer-0").tag("result", "failure").timers().stream()
				.mapToLong(Timer::count).sum();
	}

	private Map<LinkWindow, String> inPostgres() {
		Map<LinkWindow, String> speeds = new HashMap<>();
		jdbc.query("SELECT link_id, window_start, speed_kmh, vehicle_count, point_count FROM link_speed_5m WHERE link_id NOT LIKE 'TEST%'",
				row -> {
					speeds.put(new LinkWindow(row.getString(1), row.getTimestamp(2).getTime()),
							row.getDouble(3) + " " + row.getInt(4) + " " + row.getInt(5));
				});
		return speeds;
	}

	private Map<LinkWindow, String> inRedis() {
		JsonMapper json = new JsonMapper();
		Map<LinkWindow, String> speeds = new HashMap<>();
		for (long start : new long[] {RECENT, RECENT + LinkWindow.SIZE_MS}) {
			redis.<String, String>opsForHash().entries("speed:5m:" + start).forEach((linkId, message) -> {
				JsonNode value = json.readTree(message);
				if (!linkId.startsWith("TEST")) {
					speeds.put(new LinkWindow(linkId, start), value.get("speed_kmh").asDouble() + " " + value.get("vehicle_count").asInt() + " "
							+ value.get("point_count").asInt());
				}
			});
		}
		return speeds;
	}

	private static LinkSpeed speed(String linkId, long windowStartMs, double speedKmh, int points) {
		return new LinkSpeed(1, linkId, windowStartMs, speedKmh, 1, points, windowStartMs + 360_000);
	}

	private static List<MatchedPoint> moveToRecentPast(List<MatchedPoint> points) {
		long shift = RECENT - LinkWindow.at("", points.get(0).tsMs()).startMs();
		return points.stream().map(p -> new MatchedPoint(p.vehicleId(), p.tsMs() + shift, p.linkId(), p.offsetM(), p.speedKmh(),
				p.matchedTsMs() + shift)).toList();
	}

	private void send(List<MatchedPoint> points) {
		produce(points.stream().map(p -> new ProducerRecord<>("gps.matched.v1", null, p.tsMs(), p.vehicleId(), SampleData.json(p))).toList());
	}

	private void publish(LinkSpeed speed) {
		produce(List.of(new ProducerRecord<>("link.speed.5m.v1", null, speed.windowStartMs(), speed.linkId(), new JsonMapper().writeValueAsString(speed))));
	}

	private void produce(List<ProducerRecord<String, String>> records) {
		Map<String, Object> config = Map.of("bootstrap.servers", kafka.getBootstrapServers(), "linger.ms", 5);
		try (KafkaProducer<String, String> producer = new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
			records.forEach(producer::send);
		}
	}

	private String get(String path) throws Exception {
		return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
				HttpResponse.BodyHandlers.ofString()).body();
	}
}
