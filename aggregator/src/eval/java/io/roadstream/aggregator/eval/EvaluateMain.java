package io.roadstream.aggregator.eval;

import java.io.IOException;
import java.nio.file.Path;
import java.util.DoubleSummaryStatistics;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import io.roadstream.aggregator.eval.RoadLinks.Link;
import io.roadstream.aggregator.eval.Truth.Travel;
import io.roadstream.aggregator.speed.LinkWindow;

/** 시뮬레이터 정답과 대조해 대표속도의 오차 표를 출력한다. 실행: ./gradlew evaluate */
public final class EvaluateMain {

	private static final int[] WAIT_SECONDS = {30, 45, 60, 90, 120};

	private final RoadLinks links;
	private final Map<LinkWindow, Travel> truth;
	private final Map<LinkWindow, List<MatchedPoint>> points;

	private EvaluateMain(RoadLinks links, Map<LinkWindow, Travel> truth, Map<LinkWindow, List<MatchedPoint>> points) {
		this.links = links;
		this.truth = truth;
		this.points = points;
	}

	public static void main(String[] args) throws IOException {
		RoadLinks links = RoadLinks.read(Path.of(args[0]));
		Path folder = Path.of(args[1]);
		List<MatchedPoint> points = MatchedPoint.read(folder.resolve("matched.jsonl"));
		System.out.printf("링크 %,d개, 매칭된 점 %,d개 (%s)%n%n", links.all().size(), points.size(), folder);
		new EvaluateMain(links, Truth.read(folder.resolve("truth.jsonl"), links), MatchedPoint.byWindow(points)).run();
	}

	private void run() {
		System.out.println(Score.header("대표속도 식"));
		for (SpeedFormula formula : SpeedFormula.values()) {
			System.out.println(Score.of(truth, estimate(formula), links).row(formula.label));
		}

		System.out.println("\n" + Score.header("링크 길이 (" + SpeedFormula.POINT_MEAN.label + ")"));
		lengthRow("30m 미만", link -> link.lengthM() < 30);
		lengthRow("30~100m", link -> link.lengthM() >= 30 && link.lengthM() < 100);
		lengthRow("100~300m", link -> link.lengthM() >= 100 && link.lengthM() < 300);
		lengthRow("300m 이상", link -> link.lengthM() >= 300);

		waitTable();
		phantoms();
	}

	private Map<LinkWindow, Double> estimate(SpeedFormula formula) {
		Map<LinkWindow, Double> speeds = new HashMap<>();
		points.forEach((window, list) -> {
			double speed = formula.speedKmh(list);
			if (!Double.isNaN(speed)) {
				speeds.put(window, speed);
			}
		});
		return speeds;
	}

	private void lengthRow(String name, Predicate<Link> condition) {
		Map<LinkWindow, Travel> some = truth.entrySet().stream().filter(e -> condition.test(links.get(e.getKey().linkId())))
				.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
		System.out.println(Score.of(some, estimate(SpeedFormula.POINT_MEAN), links).row(name));
	}

	/** 구간이 끝나고 얼마나 기다렸다가 공개해야 하는가. 마지막 구간은 기록이 끊긴 뒤라 기다린 시간을 알 수 없어 뺀다. */
	private void waitTable() {
		long last = points.keySet().stream().mapToLong(LinkWindow::startMs).max().orElseThrow();
		List<LinkWindow> windows = points.keySet().stream().filter(w -> w.startMs() < last).toList();
		long periods = windows.stream().mapToLong(LinkWindow::startMs).distinct().count();
		System.out.println("\n| 구간이 끝나고 기다린 시간 | 그때까지 못 온 점 | 나중에 값이 바뀐 링크 (구간마다) | 바뀐 폭 평균 / 최대(km/h) |\n|---|---|---|---|");
		for (int wait : WAIT_SECONDS) {
			int all = 0;
			int missing = 0;
			int changed = 0;
			DoubleSummaryStatistics difference = new DoubleSummaryStatistics();
			for (LinkWindow window : windows) {
				List<MatchedPoint> inTime = points.get(window).stream().filter(p -> p.matchedTsMs() <= window.endMs() + wait * 1000L).toList();
				all += points.get(window).size();
				missing += points.get(window).size() - inTime.size();
				changed += inTime.size() < points.get(window).size() ? 1 : 0;
				if (!inTime.isEmpty() && inTime.size() < points.get(window).size()) {
					difference.accept(Math.abs(SpeedFormula.POINT_MEAN.speedKmh(points.get(window)) - SpeedFormula.POINT_MEAN.speedKmh(inTime)));
				}
			}
			System.out.printf(Locale.ROOT, "| %d초 | %.3f%% | %.1f개 | %.2f / %.2f |%n", wait, 100.0 * missing / all, 1.0 * changed / periods,
					difference.getAverage(), Math.max(0, difference.getMax()));
		}
	}

	/** 맵매칭이 틀려서, 아무 차도 지나지 않은 링크에 값이 나온 경우. */
	private void phantoms() {
		List<LinkWindow> phantoms = points.keySet().stream().filter(w -> !truth.containsKey(w)).toList();
		long single = phantoms.stream().filter(w -> points.get(w).stream().map(MatchedPoint::vehicleId).distinct().count() == 1).count();
		System.out.printf(Locale.ROOT, "%n값이 나온 링크×구간 %,d건 중 실제로는 차가 지나지 않은 것 %,d건 (%.1f%%), 그중 차량 1대로 낸 값 %,d건%n",
				points.size(), phantoms.size(), 100.0 * phantoms.size() / points.size(), single);
	}
}
