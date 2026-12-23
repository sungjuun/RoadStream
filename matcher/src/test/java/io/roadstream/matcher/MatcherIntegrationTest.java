package io.roadstream.matcher;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.stream.IntStream;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.config.StreamsBuilderFactoryBean;
import org.testcontainers.kafka.KafkaContainer;

import io.roadstream.matcher.eval.Dataset.Observation;
import io.roadstream.matcher.hmm.GpsPoint;
import io.roadstream.matcher.hmm.HmmParams;
import io.roadstream.matcher.hmm.VehicleMatcher;
import io.roadstream.matcher.hmm.VehicleMatcher.Timing;
import io.roadstream.matcher.hmm.VehicleState;
import io.roadstream.matcher.network.RoadLink;
import io.roadstream.matcher.network.RoadNetwork;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 진짜 Kafka 와 PostGIS 를 띄워 끝까지 확인한다. Docker 가 필요하다. */
@Import(TestInfrastructure.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MatcherIntegrationTest {

	@Autowired
	KafkaContainer kafka;

	@Autowired
	RoadNetwork network;

	@Autowired
	StreamsBuilderFactoryBean streams;

	@Value("${local.server.port}")
	int port;

	@Test
	void networkFromPostgisIsTheSameAsTheFile() {
		assertThat(network.links()).extracting(RoadLink::id)
				.isEqualTo(SampleData.NETWORK.links().stream().map(RoadLink::id).toList());
		assertThat(network.fingerprint()).isEqualTo(SampleData.NETWORK.fingerprint()); // 좌표까지 완전히 같다
	}

	@Test
	void restartInTheMiddleChangesNothing() throws Exception {
		List<Observation> all = SampleData.DATA.observations();
		Map<String, List<String>> expected = matchWithoutKafka(all);
		int total = expected.values().stream().mapToInt(List::size).sum();

		send(all.subList(0, all.size() / 2));
		Map<String, List<String>> actual = new HashMap<>();
		try (KafkaConsumer<String, String> consumer = consumer()) {
			read(consumer, actual, total / 3, Duration.ofSeconds(15)); // 매칭이 한창 진행 중일 때
			streams.stop(); // 메모리에 있던 상태가 모두 사라진다
			send(all.subList(all.size() / 2, all.size()));
			streams.start(); // 백업 토픽에서 상태를 되살려 이어 간다
			read(consumer, actual, total, Duration.ofSeconds(15));
			read(consumer, actual, total + 1, Duration.ofSeconds(3)); // 더 나오는 것이 없는지 잠깐 더 본다
		}

		assertThat(actual).isEqualTo(expected);
		assertThat(health("readiness").body()).contains("\"stream\"").contains("RUNNING");
	}

	@Test
	void metricsAreExposed() throws Exception {
		HttpResponse<String> response = HttpClient.newHttpClient().send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/prometheus")).build(),
				HttpResponse.BodyHandlers.ofString());

		assertThat(response.body()).contains("roadstream_match_received_total", "roadstream_match_matched_total{late=\"false\"}",
				"roadstream_match_events_total{event=\"DUPLICATE\"}", "roadstream_match_delay_ms", "roadstream_match_vehicles");
	}

	/** 같은 점을 Kafka 없이 매칭한 결과. 마지막 30초는 아직 확정되지 않으므로 들어 있지 않다. */
	private static Map<String, List<String>> matchWithoutKafka(List<Observation> all) {
		VehicleMatcher matcher = new VehicleMatcher(SampleData.NETWORK, HmmParams.DEFAULT, Timing.DEFAULT, event -> {
		});
		Map<String, VehicleState> states = new HashMap<>();
		Map<String, List<String>> rows = new HashMap<>();
		for (Observation o : all) {
			matcher.add(states.computeIfAbsent(o.vehicleId(), id -> new VehicleState()), o.gps())
					.forEach(p -> rows.computeIfAbsent(o.vehicleId(), id -> new ArrayList<>())
							.add(p.tsMs() + " " + SampleData.NETWORK.link(p.link()).id() + (p.late() ? " 늦음" : "")));
		}
		return rows;
	}

	private void send(List<Observation> observations) {
		Map<String, Object> config = Map.of("bootstrap.servers", kafka.getBootstrapServers(), "linger.ms", 5);
		try (KafkaProducer<String, String> producer = new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
			for (Observation o : observations) {
				producer.send(new ProducerRecord<>("gps.raw.v1", null, o.gps().tsMs(), o.vehicleId(), json(o.vehicleId(), o.gps())));
			}
		}
	}

	/** 수집기가 만드는 형식 그대로 (ADR 0009). */
	private static String json(String vehicleId, GpsPoint p) {
		return String.format(Locale.ROOT, "{\"schema_version\":1,\"vehicle_id\":\"%s\",\"event_ts_ms\":%d,\"received_ts_ms\":%d,"
				+ "\"lat\":%s,\"lon\":%s,\"speed_kmh\":%s,\"heading_deg\":%s}",
				vehicleId, p.tsMs(), p.tsMs() + 100, p.lat(), p.lon(), p.speedKmh(), p.headingDeg());
	}

	private KafkaConsumer<String, String> consumer() {
		Properties config = new Properties();
		config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
		config.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed"); // 트랜잭션이 끝난 결과만 읽는다
		KafkaConsumer<String, String> consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer());
		List<TopicPartition> partitions = IntStream.range(0, 6).mapToObj(p -> new TopicPartition("gps.matched.v1", p)).toList();
		consumer.assign(partitions);
		consumer.seekToBeginning(partitions);
		return consumer;
	}

	/** 모두 count 건이 될 때까지 읽는다. quiet 동안 새로 오는 것이 없으면 그만둔다. */
	private static void read(KafkaConsumer<String, String> consumer, Map<String, List<String>> into, int count, Duration quiet) {
		JsonMapper json = new JsonMapper();
		long quietSince = System.currentTimeMillis();
		while (into.values().stream().mapToInt(List::size).sum() < count && System.currentTimeMillis() - quietSince < quiet.toMillis()) {
			for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
				JsonNode value = json.readTree(record.value());
				assertThat(record.timestamp()).isEqualTo(value.get("event_ts_ms").asLong());
				into.computeIfAbsent(record.key(), id -> new ArrayList<>()).add(value.get("event_ts_ms").asLong() + " "
						+ value.get("link_id").asString() + (value.get("late").asBoolean() ? " 늦음" : ""));
				quietSince = System.currentTimeMillis();
			}
		}
	}

	private HttpResponse<String> health(String group) throws Exception {
		return HttpClient.newHttpClient().send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health/" + group)).build(),
				HttpResponse.BodyHandlers.ofString());
	}
}
