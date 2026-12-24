package io.roadstream.aggregator.eval;

import java.util.Locale;
import java.util.Map;

import io.roadstream.aggregator.eval.RoadLinks.Link;
import io.roadstream.aggregator.eval.Truth.Travel;
import io.roadstream.aggregator.speed.LinkWindow;

/**
 * 추정한 대표속도를 참값과 대조한 값. 링크 하나의 5분 구간 하나를 한 건으로 센다.
 * 따로 잰 것끼리 더할 수 있게 평균이 아니라 합과 건수를 들고 있다.
 *
 * @param windows       참값이 있는 건수
 * @param found         그중 추정값도 나온 건수
 * @param errorSum      |추정 - 참값| 의 합(km/h)
 * @param differenceSum (추정 - 참값) 의 합(km/h)
 * @param sameLevels    소통 등급(지도 색)이 참값과 같은 건수
 */
record Score(int windows, int found, double errorSum, double differenceSum, int sameLevels) {

	static final Score NONE = new Score(0, 0, 0, 0, 0);

	static Score of(Map<LinkWindow, Travel> truth, Map<LinkWindow, Double> estimated, RoadLinks links) {
		int found = 0;
		double errorSum = 0;
		double differenceSum = 0;
		int sameLevels = 0;
		for (Map.Entry<LinkWindow, Travel> entry : truth.entrySet()) {
			Double speed = estimated.get(entry.getKey());
			if (speed == null) {
				continue;
			}
			double actual = entry.getValue().speedKmh();
			found++;
			errorSum += Math.abs(speed - actual);
			differenceSum += speed - actual;
			Link link = links.get(entry.getKey().linkId());
			sameLevels += CongestionLevel.of(link, speed) == CongestionLevel.of(link, actual) ? 1 : 0;
		}
		return new Score(truth.size(), found, errorSum, differenceSum, sameLevels);
	}

	Score plus(Score other) {
		return new Score(windows + other.windows, found + other.found, errorSum + other.errorSum, differenceSum + other.differenceSum,
				sameLevels + other.sameLevels);
	}

	/** 참값이 있는 것 중 추정값도 나온 비율(%). */
	double covered() {
		return 100.0 * found / windows;
	}

	/** 평균 오차(km/h). */
	double error() {
		return errorSum / found;
	}

	/** 치우침(km/h). 음수면 실제보다 느리게 낸다. */
	double bias() {
		return differenceSum / found;
	}

	/** 등급 일치(%). */
	double sameLevel() {
		return 100.0 * sameLevels / found;
	}

	/** 표의 한 줄. */
	String row(String name) {
		return String.format(Locale.ROOT, "| %s | %,d | %.1f%% | %.2f | %+.2f | %.1f%% |", name, windows, covered(), error(), bias(), sameLevel());
	}

	static String header(String first) {
		return "| " + first + " | 링크×구간 | 값이 나온 비율 | 평균 오차(km/h) | 치우침(km/h) | 등급 일치 |\n|---|---|---|---|---|---|";
	}
}
