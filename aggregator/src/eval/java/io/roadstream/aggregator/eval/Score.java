package io.roadstream.aggregator.eval;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.roadstream.aggregator.eval.RoadLinks.Link;
import io.roadstream.aggregator.eval.Truth.Travel;
import io.roadstream.aggregator.speed.LinkWindow;

/**
 * 추정한 대표속도를 참값과 대조한 값. 링크 하나의 5분 구간 하나를 한 건으로 센다.
 *
 * @param windows   참값이 있는 건수
 * @param covered   그중 추정값도 나온 비율(%)
 * @param error     |추정 - 참값| 의 평균(km/h)
 * @param bias      (추정 - 참값) 의 평균(km/h). 음수면 실제보다 느리게 낸다
 * @param sameLevel 소통 등급(지도 색)이 참값과 같은 비율(%)
 */
record Score(int windows, double covered, double error, double bias, double sameLevel) {

	static Score of(Map<LinkWindow, Travel> truth, Map<LinkWindow, Double> estimated, RoadLinks links) {
		List<LinkWindow> both = truth.keySet().stream().filter(estimated::containsKey).toList();
		double error = 0;
		double bias = 0;
		int sameLevel = 0;
		for (LinkWindow window : both) {
			double actual = truth.get(window).speedKmh();
			double found = estimated.get(window);
			error += Math.abs(found - actual);
			bias += found - actual;
			Link link = links.get(window.linkId());
			sameLevel += CongestionLevel.of(link, found) == CongestionLevel.of(link, actual) ? 1 : 0;
		}
		return new Score(truth.size(), 100.0 * both.size() / truth.size(), error / both.size(), bias / both.size(),
				100.0 * sameLevel / both.size());
	}

	/** 표의 한 줄. */
	String row(String name) {
		return String.format(Locale.ROOT, "| %s | %,d | %.1f%% | %.2f | %+.2f | %.1f%% |", name, windows, covered, error, bias, sameLevel);
	}

	static String header(String first) {
		return "| " + first + " | 링크×구간 | 값이 나온 비율 | 평균 오차(km/h) | 치우침(km/h) | 등급 일치 |\n|---|---|---|---|---|---|";
	}
}
