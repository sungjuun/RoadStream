package io.roadstream.collector;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.testcontainers.kafka.KafkaContainer;

import tools.jackson.databind.json.JsonMapper;

/**
 * 실제 Kafka(Testcontainers) 로 끝까지 확인한다: HTTP 로 보낸 레코드가
 * 메시지 키(vehicle_id), 레코드 타임스탬프(측정 시각), 값(JSON) 이 맞게 토픽에 들어가는지.
 * Docker 가 필요하다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = "roadstream.collector.api-key=it-key")
class CollectorIntegrationTest {

	@Value("${local.server.port}")
	int port;

	@Autowired
	KafkaContainer kafka;

	@Autowired
	JsonMapper json;

	@Test
	void recordsArePublishedWithVehicleKeyAndEventTimestamp() throws Exception {
		// 수신 시각 기준으로 유효한 측정 시각을 만든다 (TOO_OLD 에 걸리지 않게)
		OffsetDateTime t1 = OffsetDateTime.now(ZoneOffset.ofHours(9)).minusSeconds(5).withNano(0);
		OffsetDateTime t2 = t1.plusSeconds(1);
		String body = json.writeValueAsString(List.of(
				gps("V0001", t1), gps("V0002", t1), gps("V0001", t2),
				Map.of("vehicle_id", "V0003", "ts", t1.toString()))); // 필드 누락 → DLQ

		HttpResponse<String> resp = HttpClient.newHttpClient().send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/gps"))
						.header("Content-Type", "application/json")
						.header("X-Api-Key", "it-key")
						.POST(HttpRequest.BodyPublishers.ofString(body))
						.build(),
				HttpResponse.BodyHandlers.ofString());

		assertThat(resp.statusCode()).isEqualTo(202);
		assertThat(resp.body()).contains("\"accepted\":3").contains("\"rejected\":1").contains("MISSING_FIELD");

		List<ConsumerRecord<String, String>> raw = consume("gps.raw.v1", 3);
		assertThat(raw).extracting(ConsumerRecord::key).containsExactlyInAnyOrder("V0001", "V0002", "V0001");
		ConsumerRecord<String, String> first = raw.stream().filter(r -> r.key().equals("V0002")).findFirst().orElseThrow();
		assertThat(first.timestamp()).isEqualTo(t1.toInstant().toEpochMilli()); // 레코드 타임스탬프 = 측정 시각
		assertThat(first.value()).contains("\"schema_version\":1", "\"vehicle_id\":\"V0002\"", "\"received_ts_ms\"");

		// 같은 차량(V0001)의 두 레코드는 같은 파티션, 보낸 순서대로
		List<ConsumerRecord<String, String>> v1 = raw.stream().filter(r -> r.key().equals("V0001")).toList();
		assertThat(v1.get(0).partition()).isEqualTo(v1.get(1).partition());
		assertThat(v1.get(0).timestamp()).isLessThan(v1.get(1).timestamp());

		List<ConsumerRecord<String, String>> dlq = consume("gps.invalid.v1", 1);
		assertThat(dlq.get(0).key()).isEqualTo("V0003");
		assertThat(dlq.get(0).value()).contains("\"reason\":\"MISSING_FIELD\"", "\"raw\"");
	}

	@Test
	void unauthorizedWithoutApiKey() throws Exception {
		HttpResponse<String> resp = HttpClient.newHttpClient().send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/gps"))
						.header("Content-Type", "application/json")
						.POST(HttpRequest.BodyPublishers.ofString("[]"))
						.build(),
				HttpResponse.BodyHandlers.ofString());
		assertThat(resp.statusCode()).isEqualTo(401);
	}

	@Test
	void healthIncludesKafka() throws Exception {
		HttpResponse<String> resp = HttpClient.newHttpClient().send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health/readiness")).build(),
				HttpResponse.BodyHandlers.ofString());
		assertThat(resp.statusCode()).isEqualTo(200);
		assertThat(resp.body()).contains("\"kafka\"").contains("UP");
	}

	static Map<String, Object> gps(String vehicleId, OffsetDateTime ts) {
		return Map.of("vehicle_id", vehicleId, "ts", ts.toString(), "lat", 37.5574, "lon", 126.9300,
				"speed_kmh", 40.0, "heading_deg", 90.0);
	}

	List<ConsumerRecord<String, String>> consume(String topic, int expected) {
		Properties p = new Properties();
		p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
		p.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + topic + "-" + System.nanoTime());
		p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
		p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
		List<ConsumerRecord<String, String>> out = new ArrayList<>();
		try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(p)) {
			consumer.subscribe(List.of(topic));
			long deadline = System.currentTimeMillis() + 15_000;
			while (out.size() < expected && System.currentTimeMillis() < deadline) {
				consumer.poll(Duration.ofMillis(500)).forEach(out::add);
			}
		}
		assertThat(out).hasSize(expected);
		return out;
	}
}
