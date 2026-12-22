package io.roadstream.collector.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.roadstream.collector.config.CollectorProperties;
import io.roadstream.collector.metrics.IngestMetrics;
import io.roadstream.collector.model.GpsEvent;
import io.roadstream.collector.model.InvalidGpsEvent;
import tools.jackson.databind.json.JsonMapper;

/** DLQ 전송이 실패할 때의 동작. Kafka 는 목 객체. */
@SuppressWarnings("unchecked")
class GpsPublisherTest {

	final KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
	final SimpleMeterRegistry registry = new SimpleMeterRegistry();
	final GpsPublisher publisher = new GpsPublisher(template, JsonMapper.builder().build(), defaultProps(),
			new IngestMetrics(registry));

	static CollectorProperties defaultProps() {
		return new Binder(new MapConfigurationPropertySource()).bindOrCreate("roadstream.collector", CollectorProperties.class);
	}

	static List<InvalidGpsEvent> invalids(int n) {
		return IntStream.range(0, n)
				.mapToObj(i -> new InvalidGpsEvent(GpsEvent.SCHEMA_VERSION, 0, "MISSING_FIELD", "ts", null, Map.of("n", i)))
				.toList();
	}

	double dlqFailed() {
		return registry.get("roadstream.gps.dlq.failed").counter().count();
	}

	/** Kafka 에 붙지 못하면 send() 한 번이 max.block.ms(5초) 동안 멈춘다. 건마다 되풀이하면 대기가 건수만큼 쌓인다. */
	@Test
	void stopsAtFirstTimeoutWhenKafkaIsUnreachable() {
		when(template.send(any(ProducerRecord.class)))
				.thenThrow(new KafkaException("Send failed", new TimeoutException("no metadata")));

		publisher.publishInvalid(invalids(5));

		verify(template, times(1)).send(any(ProducerRecord.class));
		assertThat(dlqFailed()).isEqualTo(5); // 포기한 건도 실패로 센다
	}

	@Test
	void oneBadRecordDoesNotStopTheRest() {
		when(template.send(any(ProducerRecord.class)))
				.thenThrow(new KafkaException("Send failed", new RecordTooLargeException("too large")))
				.thenReturn(CompletableFuture.completedFuture(null));

		publisher.publishInvalid(invalids(3));

		verify(template, times(3)).send(any(ProducerRecord.class));
		assertThat(dlqFailed()).isEqualTo(1);
	}
}
