package io.roadstream.matcher.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.roadstream.matcher.TestNetworks;
import io.roadstream.matcher.eval.Dataset.Observation;
import io.roadstream.matcher.network.RoadNetwork;

/** 채점기가 틀리면 모든 측정값이 틀리므로, 손으로 셀 수 있는 작은 예로 확인한다. */
class AccuracyTest {

	final RoadNetwork network = new TestNetworks()
			.twoWay("A", 0, 0, 300, 0)
			.twoWay("B", 300, 0, 600, 0)
			.build();
	final int a = index("A");
	final int aBack = index("A-back");
	final int b = index("B");

	@Test
	void countsEachKindOfMistake() {
		// 10초 간격으로 A 를 5점 지난 뒤 B 를 5점 지난다. 6번째(B 진입 10m)만 서 있다.
		List<Observation> truth = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			truth.add(observation(i, a, 50 + 50 * i, 18));
		}
		truth.add(observation(5, b, 10, 0));
		for (int i = 6; i < 10; i++) {
			truth.add(observation(i, b, 10 + 50 * (i - 5), 18));
		}
		int[] matched = {a, aBack, a, a, a, a, b, b, b, Accuracy.UNMATCHED};
		//                  반대 방향       경계 바로 앞 링크로 붙임   매칭 실패

		Accuracy accuracy = Accuracy.of(new Dataset(truth), network, matched);

		assertThat(accuracy.all()).isCloseTo(70, within(1e-9)); // 10점 중 7점
		assertThat(accuracy.moving()).isCloseTo(100.0 * 7 / 9, within(1e-9));
		assertThat(accuracy.stopped()).isZero();
		assertThat(accuracy.opposite()).isCloseTo(10, within(1e-9));
		assertThat(accuracy.boundary()).isCloseTo(80, within(1e-9)); // B 진입 10m 지점을 A 로 붙인 것은 봐준다
		assertThat(accuracy.falsePass()).isCloseTo(25, within(1e-9)); // A, A-back, A, B 중 A-back 만 가짜
		assertThat(accuracy.missed()).isZero();
	}

	@Test
	void missedLinkIsCounted() {
		List<Observation> truth = List.of(observation(0, a, 100, 18), observation(10, b, 100, 18));

		Accuracy accuracy = Accuracy.of(new Dataset(truth), network, new int[] {a, a});

		assertThat(accuracy.missed()).isCloseTo(50, within(1e-9));
		assertThat(accuracy.boundary()).isCloseTo(50, within(1e-9)); // 경계에서 100m 떨어져 있어 봐주지 않는다
	}

	private static Observation observation(int step, int link, double offset, double speedKmh) {
		return new Observation("V1", TestNetworks.gps(10 * step, 0, 0, speedKmh, 90), link, offset, speedKmh, 0);
	}

	private int index(String id) {
		return network.links().stream().filter(l -> l.id().equals(id)).findFirst().orElseThrow().index();
	}
}
