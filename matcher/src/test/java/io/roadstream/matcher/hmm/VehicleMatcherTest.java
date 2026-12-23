package io.roadstream.matcher.hmm;

import static io.roadstream.matcher.TestNetworks.gps;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;

import io.roadstream.matcher.TestNetworks;
import io.roadstream.matcher.hmm.VehicleMatcher.Timing;
import io.roadstream.matcher.network.RoadNetwork;

/** 작은 도로망에서 HMM 이 지켜야 할 성질을 하나씩 확인한다. 차는 1초에 한 점, 36km/h(초속 10m) 로 달린다. */
class VehicleMatcherTest {

	static final double KMH = 36;
	static final double EAST = 90;
	static final double WEST = 270;
	static final double NORTH = 0;

	final List<MatchEvent> events = new ArrayList<>();
	final List<MatchedPoint> results = new ArrayList<>();
	final VehicleState state = new VehicleState();

	// ---- 어느 링크인가 ----

	@Test
	void directionOnTwoWayRoadComesFromMovementEvenWithoutHeading() {
		RoadNetwork network = new TestNetworks().twoWay("A", 0, 0, 600, 0).build();
		VehicleMatcher matcher = matcher(network, HmmParams.POSITION_ONLY);

		for (int t = 0; t < 40; t++) {
			add(matcher, gps(t, 500 - 10 * t, t % 2 == 0 ? 5 : -5, KMH, WEST));
		}
		finish(matcher);

		assertThat(links(network)).hasSize(40).containsOnly("A-back"); // 형상이 똑같은 A(동쪽 방향)가 아니다
	}

	@Test
	void picksCarriagewayByMovementEvenIfTheOppositeOneIsCloser() {
		// 중앙분리대가 있는 도로: 동쪽 방향은 y=0, 서쪽 방향은 y=15
		RoadNetwork network = new TestNetworks().oneway("east", 0, 0, 600, 0).oneway("west", 600, 15, 0, 15).build();
		VehicleMatcher matcher = matcher(network, HmmParams.POSITION_ONLY);

		for (int t = 0; t < 40; t++) {
			add(matcher, gps(t, 100 + 10 * t, 10, KMH, EAST)); // 서쪽 방향 도로에 더 가깝게 찍힌다
		}
		finish(matcher);

		assertThat(links(network)).containsOnly("east");
	}

	@Test
	void staysOnRoadWhenGpsDriftsToParallelRoad() {
		RoadNetwork network = new TestNetworks().oneway("main", 0, 0, 1000, 0).oneway("side", 0, 30, 1000, 30).build();
		VehicleMatcher matcher = matcher(network, HmmParams.DEFAULT);

		for (int t = 0; t < 60; t++) {
			boolean drifted = t >= 20 && t < 30;
			add(matcher, gps(t, 100 + 10 * t, drifted ? 20 : 2, KMH, EAST)); // 10초 동안 옆 도로에 더 가깝게 찍힌다
		}
		finish(matcher);

		assertThat(links(network)).containsOnly("main");
	}

	@Test
	void followsTurnAtIntersection() {
		RoadNetwork network = new TestNetworks()
				.twoWay("A", 0, 0, 300, 0).twoWay("straight", 300, 0, 600, 0).twoWay("left", 300, 0, 300, 300).build();
		VehicleMatcher matcher = matcher(network, HmmParams.DEFAULT);

		for (int t = 0; t < 30; t++) {
			add(matcher, gps(t, 5 + 10 * t, 3, KMH, EAST));
		}
		for (int t = 30; t < 55; t++) {
			add(matcher, gps(t, 303, 5 + 10 * (t - 30), KMH, NORTH));
		}
		finish(matcher);

		assertThat(links(network).subList(0, 28)).containsOnly("A");
		assertThat(links(network).subList(32, 55)).containsOnly("left");
		assertThat(links(network)).doesNotContain("straight", "straight-back", "A-back", "left-back");
	}

