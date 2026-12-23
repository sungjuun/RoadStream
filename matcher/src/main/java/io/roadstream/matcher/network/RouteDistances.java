package io.roadstream.matcher.network;

import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * 노드에서 노드까지 도로를 따라 달리는 최단 거리.
 *
 * <p>출발 노드마다 처음 물어볼 때 다익스트라로 모든 노드까지의 거리를 한 번 구해 두고 다시 쓴다.
 * 맵매칭은 GPS 점마다 수십 번씩 거리를 묻기 때문에 매번 길찾기를 할 수 없다.
 * 마포구(노드 393개)는 전부 채워도 약 1.2MB 다. 노드 수의 제곱으로 커지므로, 서울 전체로 넓힐 때는
 * 거리 상한과 캐시 크기 제한이 필요하다.
 */
final class RouteDistances {

	private final int nodeCount;
	private final int[][] outgoing; // 노드마다 나가는 링크 번호
	private final List<RoadLink> links;
	private final AtomicReferenceArray<double[]> fromNode;

	RouteDistances(List<RoadLink> links, int nodeCount) {
		this.links = links;
		this.nodeCount = nodeCount;
		this.outgoing = new int[nodeCount][];
		Arrays.setAll(outgoing, node -> links.stream().filter(l -> l.fromNode() == node).mapToInt(RoadLink::index).toArray());
		this.fromNode = new AtomicReferenceArray<>(nodeCount);
	}

	/** 갈 수 없으면 무한대. 여러 스레드가 불러도 된다: 같은 값을 두 번 계산할 수는 있어도 틀린 값을 볼 수는 없다. */
	double between(int from, int to) {
		double[] distances = fromNode.get(from);
		if (distances == null) {
			distances = shortestFrom(from);
			fromNode.set(from, distances);
		}
		return distances[to];
	}

	private double[] shortestFrom(int start) {
		record Visit(int node, double distance) {
		}
		double[] best = new double[nodeCount];
		Arrays.fill(best, Double.POSITIVE_INFINITY);
		best[start] = 0;
		PriorityQueue<Visit> queue = new PriorityQueue<>((a, b) -> Double.compare(a.distance, b.distance));
		queue.add(new Visit(start, 0));
		while (!queue.isEmpty()) {
			Visit visit = queue.poll();
			if (visit.distance > best[visit.node]) {
				continue; // 더 짧은 길을 이미 찾았다
			}
			for (int index : outgoing[visit.node]) {
				RoadLink link = links.get(index);
				double distance = visit.distance + link.length();
				if (distance < best[link.toNode()]) {
					best[link.toNode()] = distance;
					queue.add(new Visit(link.toNode(), distance));
				}
			}
		}
		return best;
	}
}
