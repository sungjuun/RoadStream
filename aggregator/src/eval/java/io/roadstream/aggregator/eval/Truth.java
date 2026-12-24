package io.roadstream.aggregator.eval;

import java.io.IOException;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import io.roadstream.aggregator.eval.RoadLinks.Link;
import io.roadstream.aggregator.speed.LinkWindow;

/**
 * 시뮬레이터의 정답 위치로 구한 링크별 5분 참값.
 *
 * <p>참값 = 그 링크에서 모든 차가 달린 거리의 합 ÷ 모든 차가 머문 시간의 합. 교통류 이론에서 구간의 평균속도
 * (공간평균속도)를 정의하는 방식이다. GPS 가 끊겨 보내지 못한 시간도 정답에는 있으므로 넣는다.
 *
 * <p>거리는 정답 속도가 아니라 위치의 차이로 잰다. 시뮬레이터는 1초마다 그 순간의 속도를 적으므로, 정지선에 닿아
 * 멈춘 1초는 움직였는데도 속도가 0 이다.
 */
final class Truth {

	/** 1초 사이에 지나갈 수 있는 거리의 한도. 이보다 먼 두 점은 운행을 마치고 다른 곳에서 새로 출발한 것이다. */
	private static final double MAX_STEP_METERS = 80;
	private static final double ROUNDING_METERS = 0.02; // 정답 위치는 소수 둘째 자리까지 적혀 있다

	/** 한 링크, 한 구간에서 모든 차가 달린 거리와 머문 시간. */
	static final class Travel {

		private double meters;
		private double seconds;

		double speedKmh() {
			return 3.6 * meters / seconds;
		}
	}

	private record Position(long tsMs, String linkId, double offsetM) {
	}

	private static final Comparator<Position> BY_TIME = Comparator.comparingLong(Position::tsMs);

	private record Step(Link link, double meters) {
	}

	private final RoadLinks links;
	private final Map<String, List<Position>> tracks = new HashMap<>(); // 차량마다 시간 순서로
	private final Map<LinkWindow, Travel> travels = new HashMap<>();

	private Truth(RoadLinks links) {
		this.links = links;
	}

	static Truth read(Path file, RoadLinks links) throws IOException {
		Truth truth = new Truth(links);
		JsonLines.forEach(file, row -> truth.tracks.computeIfAbsent(row.get("vehicle_id").asString(), id -> new ArrayList<>())
				.add(new Position(OffsetDateTime.parse(row.get("ts").asString()).toInstant().toEpochMilli(),
						row.get("link_id").asString().intern(), row.get("offset_m").asDouble())));
		for (List<Position> track : truth.tracks.values()) {
			track.sort(BY_TIME);
			for (int i = 1; i < track.size(); i++) {
				truth.add(track.get(i - 1), track.get(i));
			}
		}
		return truth;
	}

	Map<LinkWindow, Travel> travels() {
		return travels;
	}

	/** 그 시각에 차가 실제로 있던 링크. */
	String linkAt(String vehicleId, long tsMs) {
		List<Position> track = tracks.get(vehicleId);
		return track.get(Collections.binarySearch(track, new Position(tsMs, "", 0), BY_TIME)).linkId;
	}

	/** 이어진 두 위치 사이의 거리와 시간을 지나간 링크에 나눠 더한다. 시간은 거리에 비례해 나눈다. */
	private void add(Position from, Position to) {
		List<Step> steps = steps(from, to);
		double seconds = (to.tsMs - from.tsMs) / 1000.0;
		double meters = steps.stream().mapToDouble(Step::meters).sum();
		long middle = (from.tsMs + to.tsMs) / 2; // 구간 경계에 걸린 1초가 어느 쪽인지 정한다
		for (Step step : steps) {
			double share = meters == 0 ? 1.0 / steps.size() : step.meters / meters;
			if (share > 0) { // 링크 끝에 닿기만 하고 달리지 않은 링크는 뺀다
				Travel travel = travels.computeIfAbsent(LinkWindow.at(step.link.id(), middle), key -> new Travel());
				travel.meters += step.meters;
				travel.seconds += seconds * share;
			}
		}
	}

	/** 두 위치 사이에 지나간 링크와 거리. 짧은 링크는 1초 안에 통째로 지나가 위치가 남지 않으므로 길을 따라 채운다. */
	private List<Step> steps(Position from, Position to) {
		Link first = links.get(from.linkId);
		Link last = links.get(to.linkId);
		if (first == last && to.offsetM >= from.offsetM - ROUNDING_METERS) {
			return List.of(new Step(first, Math.max(0, to.offsetM - from.offsetM)));
		}
		List<Step> steps = new ArrayList<>();
		steps.add(new Step(first, Math.max(0, first.lengthM() - from.offsetM)));
		List<Link> between = shortestPath(first.toNode(), last.fromNode());
		if (between == null) {
			return List.of();
		}
		between.forEach(link -> steps.add(new Step(link, link.lengthM())));
		steps.add(new Step(last, to.offsetM));
		return steps;
	}

	/** 두 노드를 잇는 가장 짧은 길의 링크들 (다익스트라). 한도 안에 없으면 null. */
	private List<Link> shortestPath(long from, long to) {
		record Reached(long node, double meters, List<Link> path) {
		}
		PriorityQueue<Reached> queue = new PriorityQueue<>(Comparator.comparingDouble(Reached::meters));
		Set<Long> done = new HashSet<>();
		queue.add(new Reached(from, 0, List.of()));
		while (!queue.isEmpty()) {
			Reached here = queue.poll();
			if (here.node == to) {
				return here.path;
			}
			if (here.meters > MAX_STEP_METERS || !done.add(here.node)) {
				continue;
			}
			for (Link link : links.leaving(here.node)) {
				List<Link> path = new ArrayList<>(here.path);
				path.add(link);
				queue.add(new Reached(link.toNode(), here.meters + link.lengthM(), path));
			}
		}
		return null;
	}
}
