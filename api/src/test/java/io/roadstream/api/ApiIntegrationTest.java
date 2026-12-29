package io.roadstream.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.StreamSupport;
import java.util.zip.GZIPInputStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.roadstream.api.TestInfrastructure.MovableClock;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 진짜 Redis 와 PostgreSQL 을 띄워 HTTP 응답까지 확인한다. Docker 가 필요하다. */
@Import(TestInfrastructure.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "roadstream.api.refresh-interval=50ms")
class ApiIntegrationTest {

	static final String LATEST = "/api/v1/speeds/latest";
	static final String HISTORY = "/api/v1/links/ARTERIAL/speeds";
	static final JsonMapper JSON = new JsonMapper();

	@Autowired
	StringRedisTemplate redis;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	MovableClock clock;

	@Autowired
	MeterRegistry metrics;

	@Autowired
	GenericContainer<?> postgres;

	@Autowired
	@Qualifier("redis")
	GenericContainer<?> redisContainer;

	@Value("${local.server.port}")
	int port;

	@BeforeEach
	void clear() {
		redis.delete(redis.keys("*"));
		jdbc.update("DELETE FROM link_speed_5m");
		moveClockTo("2030-01-01T00:00:00Z"); // 앞 테스트에서 만들어 둔 응답이 아주 오래된 값이 되어 비워진다
	}

	@Test
	void linksAreSentOnceThenOnlyChecked() throws Exception {
		HttpResponse<byte[]> first = send("/api/v1/links", "Accept-Encoding", "gzip");
		assertThat(first.headers().firstValue("Content-Type")).hasValue("application/geo+json");
		assertThat(first.headers().firstValue("Content-Encoding")).hasValue("gzip");
		JsonNode features = JSON.readTree(unzip(first)).get("features");
		assertThat(features).hasSize(23);
		assertThat(find(features, "EXPRESSWAY").toString()).isEqualTo("""
				{"type":"Feature","geometry":{"type":"LineString","coordinates":[[126.901234,37.551234],[126.91,37.56]]},\
				"properties":{"link_id":"EXPRESSWAY","name":"강변북로","road_type":"EXPRESSWAY","length_m":512.3,"speed_limit_kmh":80.0}}""");
		assertThat(find(features, "NO-NAME").at("/properties/name").isNull()).isTrue();

		HttpResponse<byte[]> second = send("/api/v1/links", "If-None-Match", first.headers().firstValue("ETag").orElseThrow());
		assertThat(second.statusCode()).isEqualTo(304);
		assertThat(second.body()).isEmpty();
	}

	@Test
	void latestIsTheNewestWindowThatHasSettled() throws Exception {
		store("2026-12-23T00:00:00Z", "ARTERIAL", 40);
		moveClockTo("2026-12-23T00:06:05Z");
		moveClockTo("2026-12-23T00:06:10Z");
		String first = """
				{"window_start":"2026-12-23T09:00:00+09:00","window_end":"2026-12-23T09:05:00+09:00","links":[\
				{"link_id":"ARTERIAL","speed_kmh":40.0,"level":"SMOOTH","vehicle_count":3,"point_count":50}]}""";
		assertThat(json(LATEST)).isEqualTo(first);

		store("2026-12-23T00:05:00Z", "EXPRESSWAY", 20);
		store("2026-12-23T00:05:00Z", "ARTERIAL", 20);
		store("2026-12-23T00:05:00Z", "REMOVED", 20); // 도로망에서 빠진 링크
		moveClockTo("2026-12-23T00:11:05Z");
		moveClockTo("2026-12-23T00:11:09Z"); // 00:05 구간이 끝나고 69초. 아직 일부 링크만 공개됐을 수 있다
		assertThat(json(LATEST)).isEqualTo(first);

		moveClockTo("2026-12-23T00:11:10Z");
		JsonNode latest = JSON.readTree(json(LATEST));
		assertThat(latest.get("window_start").asString()).isEqualTo("2026-12-23T09:05:00+09:00");
		assertThat(latest.get("links")).extracting(link -> link.get("link_id").asString() + " " + link.get("level").asString())
				.containsExactly("ARTERIAL SLOW", "EXPRESSWAY CONGESTED"); // 같은 20km/h 라도 도로에 따라 다르다
		assertThat(metrics.get("roadstream.api.window.end").gauge().value()).isEqualTo(Instant.parse("2026-12-23T00:10:00Z").getEpochSecond());

		moveClockTo("2026-12-23T01:05:00Z"); // 집계가 멈춘 지 한 시간 가까이 지났다
		assertThat(JSON.readTree(json(LATEST)).get("window_end").asString()).isEqualTo("2026-12-23T09:10:00+09:00");
		moveClockTo("2026-12-23T02:00:00Z"); // 더 오래된 값은 최신이라고 보여 주지 않는다
		assertThat(json(LATEST)).isEqualTo("{\"window_start\":null,\"window_end\":null,\"links\":[]}");
	}

