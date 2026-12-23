package io.roadstream.matcher.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import io.roadstream.matcher.SampleData;

/** 표본이 온전히 읽히는지, 기준선이 알고 있는 수준인지 확인한다. HMM 의 정확도는 이 기준선과 비교한다. */
class SampleDataTest {

	@Test
	void readsNetworkAndPairsEveryGpsPointWithTruth() {
		assertThat(SampleData.NETWORK.links()).hasSize(774);
		assertThat(Arrays.stream(Accuracy.oppositeLinks(SampleData.NETWORK)).filter(i -> i != Accuracy.UNMATCHED)).hasSize(376);
		assertThat(SampleData.DATA.observations()).hasSize(11_635);
		assertThat(SampleData.DATA.observations()).filteredOn(o -> o.delaySeconds() > 0).hasSize(106);
	}

	@Test
	void headingFixesMostOppositeDirectionMistakes() {
		Accuracy nearest = Accuracy.of(SampleData.DATA, SampleData.NETWORK, Baselines.NEAREST.match(SampleData.DATA, SampleData.NETWORK));
		Accuracy heading = Accuracy.of(SampleData.DATA, SampleData.NETWORK,
				Baselines.NEAREST_WITH_HEADING.match(SampleData.DATA, SampleData.NETWORK));

		assertThat(nearest.all()).isBetween(45.0, 60.0);
		assertThat(heading.all()).isBetween(60.0, 75.0);
		assertThat(heading.opposite()).isLessThan(nearest.opposite() / 2);
	}
}
