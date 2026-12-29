package io.roadstream.api.access;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.InstantSource;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * 발급한 API 키의 목록. 발급과 폐기는 infra/db/api_key.sql 의 함수로 한다.
 *
 * <p>DB 에는 키가 아니라 SHA-256 해시만 있어, 표가 새어 나가도 키를 쓸 수 없다. 비밀번호에 쓰는 느린 해시(bcrypt)는 짐작할 수 있는
 * 값을 지키려는 것이다. 이 키는 무작위 122비트라 짐작할 수 없고, 요청마다 확인하므로 빨라야 한다.
 *
 * <p>요청마다 DB 에 묻지 않고 5초마다 읽어 둔 목록을 본다. DB 가 멈추면 마지막 목록을 계속 쓴다. 그동안 없앤 키가 통할 수 있어, 언제
 * 읽은 목록인지를 roadstream_api_keys_loaded_seconds 로 알린다.
 */
@Component
class ApiKeys implements SmartInitializingSingleton {

	private static final Logger log = LoggerFactory.getLogger(ApiKeys.class);

	private final ObjectProvider<JdbcTemplate> jdbc;
	private final InstantSource clock;

	private volatile Map<String, String> namesByHash;
	private volatile long loadedAtSeconds;
	private boolean failing;

	/** 필터가 쓰는 부품이라 웹 서버와 함께 일찍 만들어진다. DB 접속까지 그때 만들지 않게, 쓸 때 꺼낸다. */
	ApiKeys(ObjectProvider<JdbcTemplate> jdbc, InstantSource clock, MeterRegistry registry) {
		this.jdbc = jdbc;
		this.clock = clock;
		Gauge.builder("roadstream.api.keys.loaded", () -> loadedAtSeconds)
				.baseUnit("seconds").description("API 키 목록을 마지막으로 읽은 시각").register(registry);
	}

	/** 요청을 받기 전에 한 번은 읽어야 뜬다. 목록 없이 뜨면 맞는 키까지 틀렸다고 하게 된다. */
	@Override
	public void afterSingletonsInstantiated() {
		load();
	}

	@Scheduled(fixedDelayString = "${roadstream.api.access.key-refresh-interval}")
	void reload() {
		try {
			load();
			if (failing) {
				log.info("API 키 목록을 다시 읽는다");
				failing = false;
			}
		} catch (DataAccessException e) {
			if (!failing) {
				log.warn("API 키 목록을 읽지 못했다. 다시 읽을 때까지 마지막 목록을 쓴다", e);
				failing = true;
			}
		}
	}

	private void load() {
		namesByHash = jdbc.getObject().query("SELECT key_sha256, name FROM api_key", (row, n) -> Map.entry(row.getString(1), row.getString(2)))
				.stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
		loadedAtSeconds = clock.instant().getEpochSecond();
	}

	/** 키의 이름. 발급한 적이 없거나 없앤 키면 비어 있다. */
	Optional<String> nameOf(String key) {
		return Optional.ofNullable(namesByHash.get(sha256(key)));
	}

	private static String sha256(String value) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e); // 모든 자바에 있다
		}
	}
}
