package io.roadstream.aggregator.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 5분 집계 설정 (application.yml 의 roadstream.aggregator.*).
 * 구간 길이(5분)는 토픽 이름과 저장소의 표 이름에도 들어 있는 약속이라 설정으로 두지 않고 코드(LinkWindow)에 둔다.
 *
 * @param publishDelay    구간이 끝나고 이만큼 더 기다렸다가 공개한다 (실제 시계 기준)
 * @param correctionLimit 구간이 끝난 뒤 이만큼까지는 늦은 점을 받아 값을 고친다
 * @param probeShare      도로 위의 차 가운데 GPS 를 보내는 차의 비율 (0 초과 1 이하). 1보다 작으면 점이 적은 구간의 값을 앞 구간에서 빌려 낸다
 * @param historyMonths   이력을 이번 달까지 쳐서 몇 달 보관할지. 지난 달은 통째로 지운다
 * @param topics          Kafka 토픽 설정
 */
@ConfigurationProperties("roadstream.aggregator")
public record AggregatorProperties(
		@DefaultValue("60s") Duration publishDelay,
		@DefaultValue("1h") Duration correctionLimit,
		@DefaultValue("1") double probeShare,
		@DefaultValue("13") int historyMonths,
		@DefaultValue Topics topics) {

	public AggregatorProperties {
		if (historyMonths < 1) {
			throw new IllegalArgumentException("history-months 는 1 이상이어야 한다: " + historyMonths);
		}
	}

	public record Topics(
			@DefaultValue("gps.matched.v1") String matched,
			@DefaultValue("link.speed.5m.v1") String speed,
			@DefaultValue("6") int partitions,
			@DefaultValue("1") short replicas,
			@DefaultValue("3d") Duration retention) {
	}
}
