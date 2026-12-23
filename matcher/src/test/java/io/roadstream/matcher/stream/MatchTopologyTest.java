package io.roadstream.matcher.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

import org.apache.kafka.common.serialization.Serdes;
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
import io.roadstream.matcher.SampleData;
import io.roadstream.matcher.eval.Dataset.Observation;
import io.roadstream.matcher.hmm.GpsPoint;
import io.roadstream.matcher.hmm.HmmParams;
import io.roadstream.matcher.hmm.MatchedPoint;
import io.roadstream.matcher.hmm.VehicleMatcher;
import io.roadstream.matcher.hmm.VehicleMatcher.Timing;
import io.roadstream.matcher.hmm.VehicleState;
import io.roadstream.matcher.metrics.MatchMetrics;

/** Kafka 없이 처리 흐름 전체를 돌려 본다. 실제 시계도 테스트가 움직인다. */
class MatchTopologyTest {

	static final Instant START = Instant.ofEpochMilli(SampleData.DATA.observations().get(0).gps().tsMs());

	final SimpleMeterRegistry registry = new SimpleMeterRegistry();
	final TopologyTestDriver driver = driver();
	final TestInputTopic<String, String> raw = driver.createInputTopic("raw", new StringSerializer(), new StringSerializer());
	final TestOutputTopic<String, MatchedGps> matched = driver.createOutputTopic("matched", new StringDeserializer(),
			JsonSerde.of(MatchedGps.class).deserializer());

	@AfterEach
	void close() {
		driver.close();
	}

	@Test
	void producesExactlyWhatTheEvaluatedMatcherProduces() {
		// 표본을 실제 도착 시각에 맞춰 흘려 보낸다: 시계를 도착 시각까지 움직이고 점을 넣는다
		Instant clock = START;
		for (Observation o : SampleData.DATA.observations()) {
			Instant arrival = Instant.ofEpochMilli(o.gps().tsMs() + Math.round(o.delaySeconds() * 1000));
			if (arrival.isAfter(clock)) {
				driver.advanceWallClockTime(Duration.between(clock, arrival));
				clock = arrival;
			}
			raw.pipeInput(o.vehicleId(), json(o.gps()));
		}
		driver.advanceWallClockTime(Duration.ofSeconds(90)); // 모든 차량이 조용해졌다

		Map<String, List<String>> actual = new HashMap<>();
		for (TestRecord<String, MatchedGps> r : matched.readRecordsToList()) {
			MatchedGps m = r.value();
			actual.computeIfAbsent(r.key(), k -> new ArrayList<>()).add(row(m.eventTsMs(), m.linkId(), m.offsetM(), m.late()));
		}
		assertThat(actual).isEqualTo(matchDirectly());
		assertThat(actual.values().stream().mapToInt(List::size).sum()).isEqualTo(SampleData.DATA.observations().size());
	}

	@Test
	void outputKeepsVehicleKeyAndMeasuredTime() {
		GpsPoint first = SampleData.DATA.observations().get(0).gps();
		raw.pipeInput("V0001", json(first), START.plusSeconds(2));

		driver.advanceWallClockTime(Duration.ofSeconds(70));

		TestRecord<String, MatchedGps> record = matched.readRecord();
		assertThat(record.key()).isEqualTo("V0001");
		assertThat(record.timestamp()).isEqualTo(first.tsMs());
		assertThat(record.value().schemaVersion()).isEqualTo(1);
		assertThat(record.value().vehicleId()).isEqualTo("V0001");
		assertThat(record.value().eventTsMs()).isEqualTo(first.tsMs());
		assertThat(record.value().linkId()).matches("\\d+-\\d+-\\d+");
		assertThat(record.value().speedKmh()).isEqualTo(first.speedKmh());
		assertThat(record.value().matchedTsMs() - first.tsMs()).isBetween(60_000L, 70_000L);
	}

	@Test
	void silentVehicleIsSettledThenForgotten() {
		pipe("V0001", 10);
		driver.advanceWallClockTime(Duration.ofSeconds(50));
		assertThat(matched.isEmpty()).isTrue(); // 아직 기다린다

		driver.advanceWallClockTime(Duration.ofSeconds(10));
		assertThat(matched.readValuesToList()).hasSize(10);
		assertThat(driver.getKeyValueStore(MatchTopology.STORE).get("V0001")).isNotNull(); // 늦은 점이 올 수 있다

		driver.advanceWallClockTime(Duration.ofMinutes(3));
		assertThat(matched.isEmpty()).isTrue(); // 이미 내보낸 점을 또 내보내지 않는다
		assertThat(driver.getKeyValueStore(MatchTopology.STORE).get("V0001")).isNull();
		assertThat(registry.get("roadstream.match.vehicles").gauge().value()).isZero();
	}

