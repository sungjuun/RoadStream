package io.roadstream.collector;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

/** 실제 서버(Tomcat)를 Kafka 없이 띄워 장애 때의 동작을 확인한다. Docker 가 필요 없다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"roadstream.collector.api-key=it-key",
		"spring.kafka.bootstrap-servers=localhost:1", // 아무도 듣지 않는 포트
		"spring.kafka.admin.auto-create=false", // 시작할 때 토픽 생성을 기다리지 않게
		"spring.kafka.producer.properties.max.block.ms=300" })
class KafkaUnavailableTest {

	@Value("${local.server.port}")
	int port;

	@Test
	void readinessIsDownButLivenessStaysUp() throws Exception {
		HttpResponse<String> readiness = send(request("/actuator/health/readiness"));
		assertThat(readiness.statusCode()).isEqualTo(503);
		assertThat(readiness.body()).contains("\"kafka\"").contains("DOWN");

		assertThat(send(request("/actuator/health/liveness")).statusCode()).isEqualTo(200);
	}

	@Test
	void validBatchIs503WithRetryAfter() throws Exception {
		String record = """
				{"vehicle_id":"V0001","ts":"%s","lat":37.5574,"lon":126.93,"speed_kmh":40.0,"heading_deg":90.0}"""
				.formatted(OffsetDateTime.now(ZoneOffset.ofHours(9)));
		HttpResponse<String> resp = send(post("/api/v1/gps", "[" + record + "]").header("X-Api-Key", "it-key"));

		assertThat(resp.statusCode()).isEqualTo(503);
		assertThat(resp.headers().firstValue("Retry-After")).hasValue("5");
	}

	/** 주소 해석은 서버마다 다를 수 있어 MockMvc 뿐 아니라 실제 Tomcat 으로도 확인한다. */
	@Test
	void disguisedPathWithoutApiKeyIs401() throws Exception {
		assertThat(send(post("/%61pi/v1/gps", "[]")).statusCode()).isEqualTo(401);
		assertThat(send(post("/api;a=b/v1/gps", "[]")).statusCode()).isEqualTo(401);
	}

	HttpRequest.Builder request(String rawPath) {
		return HttpRequest.newBuilder(URI.create("http://localhost:" + port + rawPath));
	}

	HttpRequest.Builder post(String rawPath, String json) {
		return request(rawPath).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json));
	}

	static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
		return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
	}
}