	@Test
	void latestIsSentAgainOnlyWhenItChanged() throws Exception {
		store("2026-12-23T00:00:00Z", "ARTERIAL", 40);
		moveClockTo("2026-12-23T00:06:05Z");
		moveClockTo("2026-12-23T00:06:10Z");

		HttpResponse<byte[]> zipped = send(LATEST, "Accept-Encoding", "deflate, gzip;q=0.5");
		assertThat(zipped.headers().firstValue("Content-Type")).hasValue("application/json");
		assertThat(zipped.headers().firstValue("Content-Encoding")).hasValue("gzip");
		assertThat(zipped.headers().firstValue("Vary")).hasValueSatisfying(vary -> assertThat(vary).isEqualToIgnoringCase("Accept-Encoding"));
		assertThat(zipped.headers().firstValue("Cache-Control")).hasValue("no-cache");
		String etag = zipped.headers().firstValue("ETag").orElseThrow();

		HttpResponse<byte[]> plain = send(LATEST, "Accept-Encoding", "gzip;q=0");
		assertThat(plain.headers().firstValue("Content-Encoding")).isEmpty();
		assertThat(plain.headers().firstValue("ETag")).hasValue(etag);
		assertThat(unzip(zipped)).isEqualTo(plain.body());

		HttpResponse<byte[]> same = send(LATEST, "If-None-Match", etag);
		assertThat(same.statusCode()).isEqualTo(304);
		assertThat(same.body()).isEmpty();

		store("2026-12-23T00:00:00Z", "ARTERIAL", 41); // 늦게 온 점으로 값을 고쳤다
		moveClockTo("2026-12-23T00:06:15Z");
		HttpResponse<byte[]> corrected = send(LATEST, "If-None-Match", etag);
		assertThat(corrected.statusCode()).isEqualTo(200);
		assertThat(new String(corrected.body())).contains("\"speed_kmh\":41.0");
	}

