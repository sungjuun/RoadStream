package io.roadstream.matcher.eval;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.function.IntPredicate;

import io.roadstream.matcher.hmm.HmmParams;
import io.roadstream.matcher.hmm.VehicleMatcher.Timing;
import io.roadstream.matcher.network.RoadNetwork;

/** 정답과 대조해 방식별 정확도 표를 출력한다. 실행: ./gradlew evaluate */
public final class EvaluateMain {

	private static final int[] LAG_SECONDS = {0, 5, 10, 20, 30, 60};

	private final RoadNetwork network;
	private final Dataset data;

	private EvaluateMain(RoadNetwork network, Dataset data) {
		this.network = network;
		this.data = data;
	}

	public static void main(String[] args) throws IOException {
		RoadNetwork network = RoadNetwork.of(GeoJsonNetwork.read(Path.of(args[0])));
		Dataset data = Dataset.read(Path.of(args[1]), network);
		System.out.printf("링크 %,d개, GPS %,d점 (%s)%n%n", network.links().size(), data.observations().size(), args[1]);
		new EvaluateMain(network, data).run();
	}

	private void run() {
		header("방식 (HMM 은 30초 뒤 확정)");
		row("가장 가까운 링크", Baselines.NEAREST.match(data, network));
		row("가까움 + 진행 방향", Baselines.NEAREST_WITH_HEADING.match(data, network));
		row("HMM (위치만)", hmm(HmmParams.POSITION_ONLY, 30).matched());
		row("HMM + 방향", hmm(HmmParams.WITH_HEADING, 30).matched());
		row("HMM + 방향 + 속도", hmm(HmmParams.WITH_HEADING_AND_SPEED, 30).matched());
		row("HMM + 방향 + 속도 + 정지 위치", hmm(HmmParams.DEFAULT, 30).matched());

		System.out.println();
		header("확정까지 기다린 시간");
		for (int lag : LAG_SECONDS) {
			row(lag + "초", hmm(HmmParams.DEFAULT, lag).matched());
		}

		HmmRun result = hmm(HmmParams.DEFAULT, 30);
		System.out.printf("%n30초 확정일 때 생긴 일: %s%n", result.events());
		explainMistakes(result.matched());
	}

	/** 어떤 점에서 틀리는지 보여 준다. 다음에 무엇을 고칠지 정하는 근거다. */
	private void explainMistakes(int[] matched) {
		IntPredicate correct = i -> matched[i] == data.observations().get(i).trueLink();
		IntPredicate stopped = i -> data.observations().get(i).trueSpeedKmh() < Accuracy.MOVING_KMH;
		IntPredicate shortLink = i -> network.link(data.observations().get(i).trueLink()).length() < Accuracy.BOUNDARY_METERS;
		IntPredicate late = i -> data.observations().get(i).delaySeconds() > 0;
		System.out.printf(Locale.ROOT, "틀린 점 중 정지 %.0f%%%n", share(correct.negate(), stopped));
		System.out.printf(Locale.ROOT, "정지한 점 중 30m 보다 짧은 링크에 선 점 %.0f%%, 그 점들의 정확도 %.0f%% (긴 링크에 선 점은 %.0f%%)%n",
				share(stopped, shortLink), share(stopped.and(shortLink), correct), share(stopped.and(shortLink.negate()), correct));
		if (data.observations().stream().anyMatch(o -> o.delaySeconds() > 0)) {
			System.out.printf(Locale.ROOT, "늦게 온 점의 정확도 %.1f%% (제때 온 점 %.1f%%)%n", share(late, correct), share(late.negate(), correct));
		}
	}

	/** among 인 점 중 condition 인 점의 비율(%). */
	private double share(IntPredicate among, IntPredicate condition) {
		return Accuracy.percent(data.observations().size(), among, condition);
	}

	private HmmRun hmm(HmmParams params, int lagSeconds) {
		Timing standard = Timing.DEFAULT;
		return HmmRun.of(data, network, params, new Timing(Duration.ofSeconds(lagSeconds), standard.maxGap(), standard.lateLimit()));
	}

	private static void header(String first) {
		System.out.println("| " + first + " | 정확도 | 주행 | 정지 | 반대 방향 | 경계 30m 허용 | 가짜 통과 | 놓친 링크 |");
		System.out.println("|---|---|---|---|---|---|---|---|");
	}

	private void row(String name, int[] matched) {
		Accuracy a = Accuracy.of(data, network, matched);
		System.out.printf(Locale.ROOT, "| %s | %.1f%% | %.1f%% | %.1f%% | %.2f%% | %.1f%% | %.1f%% | %.1f%% |%n", name,
				a.all(), a.moving(), a.stopped(), a.opposite(), a.boundary(), a.falsePass(), a.missed());
	}
}
