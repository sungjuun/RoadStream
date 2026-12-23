package io.roadstream.api.link;

/** 도로 종류. 소통 등급을 나누는 속도가 종류마다 다르다. */
public enum RoadType {

	/** 도시고속도로 (강변북로, 서부간선도로) */
	EXPRESSWAY,

	/** 도시고속도로의 연결로 */
	RAMP,

	/** 신호가 있는 나머지 도로 */
	ARTERIAL;

	/**
	 * @param highway OSM 도로 등급
	 * @param name    도로 이름. 없으면 null
	 */
	public static RoadType of(String highway, String name) {
		return switch (highway) {
			// 마포구에서 OSM 등급이 trunk 인 도로는 강변북로, 서부간선도로, 성산로다. 성산로는 신호가 있는 간선도로다
			case "trunk" -> name != null && name.startsWith("성산로") ? ARTERIAL : EXPRESSWAY;
			case "trunk_link" -> RAMP;
			default -> ARTERIAL;
		};
	}
}