	@Test
	void historyCoversFromInclusiveToExclusive() throws Exception {
		jdbc.queryForList("SELECT ensure_link_speed_month('2026-12-23T00:00:00Z')"); // 운영에서는 집계가 달마다 만든다
		for (String start : List.of("2026-12-22T23:55:00Z", "2026-12-23T00:00:00Z", "2026-12-23T00:10:00Z", "2026-12-23T00:15:00Z")) {
			jdbc.update("INSERT INTO link_speed_5m VALUES ('ARTERIAL', ?::timestamptz, 12.3, 2, 30)", start);
		}
		String expected = """
				{"link_id":"ARTERIAL","speeds":[\
				{"window_start":"2026-12-23T09:00:00+09:00","speed_kmh":12.3,"level":"CONGESTED","vehicle_count":2,"point_count":30},\
				{"window_start":"2026-12-23T09:10:00+09:00","speed_kmh":12.3,"level":"CONGESTED","vehicle_count":2,"point_count":30}]}""";

		assertThat(json(HISTORY + "?from=2026-12-23T00:00:00Z&to=2026-12-23T00:15:00Z")).isEqualTo(expected);
		assertThat(json(HISTORY + "?from=2026-12-23T09:00:00%2B09:00&to=2026-12-23T09:15:00%2B09:00")).isEqualTo(expected);
		assertThat(json(HISTORY + "?from=2026-12-23T09:00:00+09:00&to=2026-12-23T09:15:00+09:00")).isEqualTo(expected);
		assertThat(json(HISTORY + "?from=2026-12-24T00:00:00Z&to=2026-12-25T00:00:00Z")).isEqualTo("{\"link_id\":\"ARTERIAL\",\"speeds\":[]}");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "?from=2026-12-23T00:00:00Z", "?from=2026-12-23T00:00:00&to=2026-12-23T01:00:00", "?from=어제&to=오늘",
			"?from=2026-12-23T01:00:00Z&to=2026-12-23T01:00:00Z", "?from=2026-12-23T00:00:00Z&to=2026-12-24T00:00:01Z" })
	void wrongPeriodIsRejected(String query) throws Exception {
		HttpResponse<byte[]> response = send(HISTORY + query.replace("어제", "%EC%96%B4").replace("오늘", "%EC%98%A4"));
		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(new String(response.body())).startsWith("{\"error\":\"INVALID_PERIOD\",\"message\":\"");
	}

	@Test
	void unknownLinkIsNotFound() throws Exception {
		HttpResponse<byte[]> response = send("/api/v1/links/NOWHERE/speeds?from=2026-12-23T00:00:00Z&to=2026-12-23T01:00:00Z");
		assertThat(response.statusCode()).isEqualTo(404);
		assertThat(new String(response.body())).startsWith("{\"error\":\"LINK_NOT_FOUND\"");
	}

	@Test
	void latestSurvivesRedisOutage() throws Exception {
		store("2026-12-23T00:00:00Z", "ARTERIAL", 40);
		moveClockTo("2026-12-23T00:06:05Z");
		moveClockTo("2026-12-23T00:06:10Z");
		String before = json(LATEST);
		whilePaused(redisContainer, () -> {
			await().atMost(Duration.ofSeconds(10)).until(() -> redisUp() == 0);
			assertThat(json(LATEST)).isEqualTo(before);
		});
		await().atMost(Duration.ofSeconds(10)).until(() -> redisUp() == 1);
	}

	@Test
	void historyIsUnavailableWhilePostgresIsDown() throws Exception {
		String history = HISTORY + "?from=2026-12-23T00:00:00Z&to=2026-12-23T01:00:00Z";
		whilePaused(postgres, () -> {
			HttpResponse<byte[]> response = send(history);
			assertThat(response.statusCode()).isEqualTo(503);
			assertThat(response.headers().firstValue("Retry-After")).hasValue("5");
			assertThat(new String(response.body())).startsWith("{\"error\":\"STORE_UNAVAILABLE\"");
			for (String unaffected : List.of(LATEST, "/api/v1/links", "/actuator/health/readiness")) {
				assertThat(send(unaffected).statusCode()).as(unaffected).isEqualTo(200);
			}
		});
		assertThat(send(history).statusCode()).isEqualTo(200);
	}

	private double redisUp() {
		return metrics.get("roadstream.api.redis.up").gauge().value();
	}

	private interface Check {
		void run() throws Exception;
	}

	/** 저장소 하나를 멈춘 동안 확인하고 되살린다. */
	private static void whilePaused(GenericContainer<?> store, Check check) throws Exception {
		var docker = store.getDockerClient();
		docker.pauseContainerCmd(store.getContainerId()).exec();
		try {
			check.run();
		} finally {
			docker.unpauseContainerCmd(store.getContainerId()).exec();
		}
	}

	/** 시계를 옮기고, 그 뒤에 시작한 새로 읽기가 한 번 끝날 때까지 기다린다. */
	private void moveClockTo(String time) {
		clock.moveTo(time);
		long before = refreshes();
		await().pollInterval(Duration.ofMillis(10)).until(() -> refreshes() >= before + 2); // 첫 번째는 시계를 옮기기 전에 시작했을 수 있다
	}

	private long refreshes() {
		Timer refreshes = metrics.find("tasks.scheduled.execution").timer();
		return refreshes == null ? 0 : refreshes.count();
	}

	/** 집계가 저장하는 모양 그대로 넣는다 (aggregator 의 LatestSpeedStore, LinkSpeed). */
	private void store(String windowStart, String linkId, double speedKmh) {
		long start = Instant.parse(windowStart).toEpochMilli();
		redis.opsForHash().put("speed:5m:" + start, linkId, "{\"schema_version\":1,\"link_id\":\"" + linkId + "\",\"window_start_ms\":" + start
				+ ",\"speed_kmh\":" + speedKmh + ",\"vehicle_count\":3,\"point_count\":50,\"published_ts_ms\":" + (start + 360_000) + "}");
	}

	private static JsonNode find(JsonNode features, String linkId) {
		return StreamSupport.stream(features.spliterator(), false).filter(f -> f.at("/properties/link_id").asString().equals(linkId)).findFirst().orElseThrow();
	}

	private static byte[] unzip(HttpResponse<byte[]> response) throws IOException {
		return new GZIPInputStream(new ByteArrayInputStream(response.body())).readAllBytes();
	}

	private String json(String path) throws Exception {
		HttpResponse<byte[]> response = send(path);
		assertThat(response.statusCode()).isEqualTo(200);
		return new String(response.body());
	}

	private HttpResponse<byte[]> send(String path, String... headers) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(20));
		if (headers.length > 0) {
			request.headers(headers);
		}
		return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
	}
}
