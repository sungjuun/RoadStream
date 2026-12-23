package io.roadstream.aggregator.stream;

import org.apache.kafka.streams.KafkaStreams;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.kafka.config.StreamsBuilderFactoryBean;
import org.springframework.stereotype.Component;

/**
 * 집계가 실제로 돌고 있는가. 상태를 되살리는 중(REBALANCING)이거나 멈췄으면 DOWN 이다.
 * readiness 그룹에 넣어(application.yml) docker-compose 가 "준비됨"을 판단하게 한다.
 */
@Component("stream")
public class StreamHealthIndicator extends AbstractHealthIndicator {

	private final StreamsBuilderFactoryBean streams;

	public StreamHealthIndicator(StreamsBuilderFactoryBean streams) {
		super("Kafka Streams 상태 확인 실패");
		this.streams = streams;
	}

	@Override
	protected void doHealthCheck(Health.Builder builder) {
		KafkaStreams kafkaStreams = streams.getKafkaStreams();
		KafkaStreams.State state = kafkaStreams == null ? KafkaStreams.State.CREATED : kafkaStreams.state();
		builder.status(state == KafkaStreams.State.RUNNING ? "UP" : "DOWN").withDetail("state", state.name());
	}
}
