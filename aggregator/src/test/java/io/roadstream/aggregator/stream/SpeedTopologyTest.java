package io.roadstream.aggregator.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;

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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.roadstream.aggregator.SampleData;
import io.roadstream.aggregator.eval.MatchedPoint;
import io.roadstream.aggregator.metrics.AggregateMetrics;
import io.roadstream.aggregator.speed.LinkWindow;
import io.roadstream.aggregator.speed.SpeedEstimator;

/** Kafka 없이 처리 흐름 전체를 돌려 본다. 실제 시계도 테스트가 움직인다. 시각은 모두 한국 시각이다. */
class SpeedTopologyTest {

	final SimpleMeterRegistry registry = new SimpleMeterRegistry();
	double probeShare = 1; // 모든 차가 GPS 를 보낸다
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

	/** 점이 적은 구간은 신호에 서 있던 시간을 앞 구간에서 빌린다. 그 앞 구간에 늦은 점이 더해지면 함께 고쳐 내보낸다. */
	@Test
	void latePointAlsoCorrectsTheWindowsThatBorrowedFromIt() {
		probeShare = 0.1;
		start("09:00:00");
		vehicle("V1", "A", "09:00:00", 36, 24);
		vehicle("V1", "A", "09:05:00", 27, 0);
		vehicle("V1", "A", "09:10:00", 180, 0); // 점이 충분해 빌리지 않는다
		vehicle("V1", "A", "09:30:00", 27, 0); // 30분 앞까지 빌린다
		vehicle("V1", "A", "09:35:00", 27, 0);
		vehicle("V1", "B", "09:05:00", 27, 0); // 다른 링크다
		advanceTo("09:41:00");
		assertThat(speeds.readValuesToList()).hasSize(6)
				.contains(new LinkSpeed(1, "A", ms("09:05:00"), 30.8, 1, 27, ms("09:11:00")));

		vehicle("V2", "A", "09:00:00", 0, 30); // 신호에 30초 서 있던 차가 뒤늦게 왔다
		advanceTo("09:41:05");
		assertThat(speeds.readValuesToList()).extracting(LinkSpeed::linkId, LinkSpeed::windowStartMs).containsExactly(
				tuple("A", ms("09:00:00")), tuple("A", ms("09:05:00")), tuple("A", ms("09:30:00")));
		assertThat(registry.get("roadstream.aggregate.published").tag("correction", "true").counter().count()).isEqualTo(3);

		advanceTo("09:42:00");
		assertThat(speeds.isEmpty()).isTrue();
	}

	@Test
	void nothingIsBorrowedWhenEveryVehicleReports() {
		start("09:00:00");
		vehicle("V1", "A", "09:00:00", 36, 24);
		vehicle("V1", "A", "09:05:00", 27, 0);
		advanceTo("09:11:00");
		assertThat(speeds.readValuesToList()).extracting(LinkSpeed::speedKmh).containsExactly(24.0, 40.0);

		point("V2", "A", "09:00:00", 0);
		advanceTo("09:11:05");
		assertThat(speeds.readValuesToList()).extracting(LinkSpeed::windowStartMs).containsExactly(ms("09:00:00"));
	}

