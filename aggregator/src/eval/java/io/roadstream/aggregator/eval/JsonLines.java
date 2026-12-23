package io.roadstream.aggregator.eval;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** JSON 파일 읽기. 압축한 파일(.gz)만 있으면 풀면서 읽는다(테스트 표본은 압축해 저장소에 둔다). */
final class JsonLines {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private JsonLines() {
	}

	/** 한 줄에 하나씩 적힌 JSON 을 차례로 넘긴다. */
	static void forEach(Path file, Consumer<JsonNode> consumer) throws IOException {
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(open(file), StandardCharsets.UTF_8))) {
			for (String line = reader.readLine(); line != null; line = reader.readLine()) {
				consumer.accept(JSON.readTree(line));
			}
		}
	}

	static JsonNode readTree(Path file) throws IOException {
		try (InputStream in = open(file)) {
			return JSON.readTree(in);
		}
	}

	private static InputStream open(Path file) throws IOException {
		return Files.exists(file) ? Files.newInputStream(file) : new GZIPInputStream(Files.newInputStream(Path.of(file + ".gz")));
	}
}
