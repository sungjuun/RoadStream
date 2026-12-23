package io.roadstream.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.ByteArrayInputStream;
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
import io.roadstream.api.TestInfrastructure.MovableClock;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 진짜 Redis 와 PostgreSQL 을 띄워 HTTP 응답까지 확인한다. Docker 가 필요하다. */
@Import(TestInfrastructure.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiIntegrationTest {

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
	}

	@Test
	void linksAreSentOnceThenOnlyChecked() throws Exception {
		HttpResponse<byte[]> first = send("/api/v1/links", "Accept-Encoding", "gzip");
		assertThat(first.headers().firstValue("Content-Type")).hasValue("application/geo+json");
		assertThat(first.headers().firstValue("Content-Encoding")).hasValue("gzip");
		JsonNode features = JSON.readTree(new GZIPInputStream(new ByteArrayInputStream(first.body())).readAllBytes()).get("features");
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
		store("2026-12-23T00:05:00Z", "ARTERIAL", 20);
		store("2026-12-23T00:05:00Z", "EXPRESSWAY", 20);
		store("2026-12-23T00:05:00Z", "REMOVED", 20); // 도로망에서 빠진 링크

		clock.moveTo("2026-12-23T00:11:09Z"); // 00:05 구간이 끝나고 69초. 아직 일부 링크만 공개됐을 수 있다
		assertThat(json("/api/v1/speeds/latest")).isEqualTo("""
				{"window_start":"2026-12-23T09:00:00+09:00","window_end":"2026-12-23T09:05:00+09:00","links":[\
				{"link_id":"ARTERIAL","speed_kmh":40.0,"level":"SMOOTH","vehicle_count":3,"point_count":50}]}""");

		clock.moveTo("2026-12-23T00:11:10Z");
		JsonNode latest = JSON.readTree(json("/api/v1/speeds/latest"));
		assertThat(latest.get("window_start").asString()).isEqualTo("2026-12-23T09:05:00+09:00");
		assertThat(latest.get("links")).extracting(link -> link.get("link_id").asString() + " " + link.get("level").asString())
				.containsExactlyInAnyOrder("ARTERIAL SLOW", "EXPRESSWAY CONGESTED"); // 같은 20km/h 라도 도로에 따라 다르다
	}

	@Test
	void latestFallsBackWhenAggregationStops() throws Exception {
		store("2026-12-23T00:00:00Z", "ARTERIAL", 40);

		clock.moveTo("2026-12-23T01:00:00Z"); // 집계가 멈춘 지 한 시간 가까이 지났다
		assertThat(JSON.readTree(json("/api/v1/speeds/latest")).get("window_end").asString()).isEqualTo("2026-12-23T09:05:00+09:00");

		clock.moveTo("2026-12-23T02:00:00Z"); // 더 오래된 값은 최신이라고 보여 주지 않는다
		assertThat(json("/api/v1/speeds/latest")).isEqualTo("{\"window_start\":null,\"window_end\":null,\"links\":[]}");
	}

	@Test
	void servedWindowIsExposedAsMetrics() {
		store("2026-12-23T00:00:00Z", "ARTERIAL", 40);
		store("2026-12-23T00:00:00Z", "EXPRESSWAY", 40);
		clock.moveTo("2026-12-23T00:07:00Z");
		awaitServedWindow(Instant.parse("2026-12-23T00:05:00Z").getEpochSecond(), 2);

		redis.delete(redis.keys("*"));
		awaitServedWindow(0, 0); // 비워 두지 않고 0 이어야 "오래됐다"는 경보가 울린다
	}

	private void awaitServedWindow(long endSeconds, int links) {
		await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
			assertThat(metrics.get("roadstream.api.window.end").gauge().value()).isEqualTo(endSeconds);
			assertThat(metrics.get("roadstream.api.window.links").gauge().value()).isEqualTo(links);
		});
	}

	@Test
	void historyCoversFromInclusiveToExclusive() throws Exception {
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
	void storeOutageIsReportedAndRecovers() throws Exception {
		String history = HISTORY + "?from=2026-12-23T00:00:00Z&to=2026-12-23T01:00:00Z";
		clock.moveTo("2026-12-23T01:00:00Z");
		assertThat(unavailableWhilePaused(redisContainer, "/api/v1/speeds/latest", history)).isTrue();
		assertThat(unavailableWhilePaused(postgres, history, "/api/v1/speeds/latest")).isTrue();
	}

	/** 저장소 하나를 멈추면 그것을 쓰는 응답만 503 이 되고, 되살리면 돌아온다. */
	private boolean unavailableWhilePaused(GenericContainer<?> store, String affected, String unaffected) throws Exception {
		var docker = store.getDockerClient();
		docker.pauseContainerCmd(store.getContainerId()).exec();
		try {
			HttpResponse<byte[]> response = send(affected);
			assertThat(response.statusCode()).isEqualTo(503);
			assertThat(response.headers().firstValue("Retry-After")).hasValue("5");
			assertThat(new String(response.body())).startsWith("{\"error\":\"STORE_UNAVAILABLE\"");
			assertThat(send(unaffected).statusCode()).isEqualTo(200);
			assertThat(send("/api/v1/links").statusCode()).isEqualTo(200); // 링크는 메모리에 있다
			assertThat(send("/actuator/health/readiness").statusCode()).isEqualTo(200);
		} finally {
			docker.unpauseContainerCmd(store.getContainerId()).exec();
		}
		return send(affected).statusCode() == 200;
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
