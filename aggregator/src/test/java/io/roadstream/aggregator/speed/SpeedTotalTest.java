package io.roadstream.aggregator.speed;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

class SpeedTotalTest {

	final SpeedTotal total = new SpeedTotal();

	@Test
	void speedIsDistanceOverTime() {
		// 100m 링크를 한 대는 36km/h(10초), 다른 한 대는 18km/h(20초)로 지났다. 200m ÷ 30초 = 24km/h
		add("FAST", 36, 10);
		add("SLOW", 18, 20);

		assertThat(total.speedKmh()).isEqualTo(24.0);
		assertThat(total.points()).isEqualTo(30);
		assertThat(total.vehicles()).isEqualTo(2);
	}

	@Test
	void waitingAtTheSignalCounts() {
		add("V1", 40, 10);
		add("V1", 0, 30);

		assertThat(total.speedKmh()).isEqualTo(10.0);
	}

	@Test
	void countsPointsWhereTheVehicleStood() {
		add("V1", 0, 30);
		add("V1", 4.9, 2); // 멈춰 있어도 GPS 가 재는 속도는 조금 흔들린다
		add("V1", 5, 1);
		add("V1", 40, 10);

		assertThat(total.stopped()).isEqualTo(32);
		assertThat(total.points()).isEqualTo(43);
	}

	@Test
	void speedIsRoundedToOneDecimal() {
		add("V1", 10, 1);
		add("V1", 10.1, 2);

		assertThat(total.speedKmh()).isEqualTo(10.1); // 10.0666…
	}

	@Test
	void orderOfPointsDoesNotMatter() {
		Random random = new Random(1);
		List<Double> speeds = new ArrayList<>(random.doubles(5000, 0, 90).boxed().toList());
		speeds.forEach(speed -> total.add("V1", speed));

		for (int i = 0; i < 20; i++) {
			Collections.shuffle(speeds, random);
			SpeedTotal shuffled = new SpeedTotal();
			speeds.forEach(speed -> shuffled.add("V1", speed));
			assertThat(shuffled.toBytes()).isEqualTo(total.toBytes());
		}
	}

	@Test
	void eachVehicleIsCountedOnce() {
		for (int lap = 0; lap < 3; lap++) {
			for (int vehicle = 0; vehicle < 2000; vehicle++) {
				total.add("V%04d".formatted(vehicle), 30);
			}
		}

		assertThat(total.vehicles()).isEqualTo(2000);
		assertThat(total.points()).isEqualTo(6000);
	}

	@Test
	void tellsWhetherPointsCameAfterPublishing() {
		add("V1", 30, 3);
		assertThat(total.hasNewPoints()).isTrue();
		assertThat(total.wasPublished()).isFalse();

		total.markPublished();
		assertThat(total.hasNewPoints()).isFalse();
		assertThat(total.wasPublished()).isTrue();

		add("V1", 20, 1); // 늦게 온 점
		assertThat(total.hasNewPoints()).isTrue();
		assertThat(total.speedKmh()).isEqualTo(27.5);
	}

	@Test
	void restoredTotalContinuesWhereItStopped() {
		add("V1", 31.7, 3);
		add("V2", 0, 2);
		total.markPublished();
		add("V3", 50, 1);

		SpeedTotal restored = SpeedTotal.fromBytes(total.toBytes());
		assertThat(restored.toBytes()).isEqualTo(total.toBytes());
		assertThat(restored.hasNewPoints()).isTrue();
		assertThat(restored.speedKmh()).isEqualTo(total.speedKmh());

		restored.add("V2", 0);
		assertThat(restored.vehicles()).isEqualTo(3); // 되살린 뒤에도 V2 를 다시 세지 않는다
		assertThat(restored.points()).isEqualTo(7);
		assertThat(restored.stopped()).isEqualTo(3);
	}

	@Test
	void otherFormatsCannotBeContinued() {
		byte[] bytes = total.toBytes();
		for (byte format : new byte[] {1, 99}) { // 1: 선 점을 세지 않던 때의 합계
			bytes[0] = format;
			assertThat(SpeedTotal.fromBytes(bytes)).isNull();
		}
	}

	private void add(String vehicle, double speedKmh, int points) {
		for (int i = 0; i < points; i++) {
			total.add(vehicle, speedKmh);
		}
	}
}