	@Test
	void vehicleWaitingAtSignalStaysOnApproachLink() {
		// 정지선(x=300)에서 60초 기다렸다가 직진한다. 기다리는 동안 GPS 가 앞뒤로 6m, 옆으로 8m 흔들린다
		RoadNetwork network = new TestNetworks()
				.twoWay("A", 0, 0, 300, 0).twoWay("B", 300, 0, 600, 0).twoWay("cross", 300, 0, 300, 300).build();
		VehicleMatcher matcher = matcher(network, HmmParams.DEFAULT);
		Random random = new Random(1);

		for (int t = 0; t < 30; t++) {
			add(matcher, gps(t, 10 * t, 0, KMH, EAST));
		}
		for (int t = 30; t < 90; t++) {
			add(matcher, gps(t, 300 + random.nextGaussian() * 6, random.nextGaussian() * 8, 0, random.nextInt(360)));
		}
		for (int t = 90; t < 115; t++) {
			add(matcher, gps(t, 305 + 10 * (t - 90), 0, KMH, EAST));
		}
		finish(matcher);

		assertThat(links(network).subList(0, 90)).containsOnly("A");
		assertThat(links(network).subList(92, 115)).containsOnly("B");
	}

	@Test
	void stopInTheMiddleOfLinkIsNotPenalized() {
		// 정체로 링크 한가운데 서는 것은 흔한 일이다. 나란한 옆 도로로 밀려나면 안 된다
		RoadNetwork network = new TestNetworks().oneway("main", 0, 0, 1000, 0).oneway("side", 480, 25, 1400, 25).build();
		VehicleMatcher matcher = matcher(network, HmmParams.DEFAULT);
		for (int t = 0; t < 40; t++) {
			add(matcher, gps(t, 100 + 10 * t, 0, KMH, EAST));
		}
		for (int t = 40; t < 100; t++) {
			add(matcher, gps(t, 500, 10, 0, EAST));
		}
		finish(matcher);

		assertThat(links(network)).containsOnly("main");
	}

	@Test
	void reportsPlaceOnLink() {
		RoadNetwork network = new TestNetworks().oneway("A", 0, 0, 600, 0).build();
		VehicleMatcher matcher = matcher(network, HmmParams.DEFAULT);

		add(matcher, gps(0, 123, 7, KMH, EAST));
		finish(matcher);

		MatchedPoint point = results.get(0);
		assertThat(point.offset()).isCloseTo(123, within(0.1));
		assertThat(point.distance()).isCloseTo(7, within(0.1));
		assertThat(point.speedKmh()).isEqualTo(KMH);
		assertThat(point.late()).isFalse();
	}

	// ---- 언제 확정하는가 ----

	@Test
	void decidesEachPointOnceWhenLagHasPassed() {
		VehicleMatcher matcher = matcher(straightRoad(), HmmParams.DEFAULT);

		for (int t = 0; t < 60; t++) {
			List<MatchedPoint> decided = matcher.add(state, onRoad(t));
			assertThat(decided).extracting(MatchedPoint::tsMs).containsExactlyElementsOf(t < 30 ? List.of() : List.of((t - 30) * 1000L));
		}
		assertThat(matcher.flush(state)).extracting(MatchedPoint::tsMs)
				.containsExactlyElementsOf(LongStream.range(30, 60).map(t -> t * 1000).boxed().toList());
		assertThat(state.isSettled()).isTrue();
		assertThat(matcher.flush(state)).isEmpty();
	}

	@Test
	void continuesSameTrackAfterFlush() {
		RoadNetwork network = new TestNetworks().oneway("main", 0, 0, 1000, 0).oneway("side", 0, 30, 1000, 30).build();
		VehicleMatcher matcher = matcher(network, HmmParams.DEFAULT);

		for (int t = 0; t < 20; t++) {
			add(matcher, gps(t, 100 + 10 * t, 0, KMH, EAST));
		}
		results.addAll(matcher.flush(state)); // 잠깐 조용해서 마무리했는데
		for (int t = 40; t < 60; t++) {
			add(matcher, gps(t, 100 + 10 * t, 20, KMH, EAST)); // 옆 도로 가까이에서 다시 나타난다
		}
		finish(matcher);

		assertThat(links(network)).hasSize(40).containsOnly("main"); // 앞의 기억이 남아 있어 헷갈리지 않는다
		assertThat(events).isEmpty();
	}

	// ---- 끊김과 이상한 이동 ----

	@Test
	void shortDropoutDoesNotBreakTrack() {
		VehicleMatcher matcher = matcher(straightRoad(), HmmParams.DEFAULT);

		for (int t = 0; t < 60; t++) {
			if (t < 20 || t >= 45) {
				add(matcher, onRoad(t));
			}
		}
		finish(matcher);

		assertThat(results).hasSize(35);
		assertThat(events).isEmpty();
	}

