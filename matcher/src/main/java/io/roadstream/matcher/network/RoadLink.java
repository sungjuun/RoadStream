package io.roadstream.matcher.network;

import java.util.Arrays;

/** 방향이 있는 도로 링크 하나. 좌표는 평면(m)이고, 번호(index)와 노드는 {@link RoadNetwork} 안에서의 순번이다. */
public final class RoadLink {

	private final int index;
	private final String id;
	private final int fromNode;
	private final int toNode;
	private final double[] x;
	private final double[] y;
	private final double[] offsetAt; // 각 꼭짓점까지의 누적 길이

	RoadLink(int index, String id, int fromNode, int toNode, double[] x, double[] y) {
		this.index = index;
		this.id = id;
		this.fromNode = fromNode;
		this.toNode = toNode;
		this.x = x;
		this.y = y;
		this.offsetAt = new double[x.length];
		for (int i = 1; i < x.length; i++) {
			offsetAt[i] = offsetAt[i - 1] + Math.hypot(x[i] - x[i - 1], y[i] - y[i - 1]);
		}
	}

	/** 점에서 가장 가까운 링크 위의 지점을 찾는다. 선분마다 수선의 발을 내려 가장 가까운 것을 고른다. */
	public Candidate project(double px, double py) {
		double bestSquared = Double.MAX_VALUE;
		double bestOffset = 0;
		int bestSegment = 0;
		for (int i = 0; i < x.length - 1; i++) {
			double dx = x[i + 1] - x[i];
			double dy = y[i + 1] - y[i];
			double squaredLength = dx * dx + dy * dy;
			// 수선의 발이 선분 위 어디인지 0~1 로 나타낸다. 선분 밖이면 가까운 끝점으로 당긴다.
			double t = squaredLength == 0 ? 0 : ((px - x[i]) * dx + (py - y[i]) * dy) / squaredLength;
			t = Math.max(0, Math.min(1, t));
			double ex = px - (x[i] + t * dx);
			double ey = py - (y[i] + t * dy);
			double squared = ex * ex + ey * ey;
			if (squared < bestSquared) {
				bestSquared = squared;
				bestOffset = offsetAt[i] + t * (offsetAt[i + 1] - offsetAt[i]);
				bestSegment = i;
			}
		}
		return new Candidate(index, bestOffset, Math.sqrt(bestSquared), headingOf(bestSegment));
	}

	/** 선분의 방위각. 북쪽이 0도, 시계 방향. */
	private double headingOf(int segment) {
		double degrees = Math.toDegrees(Math.atan2(x[segment + 1] - x[segment], y[segment + 1] - y[segment]));
		return degrees < 0 ? degrees + 360 : degrees;
	}

	public int index() {
		return index;
	}

	public String id() {
		return id;
	}

	public int fromNode() {
		return fromNode;
	}

	public int toNode() {
		return toNode;
	}

	public double length() {
		return offsetAt[offsetAt.length - 1];
	}

	double minX() {
		return Arrays.stream(x).min().orElseThrow();
	}

	double maxX() {
		return Arrays.stream(x).max().orElseThrow();
	}

	double minY() {
		return Arrays.stream(y).min().orElseThrow();
	}

	double maxY() {
		return Arrays.stream(y).max().orElseThrow();
	}
}
