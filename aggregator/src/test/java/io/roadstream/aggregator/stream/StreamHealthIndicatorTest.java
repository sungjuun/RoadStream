package io.roadstream.aggregator.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.apache.kafka.streams.KafkaStreams;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.health.contributor.Status;
import org.springframework.kafka.config.StreamsBuilderFactoryBean;

/** docker-compose 의 상태 확인이 이 값을 본다. 상태를 되살리는 중에 준비됐다고 하면 안 된다. */
class StreamHealthIndicatorTest {

	final StreamsBuilderFactoryBean factory = mock(StreamsBuilderFactoryBean.class);
	final StreamHealthIndicator indicator = new StreamHealthIndicator(factory);

	@Test
	void notStartedYetIsDown() {
		assertThat(indicator.health().getStatus()).isEqualTo(Status.DOWN); // 시작 전에는 getKafkaStreams() 가 null 이다
	}

	@ParameterizedTest
	@EnumSource(KafkaStreams.State.class)
	void onlyRunningIsUp(KafkaStreams.State state) {
		KafkaStreams streams = mock(KafkaStreams.class);
		when(streams.state()).thenReturn(state);
		when(factory.getKafkaStreams()).thenReturn(streams);

		assertThat(indicator.health().getStatus()).isEqualTo(state == KafkaStreams.State.RUNNING ? Status.UP : Status.DOWN);
	}
}
