package io.roadstream.matcher.config;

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

import io.roadstream.matcher.hmm.VehicleMatcher.Timing;
import io.roadstream.matcher.metrics.MatchMetrics;
import io.roadstream.matcher.network.RoadNetwork;
import io.roadstream.matcher.stream.MatchTopology;

/** Kafka Streams 연결. 실행 설정은 application.yml 의 spring.kafka.streams 에 있다. */
@Configuration(proxyBeanMethods = false)
@EnableKafkaStreams
public class StreamConfig {

	private static final Logger log = LoggerFactory.getLogger(StreamConfig.class);

	@Bean
	MatchTopology matchTopology(StreamsBuilder builder, RoadNetwork network, MatcherProperties props, MatchMetrics metrics) {
		Timing timing = new Timing(props.lag(), props.maxGap(), props.lateLimit());
		MatchTopology topology = new MatchTopology(network, timing, props.silence(), metrics);
		topology.addTo(builder, props.topics().raw(), props.topics().matched());
		return topology;
	}

	/** 결과 토픽은 쓰는 쪽인 맵매칭이 만든다. 원시 위치 토픽은 수집기가 만든다. */
	@Bean
	NewTopic gpsMatchedTopic(MatcherProperties props) {
		MatcherProperties.Topics topics = props.topics();
		return TopicBuilder.name(topics.matched())
				.partitions(topics.partitions())
				.replicas(topics.replicas())
				.config(TopicConfig.RETENTION_MS_CONFIG, String.valueOf(topics.retention().toMillis()))
				.config(TopicConfig.MESSAGE_TIMESTAMP_TYPE_CONFIG, "CreateTime")
				.build();
	}

	/** 처리 스레드가 예기치 않게 죽으면 새 스레드로 바꾼다. 기본 동작은 매칭 전체를 멈추는 것이다. */
	@Bean
	StreamsBuilderFactoryBeanConfigurer replaceFailedThread() {
		return factory -> factory.setStreamsUncaughtExceptionHandler(error -> {
			log.error("처리 스레드가 죽어 새 스레드로 바꾼다", error);
			return StreamThreadExceptionResponse.REPLACE_THREAD;
		});
	}
}
