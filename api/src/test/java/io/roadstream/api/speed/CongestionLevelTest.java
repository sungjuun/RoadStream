package io.roadstream.api.speed;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.roadstream.api.link.RoadType;

/** 서울시가 공개한 기준과 같은지 확인한다 (ADR 0022). */
class CongestionLevelTest {

	@ParameterizedTest
	@CsvSource({
			// 도로 등급, 이름, 속도, 등급
			"trunk, 강변북로, 30.0, CONGESTED", "trunk, 강변북로, 30.1, SLOW", "trunk, 강변북로, 49.9, SLOW", "trunk, 강변북로, 50.0, SMOOTH",
			"secondary, 월드컵로, 15.0, CONGESTED", "secondary, 월드컵로, 15.1, SLOW", "secondary, 월드컵로, 24.9, SLOW", "secondary, 월드컵로, 25.0, SMOOTH",
			"trunk_link, , 15.0, CONGESTED", "trunk_link, , 29.9, SLOW", "trunk_link, , 30.0, SMOOTH",
			// OSM 에서는 강변북로와 같은 trunk 지만 신호가 있는 간선도로다
			"trunk, 성산로, 25.0, SMOOTH", "trunk, 성산로 / 성산지하차도, 25.0, SMOOTH",
			"primary, , 25.0, SMOOTH", "primary_link, , 25.0, SMOOTH" })
	void followsThePublishedThresholds(String highway, String name, double speedKmh, CongestionLevel expected) {
		assertThat(CongestionLevel.of(RoadType.of(highway, name), speedKmh)).isEqualTo(expected);
	}
}
