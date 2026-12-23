package io.roadstream.aggregator.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.errors.LogAndContinueExceptionHandler;
import org.apache.kafka.streams.errors.LogAndContinueProcessingExceptionHandler;
import org.apache.kafka.streams.test.TestRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.roadstream.aggregator.SampleData;
import io.roadstream.aggregator.eval.MatchedPoint;
import io.roadstream.aggregator.metrics.AggregateMetrics;
import io.roadstream.aggregator.speed.LinkWindow;

/** Kafka 없이 처리 흐름 전체를 돌려 본다. 실제 시계도 테스트가 움직인다. 시각은 모두 한국 시각이다. */
class SpeedTopologyTest {

	final SimpleMeterRegistry registry = new SimpleMeterRegistry();
	Instant clock;
	TopologyTestDriver driver;
	TestInputTopic<String, String> matched;
	TestOutputTopic<String, LinkSpeed> speeds;

	@AfterEach
	void close() {
		driver.close();
	}

	@Test
	void publishesOneMinuteAfterTheWindowEnds() {
		start("09:00:00");
		point("V1", "A", "09:00:10", 40);
		point("V1", "A", "09:00:11", 20);
		point("V2", "A", "09:04:59", 30);

		advanceTo("09:05:59");
		assertThat(speeds.isEmpty()).isTrue();

		advanceTo("09:06:00");
		TestRecord<String, LinkSpeed> record = speeds.readRecord();
		assertThat(record.key()).isEqualTo("A");
		assertThat(record.getRecordTime()).isEqualTo(at("09:00:00"));
		assertThat(record.value()).isEqualTo(new LinkSpeed(1, "A", ms("09:00:00"), 30, 2, 3, ms("09:06:00")));
		assertThat(speeds.isEmpty()).isTrue();
	}

	@Test
	void latePointCorrectsThePublishedValue() {
		start("09:00:00");
		point("V1", "A", "09:03:00", 40);
		point("V1", "B", "09:03:20", 50);
		advanceTo("09:06:00");
		assertThat(speeds.readValuesToList()).hasSize(2);

		advanceTo("09:07:00");
		assertThat(speeds.isEmpty()).isTrue(); // 바뀌지 않은 값을 또 내보내지 않는다

		point("V2", "A", "09:04:58", 20);
		advanceTo("09:07:05");
		assertThat(speeds.readValuesToList()) // 바뀐 만큼이 아니라 고친 값 전체가, 바뀐 링크만 나간다
				.containsExactly(new LinkSpeed(1, "A", ms("09:00:00"), 30, 2, 2, ms("09:07:05")));
		assertThat(registry.get("roadstream.aggregate.published").tag("correction", "true").counter().count()).isEqualTo(1);
	}

	@Test
	void deviceWithFastClockDoesNotCloseTheWindowEarly() {
		start("09:00:00");
		point("V1", "A", "09:04:00", 40);
		advanceTo("09:05:10");
		point("FAST", "B", "09:06:10", 50); // 시계가 1분 빠르다. 스트림 시각은 09:06:10 이 된다

		advanceTo("09:05:55");
		assertThat(speeds.isEmpty()).isTrue();

		point("V2", "A", "09:04:59", 20);
		advanceTo("09:06:00");
		assertThat(speeds.readValue().pointCount()).isEqualTo(2);
	}

	@Test
	void lastWindowIsPublishedEvenIfTrafficStops() {
		start("09:00:00");
		point("V1", "A", "09:04:00", 40);

		advanceTo("09:06:00"); // 그 뒤로 점이 하나도 오지 않았다
		assertThat(speeds.readValuesToList()).hasSize(1);
	}

	@Test
	void correctsForOneHourThenForgets() {
		start("09:00:00");
		point("V1", "A", "09:00:00", 40);
		advanceTo("10:04:00");
		point("V2", "B", "10:04:59", 50);
		point("V2", "A", "09:00:01", 20); // 구간이 끝난 지 59분 59초
		advanceTo("10:04:59");
		assertThat(speeds.readValuesToList()).extracting(LinkSpeed::pointCount).containsExactly(1, 2);

		advanceTo("10:05:00");
		point("V2", "B", "10:05:00", 50);
		point("V3", "A", "09:00:02", 90); // 구간이 끝난 지 1시간. 합계를 새로 만들면 90km/h 가 맞는 값을 덮어쓴다
		advanceTo("10:05:05");
		assertThat(speeds.isEmpty()).isTrue();
		assertThat(registry.get("roadstream.aggregate.too.late").counter().count()).isEqualTo(1);
		assertThat(driver.<LinkWindow, Object>getKeyValueStore(SpeedTopology.STORE).get(new LinkWindow("A", ms("09:00:00")))).isNull();
		assertThat(registry.get("roadstream.aggregate.windows").gauge().value()).isEqualTo(2); // B 의 10:00, 10:05 구간
	}

