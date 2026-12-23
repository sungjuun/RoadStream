package io.roadstream.aggregator.store;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import io.roadstream.aggregator.stream.LinkSpeed;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 대표속도 토픽을 읽어 두 저장소에 넣는다.
 *
 * <p>저장소마다 소비자 그룹이 달라 서로 기다리지 않는다. PostgreSQL 이 멈춰도 Redis 에는 계속 들어가고,
 * 되살아나면 멈춘 곳부터 이어 읽는다. 읽은 위치는 저장이 끝난 뒤에 넘어가므로 빠지는 값이 없다.
 */
@Component
class SpeedStoreListener {

	private static final Logger log = LoggerFactory.getLogger(SpeedStoreListener.class);
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final LatestSpeedStore latest;
	private final SpeedHistoryStore history;

	SpeedStoreListener(LatestSpeedStore latest, SpeedHistoryStore history) {
		this.latest = latest;
		this.history = history;
	}

	@KafkaListener(id = "redis-writer", groupId = "roadstream-speed-redis", topics = "${roadstream.aggregator.topics.speed}")
	void toRedis(List<String> messages) {
		latest.write(read(messages));
	}

	@KafkaListener(id = "postgres-writer", groupId = "roadstream-speed-postgres", topics = "${roadstream.aggregator.topics.speed}")
	void toPostgres(List<String> messages) {
		history.write(read(messages));
	}

	/** 읽을 수 없는 메시지는 건너뛴다. 저장에 실패하면 끝없이 다시 쓰므로, 영영 저장할 수 없는 것이 섞이면 뒤가 모두 막힌다. */
	private static List<LinkSpeed> read(List<String> messages) {
		List<LinkSpeed> speeds = new ArrayList<>(messages.size());
		for (String message : messages) {
			try {
				speeds.add(JSON.readValue(message, LinkSpeed.class));
			} catch (JacksonException | IllegalArgumentException e) { // 뒤의 것은 값이 비어 있을 때
				log.error("읽을 수 없는 메시지를 건너뛴다: {}", message, e);
			}
		}
		return speeds;
	}
}
