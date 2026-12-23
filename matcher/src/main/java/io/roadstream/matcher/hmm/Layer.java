package io.roadstream.matcher.hmm;

import java.util.List;

import io.roadstream.matcher.network.Candidate;

/**
 * GPS 점 하나와, 그때 차량이 있었을 수 있는 자리(후보)들. 이 층을 시간 순서로 쌓고 층 사이를 이은 것이 HMM 의 격자다.
 *
 * <p>차량마다 수십 개가 상태 저장소에 들어가 점이 올 때마다 저장되므로, 객체 목록 대신 배열로 작게 만든다.
 * float 는 링크 안 거리(수 km)를 1mm 안쪽으로 나타낼 수 있어 충분하다.
 *
 * @param previous 후보마다, 직전 층의 어느 후보에서 왔을 때 가장 그럴듯했는가. 궤적의 첫 층이면 {@link #NONE}
 */
record Layer(long tsMs, double x, double y, double speedKmh, int[] links, float[] offsets, float[] distances,
		short[] previous) {

	static final short NONE = -1;

	static Layer of(long tsMs, double x, double y, double speedKmh, List<Candidate> candidates) {
		int size = candidates.size();
		Layer layer = new Layer(tsMs, x, y, speedKmh, new int[size], new float[size], new float[size], new short[size]);
		for (int i = 0; i < size; i++) {
			Candidate candidate = candidates.get(i);
			layer.links[i] = candidate.link();
			layer.offsets[i] = (float) candidate.offset();
			layer.distances[i] = (float) candidate.distance();
			layer.previous[i] = NONE;
		}
		return layer;
	}

	int size() {
		return links.length;
	}

	int link(int i) {
		return links[i];
	}

	float offset(int i) {
		return offsets[i];
	}

	float distance(int i) {
		return distances[i];
	}
}
