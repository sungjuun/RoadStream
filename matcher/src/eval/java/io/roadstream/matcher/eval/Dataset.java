package io.roadstream.matcher.eval;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.roadstream.matcher.hmm.GpsPoint;
import io.roadstream.matcher.network.RoadLink;
import io.roadstream.matcher.network.RoadNetwork;

/**
 * 시뮬레이터가 만든 GPS(gps.jsonl)와 정답(truth.jsonl)을 짝지은 것.
 * 순서는 gps.jsonl 의 순서, 곧 서버에 도착한 순서다. 늦게 온 점은 뒤쪽에 끼어 있다.
 */
public record Dataset(List<Observation> observations) {

	/**
	 * @param trueLink     정답 링크 번호
	 * @param trueOffset   정답 위치 (링크 시작점부터 m)
	 * @param trueSpeedKmh 정답 속도
	 * @param delaySeconds 측정하고 서버에 도착하기까지 걸린 시간
	 */
	public record Observation(String vehicleId, GpsPoint gps, int trueLink, double trueOffset, double trueSpeedKmh,
			double delaySeconds) {
	}

	private record Key(String vehicleId, long tsMs) {
	}

	private record Truth(int link, double offset, double speedKmh, double delaySeconds) {
	}

	public static Dataset read(Path folder, RoadNetwork network) throws IOException {
		Map<String, Integer> linkIndex = new HashMap<>();
		for (RoadLink link : network.links()) {
			linkIndex.put(link.id(), link.index());
		}
		Map<Key, Truth> truths = new HashMap<>();
		JsonLines.forEach(file(folder, "truth.jsonl"), row -> truths.put(
				new Key(row.get("vehicle_id").asString(), epochMs(row.get("ts").asString())),
				new Truth(linkIndex.get(row.get("link_id").asString()), row.get("offset_m").asDouble(),
						row.get("true_speed_kmh").asDouble(), row.get("delay_s").asDouble())));
		List<Observation> observations = new ArrayList<>();
		JsonLines.forEach(file(folder, "gps.jsonl"), row -> {
			String vehicleId = row.get("vehicle_id").asString();
			GpsPoint gps = new GpsPoint(epochMs(row.get("ts").asString()), row.get("lon").asDouble(), row.get("lat").asDouble(),
					row.get("speed_kmh").asDouble(), row.get("heading_deg").asDouble());
			Truth truth = truths.get(new Key(vehicleId, gps.tsMs()));
			observations.add(new Observation(vehicleId, gps, truth.link, truth.offset, truth.speedKmh, truth.delaySeconds));
		});
		return new Dataset(observations);
	}

	private static Path file(Path folder, String name) {
		Path plain = folder.resolve(name);
		return Files.exists(plain) ? plain : folder.resolve(name + ".gz");
	}

	private static long epochMs(String iso) {
		return OffsetDateTime.parse(iso).toInstant().toEpochMilli();
	}
}
