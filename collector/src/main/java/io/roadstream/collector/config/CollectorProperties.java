package io.roadstream.collector.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 수집기 설정 (application.yml 의 roadstream.collector.*).
 *
 * @param apiKey          수집 API 키. 비어 있으면 인증을 끈다.
 * @param maxBatchSize    요청 한 번에 받을 최대 레코드 수. 넘으면 413.
 * @param serviceArea     받아들일 좌표 범위.
 * @param maxFutureSkew   측정 시각이 수신 시각보다 이만큼 넘게 미래면 거부 (단말 시계 오류).
 * @param maxAge          측정 시각이 수신 시각보다 이만큼 넘게 과거면 거부. 늦은 데이터의 최종 판단은 집계 단계가 한다.
 * @param publishTimeout  Kafka 저장 확인을 기다릴 최대 시간. 넘으면 503.
 * @param topics          Kafka 토픽 설정.
 */
@ConfigurationProperties("roadstream.collector")
public record CollectorProperties(
		@DefaultValue("") String apiKey,
		@DefaultValue("1000") int maxBatchSize,
		@DefaultValue ServiceArea serviceArea,
		@DefaultValue("60s") Duration maxFutureSkew,
		@DefaultValue("1h") Duration maxAge,
		@DefaultValue("10s") Duration publishTimeout,
		@DefaultValue Topics topics) {

	public boolean authEnabled() {
		return apiKey != null && !apiKey.isBlank();
	}

	public record ServiceArea(
			@DefaultValue("37.40") double minLat,
			@DefaultValue("37.75") double maxLat,
			@DefaultValue("126.70") double minLon,
			@DefaultValue("127.30") double maxLon) {

		public boolean contains(double lat, double lon) {
			return lat >= minLat && lat <= maxLat && lon >= minLon && lon <= maxLon;
		}
	}

	public record Topics(
			@DefaultValue("gps.raw.v1") String raw,
			@DefaultValue("gps.invalid.v1") String invalid,
			@DefaultValue("6") int partitions,
			@DefaultValue("1") short replicas,
			@DefaultValue("3d") Duration retention) {
	}
}
