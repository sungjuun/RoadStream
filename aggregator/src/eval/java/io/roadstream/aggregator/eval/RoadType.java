package io.roadstream.aggregator.eval;

import io.roadstream.aggregator.eval.RoadLinks.Link;

/** 도로 종류. 종류마다 소통 등급의 기준이 다르고, 신호는 거의 모두 간선도로에 있다. 제공 API(api/)의 RoadType 과 같은 기준이어야 한다. */
enum RoadType {

	EXPRESSWAY("도시고속도로"), RAMP("도시고속도로 연결로"), ARTERIAL("간선도로");

	final String label;

	RoadType(String label) {
		this.label = label;
	}

	/** 마포구에서 OSM 등급이 trunk 인 도로는 강변북로, 서부간선도로, 성산로다. 성산로는 신호가 있는 간선도로라서 뺀다. */
	static RoadType of(Link link) {
		if (link.highway().equals("trunk") && !link.name().startsWith("성산로")) {
			return EXPRESSWAY;
		}
		return link.highway().equals("trunk_link") ? RAMP : ARTERIAL;
	}
}
