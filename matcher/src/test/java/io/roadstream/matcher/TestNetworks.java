package io.roadstream.matcher;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.roadstream.matcher.hmm.GpsPoint;
import io.roadstream.matcher.network.LinkShape;
import io.roadstream.matcher.network.RoadNetwork;

/**
 * 테스트용 작은 도로망을 미터 단위로 그린다. 좌표는 기준점(마포구 근처)에서 동쪽 x(m), 북쪽 y(m) 로 적는다.
 * 노드는 좌표가 같으면 같은 노드가 된다.
 */
public final class TestNetworks {

	private static final double LON = 126.92;
	private static final double LAT = 37.55;
	private static final double METERS_PER_DEGREE = Math.toRadians(1) * 6_371_008.8;

	private final List<LinkShape> shapes = new ArrayList<>();
	private final Map<String, Long> nodes = new HashMap<>();

	/** 한 방향 링크. 좌표는 x1, y1, x2, y2, … 순서. */
	public TestNetworks oneway(String id, double... xy) {
		double[] lon = new double[xy.length / 2];
		double[] lat = new double[xy.length / 2];
		for (int i = 0; i < lon.length; i++) {
			lon[i] = lon(xy[2 * i]);
			lat[i] = lat(xy[2 * i + 1]);
		}
		shapes.add(new LinkShape(id, node(xy[0], xy[1]), node(xy[xy.length - 2], xy[xy.length - 1]), lon, lat));
		return this;
	}

	/** 양방향 도로. 정방향은 id, 반대 방향은 id 뒤에 "-back" 이 붙는다. */
	public TestNetworks twoWay(String id, double... xy) {
		double[] reversed = new double[xy.length];
		for (int i = 0; i < xy.length; i += 2) {
			reversed[i] = xy[xy.length - 2 - i];
			reversed[i + 1] = xy[xy.length - 1 - i];
		}
		return oneway(id, xy).oneway(id + "-back", reversed);
	}

	public RoadNetwork build() {
		return RoadNetwork.of(shapes);
	}

	public List<LinkShape> shapes() {
		return List.copyOf(shapes);
	}

	/** 기준점에서 동쪽 x(m), 북쪽 y(m) 에서 잰 GPS 점. */
	public static GpsPoint gps(double seconds, double x, double y, double speedKmh, double headingDeg) {
		return new GpsPoint(Math.round(seconds * 1000), lon(x), lat(y), speedKmh, headingDeg);
	}

	private static double lon(double x) {
		return LON + x / (METERS_PER_DEGREE * Math.cos(Math.toRadians(LAT)));
	}

	private static double lat(double y) {
		return LAT + y / METERS_PER_DEGREE;
	}

	private long node(double x, double y) {
		return nodes.computeIfAbsent(x + "," + y, key -> nodes.size() + 1L);
	}
}
