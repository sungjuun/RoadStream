package io.roadstream.api.access;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 누가 무엇을 얼마나 부를 수 있는지 정한다 (ADR 0035).
 *
 * <p>지도가 쓰는 두 주소는 키 없이 누구나 부른다. 브라우저에 넣은 키는 누구나 볼 수 있어 비밀이 되지 못하기 때문이다. 나머지는 모두
 * 키가 있어야 한다. 열어 줄 것을 적는 쪽이라, 새 주소를 만들고 여기에 적는 것을 잊어도 열리지 않는다.
 *
 * <p>맞는 키로 부르면 키마다, 아니면 접속 주소마다 센다. 틀린 키도 주소로 세므로 키를 마구 넣어 보는 것도 함께 느려진다.
 *
 * <p>주소는 컨트롤러와 같은 해석기(PathPattern)로 가린다. 글자로 비교하면 /%61pi/... 처럼 바꿔 쓴 주소가 검사를 피해 간다.
 *
 * <p>지표 roadstream_api_access_total 은 이용자(키 이름, 키가 없으면 anonymous)와 결과(allowed, limited, no_key, wrong_key)별 요청
 * 수다. 접속 주소는 개인을 가리킬 수 있어 남기지 않고, 최근 1분 동안 막힌 주소의 수만 roadstream_api_limited_addresses 로 낸다.
 */
@Component
class AccessFilter extends OncePerRequestFilter {

	static final String HEADER = "X-Api-Key";

	/** 발급할 때 이 이름은 쓰지 못한다 (api_key.sql). */
	private static final String ANONYMOUS = "anonymous";

	private static final PathPattern API = PathPatternParser.defaultInstance.parse("/api/**");
	private static final List<PathPattern> OPEN = List.of(
			PathPatternParser.defaultInstance.parse("/api/v1/links"),
			PathPatternParser.defaultInstance.parse("/api/v1/speeds/latest"));

	private final ApiKeys keys;
	private final RateLimiter addresses;
	private final RateLimiter keyed;
	private final MeterRegistry registry;

	AccessFilter(ApiKeys keys, AccessProperties properties, MeterRegistry registry) {
		this.keys = keys;
		this.addresses = new RateLimiter(properties.anonymous(), properties.maxClients(), System::nanoTime);
		this.keyed = new RateLimiter(properties.keyed(), properties.maxClients(), System::nanoTime);
		this.registry = registry;
		Gauge.builder("roadstream.api.limited.addresses", addresses::recentlyRefused)
				.description("최근 1분 동안 한도를 넘어 막힌 접속 주소의 수").register(registry);
	}

	@Scheduled(fixedDelayString = "PT10S")
	void forgetIdleClients() {
		addresses.forgetIdle();
		keyed.forgetIdle();
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !API.matches(pathOf(request));
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String key = request.getHeader(HEADER);
		Optional<String> name = key == null ? Optional.empty() : keys.nameOf(key);
		String client = name.orElse(ANONYMOUS);

		long wait = name.isPresent() ? keyed.secondsToWait(client) : addresses.secondsToWait(ClientAddress.group(request.getRemoteAddr()));
		if (wait > 0) {
			count(client, "limited");
			response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(wait));
			refuse(response, HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS", "너무 자주 불렀다. Retry-After 초 뒤에 다시 요청한다");
		} else if (key != null && name.isEmpty()) {
			count(client, "wrong_key"); // 열린 주소라도 알려 준다. 그냥 받아 주면 키가 틀린 줄 모르고 낮은 한도에 걸린다
			refuse(response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "X-Api-Key 가 틀렸거나 없앤 키다");
		} else if (name.isEmpty() && !isOpen(request)) {
			count(client, "no_key");
			refuse(response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "X-Api-Key 헤더에 발급받은 키가 있어야 한다");
		} else {
			count(client, "allowed");
			chain.doFilter(request, response);
		}
	}

	private static boolean isOpen(HttpServletRequest request) {
		PathContainer path = pathOf(request);
		return OPEN.stream().anyMatch(pattern -> pattern.matches(path));
	}

	private static PathContainer pathOf(HttpServletRequest request) {
		return ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
	}

	private void count(String client, String result) {
		registry.counter("roadstream.api.access", "client", client, "result", result).increment();
	}

	private static void refuse(HttpServletResponse response, HttpStatus status, String error, String message) throws IOException {
		response.setStatus(status.value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.getWriter().write("{\"error\":\"" + error + "\",\"message\":\"" + message + "\"}");
	}
}
