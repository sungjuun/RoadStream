package io.roadstream.api.speed;

import io.roadstream.api.link.RoadType;

/** 소통 등급. 서울시가 공개한 기준이다 (ADR 0022). 집계의 정확도 평가(aggregator 의 eval)도 같은 기준을 쓴다. */
enum CongestionLevel {

	/** 정체 */
	CONGESTED,

	/** 서행 */
	SLOW,

	/** 원활 */
	SMOOTH;

	static CongestionLevel of(RoadType road, double speedKmh) {
		return switch (road) {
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
