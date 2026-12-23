package io.roadstream.matcher.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 맵매칭 설정 (application.yml 의 roadstream.matcher.*).
 * 점수식의 설정값은 바꾸면 정확도를 다시 재야 하므로 여기 두지 않고 코드(HmmParams)에 둔다.
 *
 * @param lag       점을 재고 이만큼 더 지켜본 뒤 링크를 확정한다
 * @param maxGap    점 사이가 이보다 벌어지면 새 궤적으로 시작한다
 * @param lateLimit 이보다 늦게 온 점은 버린다
 * @param silence   차량이 이만큼 조용하면(실제 시계 기준) 남은 점을 마저 확정한다
 * @param network   도로망(road_link 표)이 있는 PostGIS 접속 정보
 * @param topics    Kafka 토픽 설정
 */
@ConfigurationProperties("roadstream.matcher")
public record MatcherProperties(
		@DefaultValue("30s") Duration lag,
		@DefaultValue("60s") Duration maxGap,
		@DefaultValue("3m") Duration lateLimit,
		@DefaultValue("60s") Duration silence,
		@DefaultValue Network network,
		@DefaultValue Topics topics) {

	public record Network(
			@DefaultValue("jdbc:postgresql://localhost:5433/roadstream") String url,
			@DefaultValue("roadstream") String username,
			@DefaultValue("") String password) {
	}

	/** 파티션 수는 원시 위치 토픽과 같게 둔다. 키가 같은 vehicle_id 라서 한 차량은 양쪽에서 같은 번호의 파티션에 놓인다. */
	public record Topics(
			@DefaultValue("gps.raw.v1") String raw,
			@DefaultValue("gps.matched.v1") String matched,
			@DefaultValue("6") int partitions,
			@DefaultValue("1") short replicas,
			@DefaultValue("3d") Duration retention) {
	}
}
