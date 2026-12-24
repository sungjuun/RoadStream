package io.roadstream.aggregator.eval;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Set;

import io.roadstream.aggregator.speed.LinkWindow;
import tools.jackson.databind.JsonNode;

/**
 * 도로가 막히기 시작한 20분. 앞 구간의 값을 섞는 식은 평균 오차가 작아도 막히기 시작할 때 늦게 따라갈 수 있어, 그때만 따로 잰다.
 * 언제 어느 링크가 막혔는지는 시뮬레이터가 남긴 run_meta.json 에 있다.
 */
final class JamOnset {

	/** 속도가 떨어지기 시작한 구간부터 네 구간. */
	private static final int WINDOWS = 4;
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("H:mm");

	private JamOnset() {
	}

	/** @return 막히기 시작한 때에 드는 링크×구간. 규칙마다 걸린 링크를 적지 않던 때의 기록이면 비어 있다 */
	static Set<LinkWindow> read(Path runMeta) throws IOException {
		Set<LinkWindow> windows = new HashSet<>();
		if (!Files.exists(runMeta)) {
			return windows;
		}
		JsonNode meta = JsonLines.readTree(runMeta);
		OffsetDateTime day = OffsetDateTime.parse(meta.at("/config/simulation/start").asString());
		Duration ramp = Duration.ofSeconds(Math.round(60 * meta.at("/config/congestion/ramp_minutes").asDouble()));
		for (JsonNode rule : meta.at("/config/congestion/rules")) {
			// time 은 가장 심하게 막히는 시간대("07:30-09:00")다. 속도는 그보다 ramp 만큼 먼저 떨어지기 시작한다
			LocalTime worst = LocalTime.parse(rule.get("time").asString().split("-")[0], TIME);
			long begins = day.with(worst).minus(ramp).toInstant().toEpochMilli();
			for (JsonNode linkId : meta.path("congested_links").path(rule.get("name").asString())) {
				LinkWindow first = LinkWindow.at(linkId.asString(), begins);
				for (int i = 0; i < WINDOWS; i++) {
					windows.add(new LinkWindow(first.linkId(), first.startMs() + i * LinkWindow.SIZE_MS));
				}
			}
		}
		return windows;
	}
}
