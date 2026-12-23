package io.roadstream.matcher.network;

/**
 * 위경도를 평면 좌표(m)로 바꾼다. 기준점 근처를 평평하다고 보는 등장방형(equirectangular) 근사다.
 *
 * <p>맵매칭이 비교하는 것은 GPS 와 도로 사이 수십 m 거리라서, 좌표계 라이브러리 없이 이 근사로 충분하다.
 * 기준점에서 남북으로 20km 떨어져도 동서 방향 길이의 오차가 0.3% 안쪽이다(15m 에 4cm).
 */
public final class LocalProjection {

	private static final double METERS_PER_DEGREE = Math.toRadians(1) * 6_371_008.8; // 지구 평균 반지름

	private final double originLon;
	private final double originLat;
	private final double metersPerLonDegree;

	public LocalProjection(double originLon, double originLat) {
		this.originLon = originLon;
		this.originLat = originLat;
		this.metersPerLonDegree = METERS_PER_DEGREE * Math.cos(Math.toRadians(originLat)); // 경도 1도는 북쪽으로 갈수록 짧다
	}

	public double x(double lon) {
		return (lon - originLon) * metersPerLonDegree;
	}

	public double y(double lat) {
		return (lat - originLat) * METERS_PER_DEGREE;
	}
}
