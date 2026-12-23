package io.roadstream.aggregator.eval;

import io.roadstream.aggregator.eval.RoadLinks.Link;

/**
 * 소통 등급. 속도 오차가 지도의 색을 얼마나 바꾸는지 보려고 쓴다. 서울시가 공개한 기준이다.
 * 제공 API(api/)의 등급과 같은 기준이어야 한다.
 */
enum CongestionLevel {

	CONGESTED, SLOW, SMOOTH;

	static CongestionLevel of(Link link, double speedKmh) {
		if (isExpressway(link)) {
			return of(speedKmh, 30, 50);
		}
		return link.highway().equals("trunk_link") ? of(speedKmh, 15, 30) : of(speedKmh, 15, 25);
	}

	/** 경계는 공지의 표현을 따른다: 정체는 "15km/h 이하", 원활은 "25km/h 이상". */
	private static CongestionLevel of(double speedKmh, double congestedUpTo, double smoothFrom) {
		if (speedKmh <= congestedUpTo) {
			return CONGESTED;
		}
		return speedKmh < smoothFrom ? SLOW : SMOOTH;
	}

	/** 마포구에서 OSM 등급이 trunk 인 도로는 강변북로, 서부간선로, 성산로다. 성산로는 신호가 있는 간선도로라서 뺀다. */
	private static boolean isExpressway(Link link) {
		return link.highway().equals("trunk") && !link.name().startsWith("성산로");
	}
}
