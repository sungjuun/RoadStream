package io.roadstream.collector.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.roadstream.collector.config.CollectorProperties;
import io.roadstream.collector.metrics.IngestMetrics;
import io.roadstream.collector.model.GpsEvent;
import io.roadstream.collector.model.InvalidGpsEvent;
import io.roadstream.collector.publish.GpsPublisher;
import io.roadstream.collector.publish.PublishFailedException;
import io.roadstream.collector.validation.GpsValidator;

/** 컨트롤러 + 예외 처리 + API 키 필터를 Kafka 없이 검증한다 (발행은 목 객체). */
class GpsControllerTest {

	static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-16T22:00:10Z"), ZoneOffset.UTC); // 07:00:10 KST

	static final String VALID = """
			{"vehicle_id":"V0001","ts":"2026-12-17T07:00:01.000+09:00","lat":37.557441,"lon":126.930054,"speed_kmh":63.6,"heading_deg":115.3}""";
	static final String OUT_OF_AREA = """
			{"vehicle_id":"V0002","ts":"2026-12-17T07:00:01.000+09:00","lat":35.18,"lon":129.08,"speed_kmh":10,"heading_deg":0}""";

	GpsPublisher publisher;
	SimpleMeterRegistry registry;
	MockMvc mvc;

	static CollectorProperties props(String apiKey, int maxBatch) {
		return new CollectorProperties(apiKey, maxBatch,
				new CollectorProperties.ServiceArea(37.40, 37.75, 126.70, 127.30),
				Duration.ofSeconds(60), Duration.ofHours(1), Duration.ofSeconds(10),
				new CollectorProperties.Topics("gps.raw.v1", "gps.invalid.v1", 6, (short) 1, Duration.ofDays(3)));
	}

	MockMvc build(CollectorProperties props) {
		publisher = mock(GpsPublisher.class);
		registry = new SimpleMeterRegistry();
		GpsController controller = new GpsController(new GpsValidator(props), publisher, props,
				new IngestMetrics(registry), CLOCK);
		return MockMvcBuilders.standaloneSetup(controller)
				.setControllerAdvice(new ApiExceptionHandler())
				.addFilters(new ApiKeyFilter(props))
				.build();
	}

	@BeforeEach
	void setUp() {
		mvc = build(props("test-key", 3));
	}

	@Test
	@SuppressWarnings("unchecked")
	void partialAcceptance() throws Exception {
		mvc.perform(post("/api/v1/gps").header(ApiKeyFilter.HEADER, "test-key")
				.contentType(MediaType.APPLICATION_JSON)
				.content("[" + VALID + "," + OUT_OF_AREA + ",\"not-an-object\"]"))
				.andExpect(status().isAccepted())
				.andExpect(jsonPath("$.accepted").value(1))
				.andExpect(jsonPath("$.rejected").value(2))
				.andExpect(jsonPath("$.errors[0].index").value(1))
				.andExpect(jsonPath("$.errors[0].reason").value("OUT_OF_AREA"))
				.andExpect(jsonPath("$.errors[1].index").value(2))
				.andExpect(jsonPath("$.errors[1].reason").value("NOT_AN_OBJECT"));

		ArgumentCaptor<List<GpsEvent>> valid = ArgumentCaptor.forClass(List.class);
		verify(publisher).publish(valid.capture());
		assertThat(valid.getValue()).singleElement()
				.satisfies(e -> assertThat(e.arrivalDelayMs()).isEqualTo(9_000));

		ArgumentCaptor<List<InvalidGpsEvent>> invalid = ArgumentCaptor.forClass(List.class);
		verify(publisher).publishInvalid(invalid.capture());
		assertThat(invalid.getValue()).extracting(InvalidGpsEvent::reason).containsExactly("OUT_OF_AREA", "NOT_AN_OBJECT");
		assertThat(invalid.getValue().get(0).keyOrNull()).isEqualTo("V0002");

		assertThat(registry.get("roadstream.gps.received").counter().count()).isEqualTo(3);
		assertThat(registry.get("roadstream.gps.accepted").counter().count()).isEqualTo(1);
		assertThat(registry.get("roadstream.gps.rejected").tag("reason", "OUT_OF_AREA").counter().count()).isEqualTo(1);
	}

