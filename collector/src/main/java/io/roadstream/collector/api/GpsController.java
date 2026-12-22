package io.roadstream.collector.api;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.roadstream.collector.api.IngestResponse.RejectedRecord;
import io.roadstream.collector.config.CollectorProperties;
import io.roadstream.collector.metrics.IngestMetrics;
import io.roadstream.collector.model.GpsEvent;
import io.roadstream.collector.model.InvalidGpsEvent;
import io.roadstream.collector.publish.GpsPublisher;
import io.roadstream.collector.validation.GpsValidator;
import io.roadstream.collector.validation.ValidationResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * 수집 API: 단말(시뮬레이터)이 보낸 GPS 배치를 받아 검증하고 Kafka 에 넣는다.
 * 상태를 갖지 않으므로 인스턴스를 늘리는 것만으로 처리량을 늘릴 수 있다.
 */
@RestController
@RequestMapping("/api/v1/gps")
@Tag(name = "GPS 수집")
public class GpsController {

	private final GpsValidator validator;
	private final GpsPublisher publisher;
	private final CollectorProperties props;
	private final IngestMetrics metrics;
	private final Clock clock;

	public GpsController(GpsValidator validator, GpsPublisher publisher, CollectorProperties props,
			IngestMetrics metrics, Clock clock) {
		this.validator = validator;
		this.publisher = publisher;
		this.props = props;
		this.metrics = metrics;
		this.clock = clock;
	}

	@PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
	@Operation(summary = "GPS 레코드 배치 수집",
			description = "JSON 배열로 최대 max-batch-size 건. 불량 레코드는 건별로 거부하고 나머지는 저장한다(부분 수락).")
	@ApiResponse(responseCode = "202", description = "처리 완료 (일부 거부 포함 가능)")
	@ApiResponse(responseCode = "400", description = "본문이 JSON 배열이 아님")
	@ApiResponse(responseCode = "401", description = "API 키 없음/불일치")
	@ApiResponse(responseCode = "413", description = "배치가 너무 큼")
	@ApiResponse(responseCode = "503", description = "Kafka 저장 실패. Retry-After 후 재시도")
	public ResponseEntity<IngestResponse> ingest(@RequestBody List<Object> records) {
		if (records.size() > props.maxBatchSize()) {
			throw new BatchTooLargeException(records.size(), props.maxBatchSize());
		}
		long receivedTsMs = clock.millis();
		metrics.batch(records.size());

		List<GpsEvent> valid = new ArrayList<>(records.size());
		List<InvalidGpsEvent> invalid = new ArrayList<>();
		List<RejectedRecord> errors = new ArrayList<>();
		for (int i = 0; i < records.size(); i++) {
			Object raw = records.get(i);
			ValidationResult result = validator.validate(raw, receivedTsMs);
			if (result instanceof ValidationResult.Valid v) {
				valid.add(v.event());
			}
			else if (result instanceof ValidationResult.Invalid inv) {
				errors.add(new RejectedRecord(i, inv.reason().name(), inv.field()));
				invalid.add(new InvalidGpsEvent(GpsEvent.SCHEMA_VERSION, receivedTsMs, inv.reason().name(),
						inv.field(), inv.detail(), raw));
				metrics.rejected(inv.reason());
			}
		}

		publisher.publish(valid); // 실패하면 PublishFailedException → 503
		publisher.publishInvalid(invalid);

		metrics.accepted(valid.size());
		valid.forEach(e -> metrics.arrivalDelay(e.arrivalDelayMs()));
		return ResponseEntity.status(HttpStatus.ACCEPTED)
				.body(new IngestResponse(valid.size(), errors.size(), errors));
	}
}
