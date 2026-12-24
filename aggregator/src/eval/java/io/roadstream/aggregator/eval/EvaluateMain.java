package io.roadstream.aggregator.eval;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.DoubleSummaryStatistics;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import io.roadstream.aggregator.eval.RoadLinks.Link;
import io.roadstream.aggregator.eval.Truth.Travel;
import io.roadstream.aggregator.speed.LinkWindow;
import io.roadstream.aggregator.speed.SpeedEstimator;
import io.roadstream.aggregator.speed.SpeedTotal;

/**
 * 시뮬레이터 정답과 대조해 대표속도의 오차 표를 출력한다. 실행: ./gradlew evaluate
 *
 * <p>차량 수를 주면(-Pvehicles=100) 그만큼의 차량이 보낸 점만으로 낸 값을 전체 차량의 참값과 비교한다.
 * 도로 위의 차 가운데 일부만 GPS 를 보내는 실제 상황에 가깝다. 이때는 신호에 서 있던 시간을 앞 구간에서 빌려 공개하므로(ADR 0026),
 * 잰 값과 빌린 뒤의 값을 나란히 낸다. 어느 100대인지에 따라 결과가 조금씩 다르므로, -Pgroups=10 을 더하면 100대씩 10조를 따로 재서 합친다.
 */
public final class EvaluateMain {

	private static final int[] WAIT_SECONDS = {30, 45, 60, 90, 120};

	/**
	 * GPS 를 보내는 차량 한 조. 합계와 속도는 운영과 같은 코드로 낸다.
	 *
	 * @param measured  구간의 점만으로 잰 속도
	 * @param published 공개하는 속도. 점이 모자라면 앞 구간에서 빌린다
	 * @param onTruth   점을 모두 실제로 있던 링크에 붙였다면 나왔을 속도
	 */
	private record Group(Map<LinkWindow, List<MatchedPoint>> points, Map<LinkWindow, SpeedTotal> totals, Map<LinkWindow, Double> measured,
			Map<LinkWindow, Double> published, Map<LinkWindow, Double> onTruth) {

		static Group of(List<MatchedPoint> points, Truth truth, SpeedEstimator estimator) {
			Map<LinkWindow, List<MatchedPoint>> byWindow = MatchedPoint.byWindow(points);
			Map<LinkWindow, SpeedTotal> totals = new HashMap<>();
			byWindow.forEach((window, list) -> totals.put(window, MatchedPoint.total(list)));
			Map<LinkWindow, Double> measured = new HashMap<>();
			Map<LinkWindow, Double> published = new HashMap<>();
			totals.forEach((window, total) -> {
				measured.put(window, total.speedKmh());
				published.put(window, estimator.speedKmh(window, totals::get));
			});
			return new Group(byWindow, totals, measured, published, estimate(SpeedFormula.POINT_MEAN,
					MatchedPoint.byWindow(points.stream().map(p -> p.onLink(truth.linkAt(p.vehicleId(), p.tsMs()))).toList())));
		}
	}

	private final RoadLinks links;
	private final Map<LinkWindow, Travel> truth;
	private final Set<LinkWindow> jamOnset;
	private final boolean borrows; // 일부 차량만 GPS 를 보내 앞 구간에서 빌리는가
	private final List<Group> groups = new ArrayList<>();

	private EvaluateMain(RoadLinks links, Map<LinkWindow, Travel> truth, Set<LinkWindow> jamOnset, boolean borrows) {
		this.links = links;
		this.truth = truth;
		this.jamOnset = jamOnset;
		this.borrows = borrows;
	}

