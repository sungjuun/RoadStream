package io.roadstream.collector.publish;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import io.roadstream.collector.config.CollectorProperties;
import io.roadstream.collector.metrics.IngestMetrics;
import io.roadstream.collector.model.GpsEvent;
import io.roadstream.collector.model.InvalidGpsEvent;
import tools.jackson.databind.json.JsonMapper;

/**
 * Kafka 발행. 전달 보장은 at-least-once(최소 한 번).
 *
 * <ol>
 * <li>배치의 레코드를 모두 비동기로 보낸 뒤(프로듀서가 linger.ms 동안 묶어 전송),
 * <li>전부 브로커 저장 확인(acks=all)을 받을 때까지 기다린다.
 * <li>하나라도 실패하거나 시간 안에 확인이 없으면 예외 → API 가 503 → 클라이언트가 배치를 재시도한다.
 * </ol>
 * 그래서 202 를 받았다면 데이터는 유실되지 않았다. 대신 "저장은 됐는데 응답이 유실된" 경우의 재시도로
 * 중복이 생길 수 있고, 이는 하류에서 (vehicle_id, event_ts) 로 걸러낸다.
 *
 * <p>메시지 키 = vehicle_id → 같은 차량은 같은 파티션 → 차량 단위 순서 보장(맵매칭에 필요).
 * 레코드 타임스탬프 = 측정 시각 → 스트림 처리기가 이벤트 시각 기준으로 시간창을 나눈다.
 */
@Component
public class GpsPublisher {

	private static final Logger log = LoggerFactory.getLogger(GpsPublisher.class);

	private final KafkaTemplate<String, String> template;
	private final JsonMapper json;
	private final CollectorProperties props;
	private final IngestMetrics metrics;

	public GpsPublisher(KafkaTemplate<String, String> template, JsonMapper json, CollectorProperties props,
			IngestMetrics metrics) {
		this.template = template;
		this.json = json;
		this.props = props;
		this.metrics = metrics;
	}

	/** 정상 레코드를 발행하고 저장 확인까지 기다린다. 실패하면 {@link PublishFailedException}. */
	public void publish(List<GpsEvent> events) {
		if (events.isEmpty()) {
			return;
		}
		long start = System.nanoTime();
		List<CompletableFuture<?>> futures = new ArrayList<>(events.size());
		try {
			for (GpsEvent e : events) {
				futures.add(template.send(new ProducerRecord<>(props.topics().raw(), null, e.eventTsMs(),
						e.vehicleId(), json.writeValueAsString(e))));
			}
			CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
					.get(props.publishTimeout().toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new PublishFailedException("Kafka 전송 대기 중 인터럽트", ex);
		}
		catch (ExecutionException | TimeoutException ex) {
			throw new PublishFailedException("Kafka 저장 확인 실패", ex);
		}
		catch (RuntimeException ex) {
			// 메타데이터를 못 받아 send() 가 바로 실패하는 경우(max.block.ms 초과) 등
			throw new PublishFailedException("Kafka 전송 실패", ex);
		}
		finally {
			metrics.publishDuration(System.nanoTime() - start);
		}
	}

	/**
	 * 불량 레코드를 DLQ 로 보낸다. 분석용이라 최선 노력(best-effort)으로만 보내고,
	 * 실패해도 요청을 실패시키지 않는다(로그·지표만 남김).
	 *
	 * <p>send() 는 비동기지만 Kafka 에 붙지 못한 동안은 토픽 정보를 기다리느라 max.block.ms(5초)까지 멈춘다.
	 * 레코드마다 시도하면 이 대기가 건수만큼 쌓이므로, 처음 시간 초과가 나면 나머지는 포기한다.
	 */
	public void publishInvalid(List<InvalidGpsEvent> invalids) {
		for (int i = 0; i < invalids.size(); i++) {
			InvalidGpsEvent inv = invalids.get(i);
			try {
				template.send(new ProducerRecord<>(props.topics().invalid(), null, inv.receivedTsMs(), inv.keyOrNull(),
						json.writeValueAsString(inv)))
						.whenComplete((result, ex) -> {
							if (ex != null) {
								metrics.dlqFailed(1);
								log.warn("DLQ 전송 실패: {}", ex.toString());
							}
						});
			}
			catch (RuntimeException ex) {
				if (isTimeout(ex)) {
					int abandoned = invalids.size() - i;
					metrics.dlqFailed(abandoned);
					log.warn("Kafka 에 붙지 못해 DLQ 전송을 멈춘다. {}건 포기: {}", abandoned, ex.toString());
					return;
				}
				metrics.dlqFailed(1); // 너무 큰 레코드 등 이 건만의 문제 → 다음 건은 계속 보낸다
				log.warn("DLQ 전송 실패: {}", ex.toString());
			}
		}
	}

	private static boolean isTimeout(RuntimeException ex) {
		return ex instanceof KafkaException ke && ke.contains(org.apache.kafka.common.errors.TimeoutException.class);
	}
}
