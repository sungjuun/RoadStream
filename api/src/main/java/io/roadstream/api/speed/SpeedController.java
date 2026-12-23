package io.roadstream.api.speed;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.roadstream.api.error.InvalidPeriodException;
import io.roadstream.api.error.LinkNotFoundException;
import io.roadstream.api.link.LinkCatalog;
import io.roadstream.api.link.RoadType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@Tag(name = "교통정보")
class SpeedController {

	private static final Duration MAX_PERIOD = Duration.ofHours(24);

	private final LatestSpeedReader latest;
	private final SpeedHistoryReader history;
	private final LinkCatalog links;

	SpeedController(LatestSpeedReader latest, SpeedHistoryReader history, LinkCatalog links) {
		this.latest = latest;
		this.history = history;
		this.links = links;
	}

	@GetMapping("/api/v1/speeds/latest")
	@Operation(summary = "가장 최근 5분 구간의 모든 링크 속도", description = "구간이 끝나고 70초 뒤부터 나온다. 목록에 없는 링크는 정보 없음이다.")
	@ApiResponse(responseCode = "200", description = "최근 1시간 안에 공개된 값이 없으면 시각은 null, 목록은 비어 있다")
	@ApiResponse(responseCode = "503", description = "Redis 에서 읽지 못함. Retry-After 후 재시도")
	LatestSpeeds latest() {
		return latest.read();
	}

	@GetMapping("/api/v1/links/{link_id}/speeds")
	@Operation(summary = "링크 하나의 속도 이력", description = "시작 시각이 from 이상 to 미만인 5분 구간. 한 번에 최대 24시간.")
	@ApiResponse(responseCode = "200", description = "값이 있는 구간을 시각 순서로")
	@ApiResponse(responseCode = "400", description = "기간이 잘못됨")
	@ApiResponse(responseCode = "404", description = "도로망에 없는 링크")
	@ApiResponse(responseCode = "503", description = "PostgreSQL 에서 읽지 못함. Retry-After 후 재시도")
	SpeedHistory history(@PathVariable("link_id") String linkId,
			@Parameter(description = "ISO 8601, 시간대 필수", example = "2026-12-23T09:00:00+09:00") @RequestParam(required = false) String from,
			@Parameter(description = "ISO 8601, 시간대 필수", example = "2026-12-23T10:00:00+09:00") @RequestParam(required = false) String to) {
		RoadType road = links.roadType(linkId).orElseThrow(() -> new LinkNotFoundException(linkId));
		Instant start = parse("from", from);
		Instant end = parse("to", to);
		if (!start.isBefore(end)) {
			throw new InvalidPeriodException("from 은 to 보다 앞이어야 한다");
		}
		if (Duration.between(start, end).compareTo(MAX_PERIOD) > 0) {
			throw new InvalidPeriodException("한 번에 최대 24시간까지 조회할 수 있다");
		}
		return new SpeedHistory(linkId, history.read(linkId, road, start, end));
	}

	private static Instant parse(String name, String value) {
		if (value == null) {
			throw new InvalidPeriodException(name + " 이 없다. 예: 2026-12-23T09:00:00+09:00");
		}
		try {
			// 주소에서 + 는 공백으로 풀린다. 시간대(+09:00)를 %2B 로 바꾸지 않고 보내도 알아듣게 되돌린다
			return OffsetDateTime.parse(value.replace(' ', '+')).toInstant();
		} catch (DateTimeParseException e) {
			throw new InvalidPeriodException(name + " 은 시간대가 있는 ISO 8601 이어야 한다. 예: 2026-12-23T09:00:00+09:00");
		}
	}
}