	/** @param args 도로망, 데이터 폴더, [한 조의 차량 수], [조의 수] */
	public static void main(String[] args) throws IOException {
		RoadLinks links = RoadLinks.read(Path.of(args[0]));
		Path folder = Path.of(args[1]);
		List<MatchedPoint> points = MatchedPoint.read(folder.resolve("matched.jsonl"));
		List<String> vehicles = points.stream().map(MatchedPoint::vehicleId).distinct().sorted().toList();
		int size = args.length > 2 ? Integer.parseInt(args[2]) : vehicles.size();
		int groups = args.length > 3 ? Integer.parseInt(args[3]) : 1;
		double probeShare = (double) size / vehicles.size();
		if (probeShare < 1) {
			System.out.printf(groups > 1 ? "차량 %,d대 중 %,d대씩 %d조가 보낸 점을 따로 재서 합친다%n" : "차량 %,d대 중 %,d대가 보낸 점만 쓴다%n",
					vehicles.size(), size, groups);
			System.out.printf(Locale.ROOT, "\"빌린 뒤\"는 보내는 차의 비율을 %.2f 로 두고 공개하는 값이다%n", probeShare);
		}
		Truth truth = Truth.read(folder.resolve("truth.jsonl"), links);
		SpeedEstimator estimator = new SpeedEstimator(probeShare);
		EvaluateMain evaluation = new EvaluateMain(links, truth.travels(), JamOnset.read(folder.resolve("run_meta.json")), probeShare < 1);
		int used = 0;
		for (int i = 0; i < groups; i++) {
			Set<String> some = Set.copyOf(vehicles.subList(i * size, (i + 1) * size));
			List<MatchedPoint> sent = points.stream().filter(p -> some.contains(p.vehicleId())).toList();
			used += sent.size();
			evaluation.groups.add(Group.of(sent, truth, estimator));
		}
		System.out.printf("링크 %,d개, 매칭된 점 %,d개 (%s)%n%n", links.all().size(), used, folder);
		evaluation.run();
	}

	private void run() {
		System.out.println(Score.header("대표속도 식"));
		for (SpeedFormula formula : SpeedFormula.values()) {
			row(formula.label, group -> estimate(formula, group.points()), (group, window) -> true);
		}
		row("참고: 맵매칭이 완벽할 때의 산술평균", Group::onTruth, (group, window) -> true);
		if (borrows) {
			row("**산술평균에서 빌린 뒤**", Group::published, (group, window) -> true);
		}
		changed();
		if (groups.size() > 1) {
			spread("산술평균", Group::measured);
			if (borrows) {
				spread("빌린 뒤", Group::published);
			}
		}

		System.out.println("\n" + Score.header("링크 길이"));
		linkRow("30m 미만", link -> link.lengthM() < 30);
		linkRow("30~100m", link -> link.lengthM() >= 30 && link.lengthM() < 100);
		linkRow("100~300m", link -> link.lengthM() >= 100 && link.lengthM() < 300);
		linkRow("300m 이상", link -> link.lengthM() >= 300);

		System.out.println("\n" + Score.header("도로 종류"));
		for (RoadType type : RoadType.values()) {
			linkRow(type.label, link -> RoadType.of(link) == type);
		}

		System.out.println("\n" + Score.header("값을 낸 차량 수"));
		vehiclesRow("1대", n -> n == 1);
		vehiclesRow("2대", n -> n == 2);
		vehiclesRow("3~4대", n -> n == 3 || n == 4);
		vehiclesRow("5대 이상", n -> n >= 5);

		if (truth.keySet().stream().anyMatch(jamOnset::contains)) {
			System.out.println("\n" + Score.header("막히기 시작한 20분"));
			for (RoadType type : RoadType.values()) {
				rows(type.label, (group, window) -> jamOnset.contains(window) && RoadType.of(links.get(window.linkId())) == type);
			}
		}

		waitTable();
		phantoms();
	}

	private static Map<LinkWindow, Double> estimate(SpeedFormula formula, Map<LinkWindow, List<MatchedPoint>> points) {
		Map<LinkWindow, Double> speeds = new HashMap<>();
		points.forEach((window, list) -> {
			double speed = formula.speedKmh(list);
			if (!Double.isNaN(speed)) {
				speeds.put(window, speed);
			}
		});
		return speeds;
	}

	private void linkRow(String name, Predicate<Link> condition) {
		rows(name, (group, window) -> condition.test(links.get(window.linkId())));
	}

	private void vehiclesRow(String name, IntPredicate condition) {
		rows(name, (group, window) -> group.totals().containsKey(window) && condition.test(group.totals().get(window).vehicles()));
	}

	/** 잰 값의 한 줄. 앞 구간에서 빌릴 때는 그 아래에 빌린 뒤의 값도 낸다. */
	private void rows(String name, BiPredicate<Group, LinkWindow> condition) {
		row(name, Group::measured, condition);
		if (borrows) {
			row(name + ", 빌린 뒤", Group::published, condition);
		}
	}

	/** 조건에 맞는 링크×구간만 조마다 재서 합친 한 줄. 하나도 없으면 줄을 내지 않는다. */
	private void row(String name, Function<Group, Map<LinkWindow, Double>> speeds, BiPredicate<Group, LinkWindow> condition) {
		Score score = Score.NONE;
		for (Group group : groups) {
			Map<LinkWindow, Travel> some = truth.entrySet().stream().filter(entry -> condition.test(group, entry.getKey()))
					.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
			score = score.plus(Score.of(some, speeds.apply(group), links));
		}
		if (score.found() > 0) {
			System.out.println(score.row(name));
		}
	}

