package io.roadstream.aggregator;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.BooleanSupplier;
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

import io.roadstream.aggregator.eval.MatchedPoint;
import io.roadstream.aggregator.speed.LinkWindow;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 진짜 Kafka 를 띄워 끝까지 확인한다. Docker 가 필요하다. */
@Import(TestInfrastructure.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AggregatorIntegrationTest {

	/** 표본을 조금 전에 잰 것처럼 옮긴다. 두 구간 모두 끝난 지 1분이 넘어, 더하는 대로 5초마다 공개된다. */
	static final List<MatchedPoint> POINTS = moveToRecentPast(SampleData.POINTS);

	@Autowired
	KafkaContainer kafka;

	@Autowired
	StreamsBuilderFactoryBean streams;

	@Value("${local.server.port}")
	int port;

	@Test
	void restartInTheMiddleChangesNothing() throws Exception {
		Map<LinkWindow, String> expected = SampleData.expected(POINTS);
		Map<LinkWindow, String> actual = new HashMap<>();
		try (KafkaConsumer<String, String> consumer = consumer()) {
			send(POINTS.subList(0, POINTS.size() / 2));
			readUntil(consumer, actual, () -> !actual.isEmpty()); // 더하는 중에 첫 값이 나왔다
			streams.stop(); // 메모리에 있던 합계가 모두 사라진다
			send(POINTS.subList(POINTS.size() / 2, POINTS.size()));
			streams.start(); // 백업 토픽에서 합계를 되살려 이어 더한다
			readUntil(consumer, actual, () -> actual.equals(expected));
		}

		assertThat(actual).isEqualTo(expected); // 점 수까지 같으므로 빠지거나 두 번 더한 점이 없다
		assertThat(get("/actuator/health/readiness")).contains("\"stream\"").contains("RUNNING");
		assertThat(get("/actuator/prometheus")).contains("roadstream_aggregate_points_total", "roadstream_aggregate_too_late_total",
				"roadstream_aggregate_published_total{correction=\"true\"}", "roadstream_aggregate_publish_delay_ms", "roadstream_aggregate_windows");
	}

	private static List<MatchedPoint> moveToRecentPast(List<MatchedPoint> points) {
		long first = LinkWindow.at("", points.get(0).tsMs()).startMs();
		long shift = LinkWindow.at("", System.currentTimeMillis() - Duration.ofMinutes(15).toMillis()).startMs() - first;
		return points.stream().map(p -> new MatchedPoint(p.vehicleId(), p.tsMs() + shift, p.linkId(), p.offsetM(), p.speedKmh(),
				p.matchedTsMs() + shift)).toList();
	}

	private void send(List<MatchedPoint> points) {
		Map<String, Object> config = Map.of("bootstrap.servers", kafka.getBootstrapServers(), "linger.ms", 5);
		try (KafkaProducer<String, String> producer = new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
			points.forEach(p -> producer.send(new ProducerRecord<>("gps.matched.v1", null, p.tsMs(), p.vehicleId(), SampleData.json(p))));
		}
	}

	private KafkaConsumer<String, String> consumer() {
		Properties config = new Properties();
		config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
		config.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed"); // 트랜잭션이 끝난 결과만 읽는다
		KafkaConsumer<String, String> consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer());
		List<TopicPartition> partitions = IntStream.range(0, 6).mapToObj(p -> new TopicPartition("link.speed.5m.v1", p)).toList();
		consumer.assign(partitions);
		consumer.seekToBeginning(partitions);
		return consumer;
	}

	/** 링크×구간마다 마지막으로 나온 값을 모은다. done 이 되거나 60초가 지나면 멈춘다. */
	private static void readUntil(KafkaConsumer<String, String> consumer, Map<LinkWindow, String> last, BooleanSupplier done) {
		JsonMapper json = new JsonMapper();
		long deadline = System.currentTimeMillis() + 60_000;
		while (!done.getAsBoolean() && System.currentTimeMillis() < deadline) {
			for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
				JsonNode value = json.readTree(record.value());
				assertThat(record.key()).isEqualTo(value.get("link_id").asString());
				assertThat(record.timestamp()).isEqualTo(value.get("window_start_ms").asLong());
				last.put(new LinkWindow(record.key(), record.timestamp()), value.get("speed_kmh").asDouble() + " "
						+ value.get("vehicle_count").asInt() + " " + value.get("point_count").asInt());
			}
		}
	}

	private String get(String path) throws Exception {
		return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
				HttpResponse.BodyHandlers.ofString()).body();
	}
}