	@Test
	void emptyBatchIsAccepted() throws Exception {
		mvc.perform(post("/api/v1/gps").header(ApiKeyFilter.HEADER, "test-key")
				.contentType(MediaType.APPLICATION_JSON).content("[]"))
				.andExpect(status().isAccepted())
				.andExpect(jsonPath("$.accepted").value(0));
	}

	@Test
	void malformedBodyIs400() throws Exception {
		mvc.perform(post("/api/v1/gps").header(ApiKeyFilter.HEADER, "test-key")
				.contentType(MediaType.APPLICATION_JSON).content(VALID)) // 배열이 아닌 객체 하나
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error").value("MALFORMED_JSON"));
		mvc.perform(post("/api/v1/gps").header(ApiKeyFilter.HEADER, "test-key")
				.contentType(MediaType.APPLICATION_JSON).content("[{broken"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void tooLargeBatchIs413AndNothingIsPublished() throws Exception {
		String four = "[" + String.join(",", VALID, VALID, VALID, VALID) + "]"; // 최대 3건
		mvc.perform(post("/api/v1/gps").header(ApiKeyFilter.HEADER, "test-key")
				.contentType(MediaType.APPLICATION_JSON).content(four))
				.andExpect(status().isContentTooLarge())
				.andExpect(jsonPath("$.error").value("BATCH_TOO_LARGE"));
		verify(publisher, never()).publish(anyList());
	}

	@Test
	void kafkaFailureIs503WithRetryAfter() throws Exception {
		doThrow(new PublishFailedException("down", null)).when(publisher).publish(anyList());
		mvc.perform(post("/api/v1/gps").header(ApiKeyFilter.HEADER, "test-key")
				.contentType(MediaType.APPLICATION_JSON).content("[" + VALID + "]"))
				.andExpect(status().isServiceUnavailable())
				.andExpect(header().string("Retry-After", "5"))
				.andExpect(jsonPath("$.error").value("KAFKA_UNAVAILABLE"));
	}

	@Test
	void missingOrWrongApiKeyIs401() throws Exception {
		mvc.perform(post("/api/v1/gps").contentType(MediaType.APPLICATION_JSON).content("[" + VALID + "]"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
		mvc.perform(post("/api/v1/gps").header(ApiKeyFilter.HEADER, "wrong")
				.contentType(MediaType.APPLICATION_JSON).content("[" + VALID + "]"))
				.andExpect(status().isUnauthorized());
		verify(publisher, never()).publish(anyList());
	}

	/** 인코딩하거나 ;파라미터를 끼워 넣어 모양만 바꾼 주소로도 키 검사를 피할 수 없다. */
	@ParameterizedTest
	@ValueSource(strings = { "/%61pi/v1/gps", "/%61%70%69/v1/gps", "/api;a=b/v1/gps" })
	void disguisedPathWithoutApiKeyIs401(String rawPath) throws Exception {
		mvc.perform(post(URI.create(rawPath)) // 문자열로 넘기면 % 가 다시 인코딩되므로 URI 로 넘긴다
				.contentType(MediaType.APPLICATION_JSON).content("[" + VALID + "]"))
				.andExpect(status().isUnauthorized());
		verify(publisher, never()).publish(anyList());
	}

	@Test
	void blankApiKeyDisablesAuth() throws Exception {
		MockMvc open = build(props("", 3));
		open.perform(post("/api/v1/gps").contentType(MediaType.APPLICATION_JSON).content("[" + VALID + "]"))
				.andExpect(status().isAccepted());
	}
}