	@Test
	void correctsForOneHourAndKeepsTotalsHalfAnHourLonger() {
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
		assertThat(registry.get("roadstream.aggregate.windows").gauge().value()).isEqualTo(3); // A 의 9:00, B 의 10:00, 10:05 구간

		point("V2", "B", "10:34:59", 50); // 9:30 구간이 아직 열려 있어 A 의 9:00 구간에서 빌려 갈 수 있다
		advanceTo("10:35:00");
		assertThat(total("A", "09:00:00")).isNotNull();

		point("V2", "B", "10:35:00", 50);
		advanceTo("10:35:05");
		assertThat(total("A", "09:00:00")).isNull();
		assertThat(registry.get("roadstream.aggregate.windows").gauge().value()).isEqualTo(4); // B 의 10:00, 10:05, 10:30, 10:35 구간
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

	/**
	 * 네 시간 치가 밀렸다. 흐름마다 진행 속도가 달라 앞 구간의 점이 뒤 구간보다 최대 51분 늦게 섞여 오고, 그 사이 아무 때나 공개한다.
	 * 언제 공개했든 마지막에 남은 값은 점을 모두 모아 한 번에 낸 값과 같아야 한다.
	 */
	@ParameterizedTest
	@CsvSource({"1, 3", "2, 30", "3, 300"})
	void finalValuesDoNotDependOnWhenTheyArePublished(long seed, int checks) {
		Random random = new Random(seed);
		record Arrival(double at, MatchedPoint point) {
		}
		List<Arrival> arrivals = new ArrayList<>();
		for (int flow = 0; flow < 4; flow++) {
			double behind = random.nextDouble(3000);
			for (int i = 0; i < 320; i++) {
				int begin = random.nextInt(4 * 3600);
				String link = "L" + random.nextInt(6);
				String vehicle = "V" + flow + "-" + i;
				int length = random.nextInt(5, 40);
				int moving = random.nextDouble() < 0.4 ? 8 : length; // 열에 넷은 8초 달리고 신호에 걸린다
				for (int second = 0; second < length; second++) {
					arrivals.add(new Arrival(begin + second + behind + random.nextDouble(60), new MatchedPoint(vehicle,
							ms("08:00:00") + 1000L * (begin + second), link, 0, second < moving ? random.nextInt(6, 60) : 0, 0)));
				}
			}
		}
		arrivals.sort(Comparator.comparingDouble(Arrival::at));
		List<MatchedPoint> points = arrivals.stream().map(Arrival::point).toList();

		probeShare = 0.1;
		start("12:06:00"); // 모든 구간이 공개할 때가 됐다
		for (MatchedPoint p : points) {
			matched.pipeInput(p.vehicleId(), SampleData.json(p), Instant.ofEpochMilli(p.tsMs()));
			if (random.nextInt(points.size()) < checks) {
				advance(Duration.ofSeconds(5));
			}
		}
		advance(Duration.ofSeconds(5));

		assertThat(registry.get("roadstream.aggregate.too.late").counter().count()).isZero();
		assertThat(lastValues()).isEqualTo(SampleData.expected(points, probeShare));
	}

	/** 표본을 실제로 확정된 시각에 맞춰 흘려 보낸다. 마지막에 남은 값이 정확도를 잰 값과 모두 같아야 한다. */
	@ParameterizedTest
	@ValueSource(doubles = {1, 0.1})
	void finalValuesAreExactlyWhatWasEvaluated(double share) {
		probeShare = share;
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

		Map<LinkWindow, String> last = lastValues();
		assertThat(last).isEqualTo(SampleData.expected(SampleData.POINTS, share));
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
		new SpeedTopology(Duration.ofSeconds(60), Duration.ofHours(1), new SpeedEstimator(probeShare), new AggregateMetrics(registry))
				.addTo(builder, "matched", "speed", 6);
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

	/** 1초마다 한 점씩, 40km/h 로 달리다가 신호에 선 차. */
	private void vehicle(String vehicleId, String linkId, String from, int moving, int standing) {
		for (int second = 0; second < moving + standing; second++) {
			matched.pipeInput(vehicleId, json(vehicleId, linkId, second < moving ? 40 : 0), at(from).plusSeconds(second));
		}
	}

	/** 링크×구간마다 마지막에 나온 값 "속도 차량수 점수". */
	private Map<LinkWindow, String> lastValues() {
		Map<LinkWindow, String> last = new HashMap<>();
		for (LinkSpeed s : speeds.readValuesToList()) {
			last.put(new LinkWindow(s.linkId(), s.windowStartMs()), s.speedKmh() + " " + s.vehicleCount() + " " + s.pointCount());
		}
		return last;
	}

	private Object total(String linkId, String windowStart) {
		return driver.getKeyValueStore(SpeedTopology.STORE).get(new LinkWindow(linkId, ms(windowStart)));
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
