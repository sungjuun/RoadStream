package io.roadstream.matcher.hmm;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.roadstream.matcher.SampleData;
import io.roadstream.matcher.eval.Dataset.Observation;
import io.roadstream.matcher.hmm.VehicleMatcher.Timing;

class VehicleStateCodecTest {

	final VehicleStateCodec codec = new VehicleStateCodec(SampleData.NETWORK.fingerprint());
	final VehicleMatcher matcher = new VehicleMatcher(SampleData.NETWORK, HmmParams.DEFAULT, Timing.DEFAULT, event -> {
	});

	@Test
	void savingAndRestoringAfterEveryPointDoesNotChangeTheResult() {
		int largest = 0;
		for (String vehicleId : List.of("V0001", "V0002", "V0003")) {
			VehicleState kept = new VehicleState();
			VehicleState restored = new VehicleState();
			List<MatchedPoint> expected = new ArrayList<>();
			List<MatchedPoint> actual = new ArrayList<>();
			for (Observation o : SampleData.DATA.observations()) {
				if (o.vehicleId().equals(vehicleId)) {
					expected.addAll(matcher.add(kept, o.gps()));
					actual.addAll(matcher.add(restored, o.gps()));
					byte[] saved = codec.write(restored);
					largest = Math.max(largest, saved.length);
					restored = codec.read(saved);
				}
			}
			expected.addAll(matcher.flush(kept));
			actual.addAll(matcher.flush(restored));

			assertThat(actual).hasSizeGreaterThan(500).isEqualTo(expected);
		}
		assertThat(largest).as("차량 한 대의 상태 크기(바이트). 평균은 약 5,000").isLessThan(20_000);
	}

	@Test
	void brokenDeviceCannotGrowTheStateWithoutBound() {
		VehicleState state = new VehicleState();
		GpsPoint first = SampleData.DATA.observations().get(0).gps();

		for (int ms = 0; ms < 60_000; ms++) { // 1ms 마다 한 점씩, 순서도 뒤섞어 보낸다
			long tsMs = first.tsMs() + (ms % 2 == 0 ? ms : 60_000 - ms);
			matcher.add(state, new GpsPoint(tsMs, first.lon(), first.lat(), 0, 0));
		}

		assertThat(codec.write(state).length).isLessThan(100_000); // Kafka 메시지 한도(1MB)보다 충분히 작다
	}

	@Test
	void emptyStateSurvives() {
		VehicleState restored = codec.read(codec.write(new VehicleState()));

		assertThat(restored.isSettled()).isTrue();
		assertThat(matcher.add(restored, SampleData.DATA.observations().get(0).gps())).isEmpty();
	}

	@Test
	void stateFromAnotherNetworkIsRejected() {
		byte[] saved = new VehicleStateCodec(SampleData.NETWORK.fingerprint() + 1).write(new VehicleState());

		assertThat(codec.read(saved)).isNull();
	}

	@Test
	void stateInUnknownFormatIsRejected() {
		byte[] saved = codec.write(new VehicleState());
		saved[0] = 99;

		assertThat(codec.read(saved)).isNull();
	}
}
