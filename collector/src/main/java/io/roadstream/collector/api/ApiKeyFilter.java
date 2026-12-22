package io.roadstream.collector.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import io.roadstream.collector.config.CollectorProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * /api/** 요청의 X-Api-Key 헤더를 검사한다. 키는 .env 의 COLLECTOR_API_KEY.
 * 단말별 키 발급·폐기는 범위 밖이라 공유 키 하나만 쓴다.
 *
 * <p>검사 대상인지는 컨트롤러 매핑과 같은 해석기(PathPattern)로 판단한다. 요청 주소 원문을 문자열로 비교하면
 * /%61pi/v1/gps 처럼 글자를 인코딩한 주소가 필터는 지나치고 컨트롤러에는 도달해, 키 없이 API 를 쓸 수 있다.
 *
 * <p>비교는 MessageDigest.isEqual(상수 시간 비교)로 한다. 일반 문자열 비교는 앞에서부터 다른 글자를 만나면
 * 바로 끝나서, 응답 시간 차이로 키를 한 글자씩 추측하는 타이밍 공격에 약하다.
 */
@Component
public class ApiKeyFilter extends OncePerRequestFilter {

	public static final String HEADER = "X-Api-Key";
	private static final Logger log = LoggerFactory.getLogger(ApiKeyFilter.class);
	private static final PathPattern API_PATHS = PathPatternParser.defaultInstance.parse("/api/**");

	private final CollectorProperties props;
	private final byte[] expected;

	public ApiKeyFilter(CollectorProperties props) {
		this.props = props;
		this.expected = props.authEnabled() ? props.apiKey().getBytes(StandardCharsets.UTF_8) : new byte[0];
		if (!props.authEnabled()) {
			log.warn("COLLECTOR_API_KEY 가 비어 있어 수집 API 인증이 꺼져 있다 (로컬 개발 전용)");
		}
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !props.authEnabled() || !isApiPath(request);
	}

	private static boolean isApiPath(HttpServletRequest request) {
		return API_PATHS.matches(ServletRequestPathUtils.parseAndCache(request).pathWithinApplication());
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String given = request.getHeader(HEADER);
		if (given != null && MessageDigest.isEqual(expected, given.getBytes(StandardCharsets.UTF_8))) {
			chain.doFilter(request, response);
			return;
		}
		response.setStatus(HttpStatus.UNAUTHORIZED.value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.getWriter().write("{\"error\":\"UNAUTHORIZED\",\"message\":\"X-Api-Key 헤더가 없거나 틀렸다\"}");
	}
}
