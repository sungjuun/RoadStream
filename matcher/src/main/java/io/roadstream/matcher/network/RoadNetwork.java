package io.roadstream.matcher.network;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.index.strtree.STRtree;

/**
 * 맵매칭이 쓰는 도로망. 시작할 때 한 번 만들고 바꾸지 않으므로 여러 스레드가 함께 써도 된다.
 *
 * <p>답하는 질문은 두 가지다: 이 점 근처에 어떤 링크가 있나({@link #candidates}),
 * 한 자리에서 다른 자리까지 도로로 몇 m 인가({@link #routeDistance}).
 */
public final class RoadNetwork {

	private final List<RoadLink> links;
	private final LocalProjection projection;
	private final STRtree index = new STRtree(); // 사각형 범위로 링크를 찾는 공간 인덱스. 전체 링크를 훑지 않게 한다
	private final RouteDistances routes;
	private final long fingerprint;

	private RoadNetwork(List<RoadLink> links, LocalProjection projection, int nodeCount, long fingerprint) {
		this.links = List.copyOf(links);
		this.projection = projection;
		this.fingerprint = fingerprint;
		this.routes = new RouteDistances(this.links, nodeCount);
		for (RoadLink link : this.links) {
			index.insert(new Envelope(link.minX(), link.maxX(), link.minY(), link.maxY()), link);
		}
		index.build(); // 첫 검색 때 만들면 여러 스레드가 동시에 만들 수 있어 미리 만든다
	}

	public static RoadNetwork of(List<LinkShape> shapes) {
		if (shapes.isEmpty()) {
			throw new IllegalArgumentException("도로 링크가 하나도 없다");
		}
		// 어디서 어떤 순서로 읽어도 같은 번호가 붙게 한다
		List<LinkShape> sorted = shapes.stream().sorted(Comparator.comparing(LinkShape::linkId)).toList();
		LocalProjection projection = new LocalProjection(
				sorted.stream().mapToDouble(s -> s.lon()[0]).average().orElseThrow(),
				sorted.stream().mapToDouble(s -> s.lat()[0]).average().orElseThrow());
		Map<Long, Integer> nodes = new HashMap<>();
		List<RoadLink> links = new ArrayList<>(sorted.size());
		for (LinkShape shape : sorted) {
			double[] x = new double[shape.lon().length];
			double[] y = new double[shape.lat().length];
			for (int i = 0; i < x.length; i++) {
				x[i] = projection.x(shape.lon()[i]);
				y[i] = projection.y(shape.lat()[i]);
			}
			int from = nodes.computeIfAbsent(shape.fromNode(), id -> nodes.size());
			int to = nodes.computeIfAbsent(shape.toNode(), id -> nodes.size());
			links.add(new RoadLink(links.size(), shape.linkId(), from, to, x, y));
		}
		return new RoadNetwork(links, projection, nodes.size(), fingerprint(sorted));
	}

	private static long fingerprint(List<LinkShape> sorted) {
		long hash = 1;
		for (LinkShape shape : sorted) {
			hash = 31 * hash + shape.linkId().hashCode();
			hash = 31 * hash + Arrays.hashCode(shape.lon());
			hash = 31 * hash + Arrays.hashCode(shape.lat());
		}
		return hash;
	}

	/** 링크 구성과 형상이 같으면 같은 값. 링크 번호로 저장해 둔 상태를 다른 도로망에서 잘못 읽지 않게 확인하는 데 쓴다. */
	public long fingerprint() {
		return fingerprint;
	}

	public LocalProjection projection() {
		return projection;
	}

	public List<RoadLink> links() {
		return links;
	}

	public RoadLink link(int index) {
		return links.get(index);
	}

	/** 점에서 radius(m) 안에 있는 모든 링크. 링크 번호 순서라서 같은 입력이면 항상 같은 순서로 나온다. */
	public List<Candidate> candidates(double x, double y, double radius) {
		List<Candidate> found = new ArrayList<>();
		index.query(new Envelope(x - radius, x + radius, y - radius, y + radius), item -> {
			Candidate candidate = ((RoadLink) item).project(x, y);
			if (candidate.distance() <= radius) {
				found.add(candidate);
			}
		});
		found.sort(Comparator.comparingInt(Candidate::link));
		return found;
	}

	/**
	 * 한 링크 위의 자리에서 다른 링크 위의 자리까지 도로를 따라 달리는 최단 거리(m). 갈 수 없으면 무한대.
	 * 같은 링크에서 뒤쪽 자리로 가려면 한 바퀴 돌아와야 한다(링크는 한 방향이다).
	 */
	public double routeDistance(int fromLink, double fromOffset, int toLink, double toOffset) {
		if (fromLink == toLink && toOffset >= fromOffset) {
			return toOffset - fromOffset;
		}
		RoadLink from = links.get(fromLink);
		return from.length() - fromOffset + routes.between(from.toNode(), links.get(toLink).fromNode()) + toOffset;
	}
}