	@Test
	void longGapStartsNewTrackAndDecidesEverythingBeforeIt() {
		VehicleMatcher matcher = matcher(straightRoad(), HmmParams.DEFAULT);
		for (int t = 0; t < 20; t++) {
			add(matcher, onRoad(t));
		}
		assertThat(results).isEmpty();

		add(matcher, onRoad(80.5)); // 61.5초 끊김

		assertThat(results).hasSize(20);
		assertThat(events).containsExactly(MatchEvent.RESTART_AFTER_GAP);
	}

	@Test
	void impossibleJumpStartsNewTrack() {
		RoadNetwork network = new TestNetworks().oneway("N", 0, 0, 0, 1000).oneway("S", 3000, 0, 3000, 1000).build();
		VehicleMatcher matcher = matcher(network, HmmParams.DEFAULT);

		add(matcher, gps(0, 0, 100, KMH, NORTH));
		add(matcher, gps(1, 0, 110, KMH, NORTH));
		add(matcher, gps(2, 3000, 120, KMH, NORTH)); // 1초 만에 3km. 두 도로는 이어져 있지도 않다
		finish(matcher);

		assertThat(links(network)).containsExactly("N", "N", "S");
		assertThat(events).containsExactly(MatchEvent.RESTART_NO_ROUTE);
	}

	@Test
	void jumpFasterThanAnyCarStartsNewTrackEvenIfRoadsAreConnected() {
		RoadNetwork network = new TestNetworks()
				.oneway("A", 0, 0, 1000, 0).oneway("ramp", 1000, 0, 1000, 200).oneway("B", 1000, 200, 0, 200).build();
		VehicleMatcher matcher = matcher(network, HmmParams.DEFAULT);

		add(matcher, gps(0, 490, 0, KMH, EAST));
		add(matcher, gps(1, 500, 0, KMH, EAST));
		add(matcher, gps(2, 500, 200, KMH, WEST)); // 길은 있지만 1,200m 를 1초에 갈 수는 없다
		finish(matcher);

		assertThat(links(network)).containsExactly("A", "A", "B");
		assertThat(events).containsExactly(MatchEvent.RESTART_NO_ROUTE);
	}

	@Test
	void leavingTheRoadNetworkStillDecidesEarlierPoints() {
		VehicleMatcher matcher = matcher(straightRoad(), HmmParams.DEFAULT);
		for (int t = 0; t < 5; t++) {
			add(matcher, onRoad(t));
		}

		for (int t = 5; t < 40; t++) {
			add(matcher, gps(t, 100 + 10 * t, 200, KMH, EAST)); // 대상 도로에서 200m 떨어진 곳
		}

		assertThat(results).hasSize(5);
		assertThat(events).hasSize(35).containsOnly(MatchEvent.NO_CANDIDATE);
	}

	// ---- 늦은 점과 중복 ----

	@Test
	void latePointWaitsForPathAndIsAttachedByTime() {
		RoadNetwork network = new TestNetworks().oneway("A", 0, 0, 300, 0).oneway("B", 300, 0, 600, 0).build();
		VehicleMatcher matcher = matcher(network, HmmParams.DEFAULT);

		for (int t = 0; t < 50; t++) {
			if (t != 10) {
				add(matcher, gps(t, 10 * t, 0, KMH, EAST));
			}
			if (t == 25) {
				add(matcher, gps(10, 100, 0, KMH, EAST)); // 15초 늦게 온 점. 아직 그 시각의 경로가 확정되지 않았다
				assertThat(results).isEmpty();
			}
		}

		assertThat(results).filteredOn(MatchedPoint::late).singleElement().satisfies(late -> {
			assertThat(late.tsMs()).isEqualTo(10_000);
			assertThat(network.link(late.link()).id()).isEqualTo("A");
			assertThat(late.offset()).isCloseTo(100, within(0.1));
		});
	}

	@Test
	void latePointAtLinkBoundaryGoesToTheCloserOfTheTwoLinks() {
		RoadNetwork network = new TestNetworks().oneway("A", 0, 0, 305, 0).oneway("B", 305, 0, 305, 300).build();
		VehicleMatcher matcher = matcher(network, HmmParams.DEFAULT);
		for (int t = 0; t < 30; t++) {
			add(matcher, gps(t, 5 + 10 * t, 0, KMH, EAST));
		}
		for (int t = 32; t < 80; t++) { // 30, 31초의 점이 늦는다
			add(matcher, gps(t, 305, Math.min(300, 10 * (t - 30.5)), KMH, NORTH));
		}
		results.clear();

		add(matcher, gps(31, 306, 12, KMH, NORTH));

		assertThat(results).singleElement().satisfies(late -> assertThat(network.link(late.link()).id()).isEqualTo("B"));
	}