	@Test
	void pointsSentAfterOutageContinueTheSameTrack() {
		List<GpsPoint> points = SampleData.DATA.observations().stream().filter(o -> o.vehicleId().equals("V0001"))
				.map(Observation::gps).limit(60).toList();
		points.subList(0, 20).forEach(p -> raw.pipeInput("V0001", json(p)));
		driver.advanceWallClockTime(Duration.ofSeconds(70)); // 통신이 끊긴 사이 앞의 20점은 확정됐다
		points.subList(20, 60).forEach(p -> raw.pipeInput("V0001", json(p))); // 단말이 모아 둔 점을 한꺼번에 보냈다
		driver.advanceWallClockTime(Duration.ofSeconds(70));

		assertThat(matched.readValuesToList()).extracting(MatchedGps::eventTsMs)
				.containsExactlyInAnyOrderElementsOf(points.stream().map(GpsPoint::tsMs).toList()); // 빠지거나 두 번 나간 점이 없다
		assertThat(registry.get("roadstream.match.events").tag("event", "RESTART_AFTER_GAP").counter().count()).isZero();
	}

	@Test
	void vehicleWithFastClockDoesNotSettleOthers() {
		pipe("V0001", 10);

		GpsPoint future = SampleData.DATA.observations().get(0).gps();
		raw.pipeInput("FAST", json(new GpsPoint(future.tsMs() + 600_000, future.lon(), future.lat(), 0, 0)));
		driver.advanceWallClockTime(Duration.ofSeconds(30));

		assertThat(matched.isEmpty()).isTrue(); // 측정 시각이 10분 앞선 단말이 있어도 V0001 은 제때까지 기다린다
	}

	@Test
	void unreadableMessagesAreSkipped() {
		raw.pipeInput("V0001", "{잘못된 JSON");
		raw.pipeInput("V0001", "{\"event_ts_ms\":1}"); // 필드가 빠졌다
		raw.pipeInput(new TestRecord<>("V0001", null));
		raw.pipeInput(null, json(SampleData.DATA.observations().get(0).gps()));
		pipe("V0001", 5);

		driver.advanceWallClockTime(Duration.ofSeconds(70));

		assertThat(matched.readValuesToList()).hasSize(5);
	}

	@Test
	void countsWhatHappened() {
		pipe("V0001", 5);
		pipe("V0001", 5); // 같은 점이 다시 왔다
		driver.advanceWallClockTime(Duration.ofSeconds(70));

		assertThat(registry.get("roadstream.match.received").counter().count()).isEqualTo(10);
		assertThat(registry.get("roadstream.match.matched").tag("late", "false").counter().count()).isEqualTo(5);
		assertThat(registry.get("roadstream.match.events").tag("event", "DUPLICATE").counter().count()).isEqualTo(5);
		assertThat(registry.get("roadstream.match.vehicles").gauge().value()).isEqualTo(1);
	}

	private Map<String, List<String>> matchDirectly() {
		VehicleMatcher matcher = new VehicleMatcher(SampleData.NETWORK, HmmParams.DEFAULT, Timing.DEFAULT, event -> {
		});
		Map<String, VehicleState> states = new HashMap<>();
		Map<String, List<String>> rows = new HashMap<>();
		for (Observation o : SampleData.DATA.observations()) {
			add(rows, o.vehicleId(), matcher.add(states.computeIfAbsent(o.vehicleId(), id -> new VehicleState()), o.gps()));
		}
		states.forEach((id, state) -> add(rows, id, matcher.flush(state)));
		return rows;
	}

	private static void add(Map<String, List<String>> rows, String vehicleId, List<MatchedPoint> points) {
		for (MatchedPoint p : points) {
			rows.computeIfAbsent(vehicleId, k -> new ArrayList<>()).add(row(p.tsMs(), SampleData.NETWORK.link(p.link()).id(),
					Math.round(p.offset() * 10) / 10.0, p.late()));
		}
	}

	private static String row(long tsMs, String linkId, double offset, boolean late) {
		return tsMs + " " + linkId + " " + offset + (late ? " 늦음" : "");
	}

	private void pipe(String vehicleId, int points) {
		SampleData.DATA.observations().stream().filter(o -> o.vehicleId().equals("V0001")).limit(points)
				.forEach(o -> raw.pipeInput(vehicleId, json(o.gps())));
	}

	/** 수집기가 만드는 형식 그대로 (ADR 0009). */
	private static String json(GpsPoint p) {
		return String.format(Locale.ROOT, "{\"schema_version\":1,\"vehicle_id\":\"x\",\"event_ts_ms\":%d,\"received_ts_ms\":%d,"
				+ "\"lat\":%s,\"lon\":%s,\"speed_kmh\":%s,\"heading_deg\":%s}",
				p.tsMs(), p.tsMs() + 100, p.lat(), p.lon(), p.speedKmh(), p.headingDeg());
	}

	private TopologyTestDriver driver() {
		StreamsBuilder builder = new StreamsBuilder();
		new MatchTopology(SampleData.NETWORK, Timing.DEFAULT, Duration.ofSeconds(60), new MatchMetrics(registry)).addTo(builder, "raw", "matched");
		Properties config = new Properties();
		config.put(StreamsConfig.DEFAULT_KEY_SERDE_CLASS_CONFIG, Serdes.StringSerde.class);
		config.put(StreamsConfig.DESERIALIZATION_EXCEPTION_HANDLER_CLASS_CONFIG, LogAndContinueExceptionHandler.class);
		config.put(StreamsConfig.PROCESSING_EXCEPTION_HANDLER_CLASS_CONFIG, LogAndContinueProcessingExceptionHandler.class);
		return new TopologyTestDriver(builder.build(), config, START);
	}
}