	/** 빌려서 달라진 값의 수. 모든 차가 보내면 하나도 없어야 한다. */
	private void changed() {
		long all = groups.stream().mapToLong(group -> group.measured().size()).sum();
		long changed = groups.stream().mapToLong(group -> group.measured().entrySet().stream()
				.filter(entry -> !entry.getValue().equals(group.published().get(entry.getKey()))).count()).sum();
		System.out.printf("%n공개하는 값이 점 속도의 산술평균과 다른 링크×구간: %,d건 중 %,d건%n", all, changed);
	}

	/** 어느 차량이 보내느냐에 따라 결과가 얼마나 달라지는가. */
	private void spread(String name, Function<Group, Map<LinkWindow, Double>> speeds) {
		DoubleSummaryStatistics error = new DoubleSummaryStatistics();
		DoubleSummaryStatistics sameLevel = new DoubleSummaryStatistics();
		for (Group group : groups) {
			Score score = Score.of(truth, speeds.apply(group), links);
			error.accept(score.error());
			sameLevel.accept(score.sameLevel());
		}
		System.out.printf(Locale.ROOT, "조마다 보면 %s: 평균 오차 %.2f~%.2fkm/h, 등급 일치 %.1f~%.1f%%%n", name, error.getMin(), error.getMax(),
				sameLevel.getMin(), sameLevel.getMax());
	}

	/** 구간이 끝나고 얼마나 기다렸다가 공개해야 하는가. 마지막 구간은 기록이 끊긴 뒤라 기다린 시간을 알 수 없어 뺀다. */
	private void waitTable() {
		Set<Long> periods = new HashSet<>();
		truth.keySet().forEach(window -> periods.add(window.startMs()));
		long last = groups.stream().flatMap(group -> group.points().keySet().stream()).mapToLong(LinkWindow::startMs).max().orElseThrow();
		periods.removeIf(start -> start >= last);
		System.out.println("\n| 구간이 끝나고 기다린 시간 | 그때까지 못 온 점 | 나중에 값이 바뀐 링크 (구간마다) | 바뀐 폭 평균 / 최대(km/h) |\n|---|---|---|---|");
		for (int wait : WAIT_SECONDS) {
			int all = 0;
			int missing = 0;
			int changed = 0;
			DoubleSummaryStatistics difference = new DoubleSummaryStatistics();
			for (Group group : groups) {
				for (Map.Entry<LinkWindow, SpeedTotal> entry : group.totals().entrySet()) {
					LinkWindow window = entry.getKey();
					SpeedTotal complete = entry.getValue();
					if (window.startMs() >= last) {
						continue;
					}
					SpeedTotal inTime = MatchedPoint.total(group.points().get(window).stream()
							.filter(p -> p.matchedTsMs() <= window.endMs() + wait * 1000L).toList());
					all += complete.points();
					missing += complete.points() - inTime.points();
					if (inTime.points() < complete.points() && inTime.points() > 0) {
						changed++;
						difference.accept(Math.abs(complete.speedKmh() - inTime.speedKmh()));
					}
				}
			}
			System.out.printf(Locale.ROOT, "| %d초 | %.3f%% | %.1f개 | %.2f / %.1f |%n", wait, 100.0 * missing / all,
					1.0 * changed / periods.size() / groups.size(), difference.getAverage(), Math.max(0, difference.getMax()));
		}
	}

	/** 맵매칭이 틀려서, 아무 차도 지나지 않은 링크에 값이 나온 경우. */
	private void phantoms() {
		int all = 0;
		int phantoms = 0;
		int single = 0;
		for (Group group : groups) {
			for (Map.Entry<LinkWindow, SpeedTotal> entry : group.totals().entrySet()) {
				all++;
				if (!truth.containsKey(entry.getKey())) {
					phantoms++;
					single += entry.getValue().vehicles() == 1 ? 1 : 0;
				}
			}
		}
		System.out.printf(Locale.ROOT, "%n값이 나온 링크×구간 %,d건 중 실제로는 차가 지나지 않은 것 %,d건 (%.1f%%), 그중 차량 1대로 낸 값 %,d건%n",
				all, phantoms, 100.0 * phantoms / all, single);
	}
}
