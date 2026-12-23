package io.roadstream.matcher.network;

/**
 * 저장소에서 읽은 그대로의 링크 (좌표는 WGS84 위경도). {@link RoadNetwork} 가 이것을 계산용 모델로 바꾼다.
 *
 * @param linkId   링크 ID (ADR 0001)
 * @param fromNode 출발 노드의 OSM ID
 * @param toNode   도착 노드의 OSM ID
 * @param lon      진행 방향 순서의 경도
 * @param lat      진행 방향 순서의 위도
 */
public record LinkShape(String linkId, long fromNode, long toNode, double[] lon, double[] lat) {

	public LinkShape {
		if (lon.length != lat.length || lon.length < 2) {
			throw new IllegalArgumentException("링크 " + linkId + " 의 좌표가 잘못됐다: 경도 " + lon.length + "개, 위도 " + lat.length + "개");
		}
	}
}
