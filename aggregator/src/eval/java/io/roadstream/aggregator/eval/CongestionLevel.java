package io.roadstream.aggregator.eval;

import io.roadstream.aggregator.eval.RoadLinks.Link;

/**
 * 소통 등급. 속도 오차가 지도의 색을 얼마나 바꾸는지 보려고 쓴다. 서울시가 공개한 기준이다.
 * 제공 API(api/)의 등급과 같은 기준이어야 한다.
 */
enum CongestionLevel {

	CONGESTED, SLOW, SMOOTH;

	static CongestionLevel of(Link link, double speedKmh) {
		return switch (RoadType.of(link)) {
			case EXPRESSWAY -> of(speedKmh, 30, 50);
			case RAMP -> of(speedKmh, 15, 30);
			case ARTERIAL -> of(speedKmh, 15, 25);
		};
	}

	/** 경계는 공지의 표현을 따른다: 정체는 "15km/h 이하", 원활은 "25km/h 이상". */
	private static CongestionLevel of(double speedKmh, double congestedUpTo, double smoothFrom) {
		if (speedKmh <= congestedUpTo) {
			return CONGESTED;
		}
		return speedKmh < smoothFrom ? SLOW : SMOOTH;
	}
}
