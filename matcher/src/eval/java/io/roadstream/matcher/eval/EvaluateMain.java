package io.roadstream.matcher.eval;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

import io.roadstream.matcher.network.RoadNetwork;

/** 정답과 대조해 방식별 정확도 표를 출력한다. 실행: ./gradlew evaluate */
public final class EvaluateMain {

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
		System.out.println("| 방식 | 정확도 | 주행 | 정지 | 반대 방향 | 경계 30m 허용 | 가짜 통과 | 놓친 링크 |");
		System.out.println("|---|---|---|---|---|---|---|---|");
		print("가장 가까운 링크", Baselines.NEAREST.match(data, network));
		print("가까움 + 진행 방향", Baselines.NEAREST_WITH_HEADING.match(data, network));
	}

	private void print(String name, int[] matched) {
		Accuracy a = Accuracy.of(data, network, matched);
		System.out.printf(Locale.ROOT, "| %s | %.1f%% | %.1f%% | %.1f%% | %.2f%% | %.1f%% | %.1f%% | %.1f%% |%n", name,
				a.all(), a.moving(), a.stopped(), a.opposite(), a.boundary(), a.falsePass(), a.missed());
	}
}
