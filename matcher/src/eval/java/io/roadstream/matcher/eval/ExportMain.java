package io.roadstream.matcher.eval;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.roadstream.matcher.eval.Dataset.Observation;
import io.roadstream.matcher.hmm.HmmParams;
import io.roadstream.matcher.hmm.MatchedPoint;
import io.roadstream.matcher.hmm.VehicleMatcher;
import io.roadstream.matcher.hmm.VehicleMatcher.Timing;
import io.roadstream.matcher.hmm.VehicleState;
import io.roadstream.matcher.network.RoadNetwork;
import io.roadstream.matcher.stream.MatchedGps;
import tools.jackson.databind.json.JsonMapper;

/**
 * 시뮬레이터 GPS 를 운영과 같은 코드로 매칭해 gps.matched.v1 과 같은 형식의 파일로 남긴다. 실행: ./gradlew exportMatched
 *
 * <p>줄 순서는 확정한 순서다. 확정한 시각(matched_ts_ms)은 서버 시계를 흉내 낸 값으로, 지금까지 도착한 점의 측정 시각 중
 * 최댓값이다. 다음 단계가 점을 얼마나 기다려야 하는지 이 값으로 따져 볼 수 있다.
 */
public final class ExportMain {

	private static final long SILENCE_MS = 60_000; // 기록이 끝난 뒤에는 모든 차량이 조용해진 것으로 보고 마무리한다

	private final RoadNetwork network;
	private final PrintWriter out;
	private final JsonMapper json = JsonMapper.builder().build();
	private int written;

	private ExportMain(RoadNetwork network, PrintWriter out) {
		this.network = network;
		this.out = out;
	}

	public static void main(String[] args) throws IOException {
		RoadNetwork network = RoadNetwork.of(GeoJsonNetwork.read(Path.of(args[0])));
		Dataset data = Dataset.read(Path.of(args[1]), network);
		Path file = Path.of(args[1]).resolve("matched.jsonl");
		try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(file))) {
			ExportMain export = new ExportMain(network, out);
			export.run(data);
			System.out.printf("GPS %,d점 → 매칭 결과 %,d점: %s%n", data.observations().size(), export.written, file);
		}
	}

	private void run(Dataset data) {
		VehicleMatcher matcher = new VehicleMatcher(network, HmmParams.DEFAULT, Timing.DEFAULT, event -> {
		});
		Map<String, VehicleState> states = new LinkedHashMap<>();
		long clock = 0;
		for (Observation o : data.observations()) {
			clock = Math.max(clock, o.gps().tsMs());
			write(o.vehicleId(), matcher.add(states.computeIfAbsent(o.vehicleId(), id -> new VehicleState()), o.gps()), clock);
		}
		for (Map.Entry<String, VehicleState> vehicle : states.entrySet()) {
			write(vehicle.getKey(), matcher.flush(vehicle.getValue()), clock + SILENCE_MS);
		}
	}

	private void write(String vehicleId, List<MatchedPoint> points, long clock) {
		for (MatchedPoint point : points) {
			out.println(json.writeValueAsString(MatchedGps.of(vehicleId, network.link(point.link()).id(), point, clock)));
			written++;
		}
	}
}
