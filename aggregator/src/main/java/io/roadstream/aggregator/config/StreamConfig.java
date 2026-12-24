package io.roadstream.aggregator.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.errors.StreamsUncaughtExceptionHandler.StreamThreadExceptionResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafkaStreams;
import org.springframework.kafka.config.StreamsBuilderFactoryBeanConfigurer;
import org.springframework.kafka.config.TopicBuilder;

import io.roadstream.aggregator.metrics.AggregateMetrics;
import io.roadstream.aggregator.speed.SpeedEstimator;
import io.roadstream.aggregator.stream.SpeedTopology;

/** Kafka Streams 연결. 실행 설정은 application.yml 의 spring.kafka.streams 에 있다. */
@Configuration(proxyBeanMethods = false)
@EnableKafkaStreams
public class StreamConfig {

	private static final Logger log = LoggerFactory.getLogger(StreamConfig.class);

	@Bean
	SpeedTopology speedTopology(StreamsBuilder builder, AggregatorProperties props, AggregateMetrics metrics) {
		log.info("GPS 를 보내는 차의 비율: {}", props.probeShare());
		SpeedTopology topology = new SpeedTopology(props.publishDelay(), props.correctionLimit(), new SpeedEstimator(props.probeShare()), metrics);
		topology.addTo(builder, props.topics().matched(), props.topics().speed(), props.topics().partitions());
		return topology;
	}

	/** 결과 토픽은 쓰는 쪽인 집계가 만든다. 매칭 결과 토픽은 맵매칭이 만든다. */
	@Bean
	NewTopic linkSpeedTopic(AggregatorProperties props) {
		AggregatorProperties.Topics topics = props.topics();
		return TopicBuilder.name(topics.speed())
				.partitions(topics.partitions())
				.replicas(topics.replicas())
				.config(TopicConfig.RETENTION_MS_CONFIG, String.valueOf(topics.retention().toMillis()))
				.config(TopicConfig.MESSAGE_TIMESTAMP_TYPE_CONFIG, "CreateTime")
				.build();
	}

	/** 처리 스레드가 예기치 않게 죽으면 새 스레드로 바꾼다. 기본 동작은 집계 전체를 멈추는 것이다. */
	@Bean
	StreamsBuilderFactoryBeanConfigurer replaceFailedThread() {
		return factory -> factory.setStreamsUncaughtExceptionHandler(error -> {
			log.error("처리 스레드가 죽어 새 스레드로 바꾼다", error);
			return StreamThreadExceptionResponse.REPLACE_THREAD;
		});
	}
}