	/** 집계가 세 시간 멈췄다가 밀린 점을 한꺼번에 읽는다. 5초 사이에 측정 시각이 세 시간 흐른다. */
	@Test
	void catchingUpAfterLongOutageLosesNothing() {
		start("12:00:00");
		for (int second = 0; second < 3 * 3600; second++) {
			matched.pipeInput("V1", json("V1", "A", 36), at("09:00:00").plusSeconds(second));
		}

		advanceTo("12:00:05");

		List<LinkSpeed> published = speeds.readValuesToList();
		assertThat(published).hasSize(35); // 마지막 구간(11:55)은 12:01 에 나온다
		assertThat(published).allSatisfy(speed -> assertThat(speed.pointCount()).isEqualTo(300));
	}

	@Test
	void unreadableMessagesAreSkipped() {
		start("09:00:00");
		matched.pipeInput("V1", "{잘못된 JSON", at("09:00:01"));
		matched.pipeInput("V1", "{\"vehicle_id\":\"V1\",\"speed_kmh\":30}", at("09:00:02")); // 링크가 없다
		matched.pipeInput("V1", null, at("09:00:03"));
		point("V1", "A", "09:00:04", 40);

		advanceTo("09:06:00");
		assertThat(speeds.readValue().pointCount()).isEqualTo(1);
	}

	/** 표본을 실제로 확정된 시각에 맞춰 흘려 보낸다. 마지막에 남은 값이 정확도를 잰 값과 모두 같아야 한다. */
	@Test
	void finalValuesAreExactlyWhatWasEvaluated() {
		clock = Instant.ofEpochMilli(SampleData.POINTS.get(0).matchedTsMs());
		open();
		for (MatchedPoint p : SampleData.POINTS) {
			Instant decided = Instant.ofEpochMilli(p.matchedTsMs());
			if (decided.isAfter(clock)) {
				advance(Duration.between(clock, decided));
			}
			matched.pipeInput(p.vehicleId(), SampleData.json(p), Instant.ofEpochMilli(p.tsMs()));
		}
		advance(Duration.ofSeconds(65));

		Map<LinkWindow, String> last = new HashMap<>();
		for (LinkSpeed s : speeds.readValuesToList()) {
			last.put(new LinkWindow(s.linkId(), s.windowStartMs()), s.speedKmh() + " " + s.vehicleCount() + " " + s.pointCount());
		}
		assertThat(last).isEqualTo(SampleData.expected(SampleData.POINTS));
		assertThat(registry.get("roadstream.aggregate.published").tag("correction", "false").counter().count()).isEqualTo(last.size());
		assertThat(registry.get("roadstream.aggregate.published").tag("correction", "true").counter().count()).isBetween(1.0, 20.0);
		assertThat(registry.get("roadstream.aggregate.points").counter().count()).isEqualTo(SampleData.POINTS.size());
	}

	private void start(String time) {
		clock = at(time);
		open();
	}

	private void open() {
		StreamsBuilder builder = new StreamsBuilder();
		new SpeedTopology(Duration.ofSeconds(60), Duration.ofHours(1), new AggregateMetrics(registry)).addTo(builder, "matched", "speed", 6);
		Properties config = new Properties();
		config.put(StreamsConfig.APPLICATION_ID_CONFIG, "test");
		config.put(StreamsConfig.ENSURE_EXPLICIT_INTERNAL_RESOURCE_NAMING_CONFIG, true);
		config.put(StreamsConfig.DESERIALIZATION_EXCEPTION_HANDLER_CLASS_CONFIG, LogAndContinueExceptionHandler.class);
		config.put(StreamsConfig.PROCESSING_EXCEPTION_HANDLER_CLASS_CONFIG, LogAndContinueProcessingExceptionHandler.class);
		driver = new TopologyTestDriver(builder.build(), config, clock);
		matched = driver.createInputTopic("matched", new StringSerializer(), new StringSerializer());
		speeds = driver.createOutputTopic("speed", new StringDeserializer(), JsonSerde.of(LinkSpeed.class).deserializer());
	}

	private void point(String vehicleId, String linkId, String measured, double speedKmh) {
		matched.pipeInput(vehicleId, json(vehicleId, linkId, speedKmh), at(measured));
	}

	private static String json(String vehicleId, String linkId, double speedKmh) {
		return SampleData.json(new MatchedPoint(vehicleId, 0, linkId, 0, speedKmh, 0));
	}

	/** 5초마다 도는 확인이 빠지지 않게, 실제 시계처럼 조금씩 움직인다. */
	private void advanceTo(String time) {
		while (clock.isBefore(at(time))) {
			Duration left = Duration.between(clock, at(time));
			advance(left.compareTo(Duration.ofSeconds(5)) > 0 ? Duration.ofSeconds(5) : left);
		}
	}

	private void advance(Duration duration) {
		driver.advanceWallClockTime(duration);
		clock = clock.plus(duration);
	}

	private static Instant at(String time) {
		return Instant.parse("2026-12-23T" + time + "+09:00");
	}

	private static long ms(String time) {
		return at(time).toEpochMilli();
	}
}
