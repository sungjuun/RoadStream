package io.roadstream.collector.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * 토픽을 코드로 선언한다. 시작할 때 KafkaAdmin 이 없으면 만들고, 있으면 그대로 둔다.
 *
 * <p>파티션 수 = 하류(맵매칭) 병렬 처리의 최대 단위. 메시지 키가 vehicle_id 라서
 * 같은 차량은 항상 같은 파티션에 들어가 순서가 보장된다.
 */
@Configuration(proxyBeanMethods = false)
public class KafkaTopicsConfig {

	@Bean
	NewTopic gpsRawTopic(CollectorProperties props) {
		return topic(props.topics().raw(), props.topics());
	}

	@Bean
	NewTopic gpsInvalidTopic(CollectorProperties props) {
		return topic(props.topics().invalid(), props.topics());
	}

	private static NewTopic topic(String name, CollectorProperties.Topics t) {
		return TopicBuilder.name(name)
				.partitions(t.partitions())
				.replicas(t.replicas())
				.config(TopicConfig.RETENTION_MS_CONFIG, String.valueOf(t.retention().toMillis()))
				.config(TopicConfig.MESSAGE_TIMESTAMP_TYPE_CONFIG, "CreateTime")
				.build();
	}
}