	@Test
	void duplicatesAreDroppedWhereverTheOriginalIs() {
		VehicleMatcher matcher = matcher(straightRoad(), HmmParams.DEFAULT);
		for (int t = 0; t < 50; t++) {
			if (t != 45) {
				add(matcher, onRoad(t));
			}
		}
		add(matcher, onRoad(45)); // 늦게 온 점: 경로가 확정되기를 기다린다
		assertThat(events).isEmpty();

		add(matcher, onRoad(3)); // 이미 확정한 점
		add(matcher, onRoad(40)); // 확정을 기다리는 점
		add(matcher, onRoad(49)); // 마지막 점
		add(matcher, onRoad(45)); // 기다리는 늦은 점
		finish(matcher);

		assertThat(events).hasSize(4).containsOnly(MatchEvent.DUPLICATE);
		assertThat(results).hasSize(50).extracting(MatchedPoint::tsMs).doesNotHaveDuplicates();
	}

	@Test
	void pointsLaterThanTheLimitAreDropped() {
		VehicleMatcher matcher = matcher(straightRoad(), HmmParams.DEFAULT);
		add(matcher, onRoad(0));
		add(matcher, onRoad(200)); // 기준은 이 차량이 보낸 가장 최근 점이다
		events.clear();

		add(matcher, onRoad(19)); // 181초 늦음
		add(matcher, onRoad(21)); // 179초 늦음

		assertThat(events).containsExactly(MatchEvent.TOO_LATE);
	}

	// ---- 무엇이 들어와도 ----

	@Test
	void everyPointIsEitherMatchedOnceOrCounted() {
		RoadNetwork network = new TestNetworks()
				.twoWay("A", 0, 0, 300, 0).twoWay("B", 300, 0, 600, 0).twoWay("C", 300, 0, 300, 300)
				.oneway("far", 5000, 0, 5000, 500).build();
		for (int seed = 0; seed < 200; seed++) {
			Random random = new Random(seed);
			VehicleMatcher matcher = matcher(network, HmmParams.DEFAULT);
			VehicleState vehicle = new VehicleState();
			events.clear();
			List<MatchedPoint> out = new ArrayList<>();
			int input = 300;
			double t = 0;
			for (int i = 0; i < input; i++) {
				t += random.nextInt(20) == 0 ? random.nextInt(200) : 1; // 가끔 길게 끊긴다
				double when = random.nextInt(5) == 0 ? t - random.nextInt(250) : t; // 가끔 늦거나 겹친다
				double x = random.nextInt(30) == 0 ? 5000 : random.nextDouble() * 700 - 50; // 가끔 먼 곳에 찍힌다
				out.addAll(matcher.add(vehicle, gps(when, x, random.nextDouble() * 200 - 50, random.nextDouble() * 120, random.nextDouble() * 360)));
				if (random.nextInt(50) == 0) {
					out.addAll(matcher.flush(vehicle));
				}
			}
			out.addAll(matcher.flush(vehicle));

			long dropped = events.stream().filter(e -> e.compareTo(MatchEvent.NO_CANDIDATE) <= 0).count();
			assertThat(out.size() + dropped).as("seed %d", seed).isEqualTo(input);
			assertThat(out).allSatisfy(p -> {
				assertThat(p.distance()).isLessThanOrEqualTo(50.001);
				assertThat(p.offset()).isBetween(0.0, network.link(p.link()).length() + 0.001);
			});
		}
	}

	private VehicleMatcher matcher(RoadNetwork network, HmmParams params) {
		return new VehicleMatcher(network, params, Timing.DEFAULT, events::add);
	}

	private static RoadNetwork straightRoad() {
		return new TestNetworks().oneway("A", 0, 0, 3000, 0).build();
	}

	private static GpsPoint onRoad(double seconds) {
		return gps(seconds, 100 + 10 * seconds, 3, KMH, EAST);
	}

	private void add(VehicleMatcher matcher, GpsPoint point) {
		results.addAll(matcher.add(state, point));
	}

	private void finish(VehicleMatcher matcher) {
		results.addAll(matcher.flush(state));
	}

	private List<String> links(RoadNetwork network) {
		return results.stream().map(p -> network.link(p.link()).id()).toList();
	}
}
