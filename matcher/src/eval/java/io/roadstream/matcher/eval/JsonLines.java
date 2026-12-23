package io.roadstream.matcher.eval;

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

/** JSON 파일 읽기. 이름이 .gz 로 끝나면 압축을 풀며 읽는다(테스트 표본은 압축해 저장소에 둔다). */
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
		InputStream in = Files.newInputStream(file);
		return file.toString().endsWith(".gz") ? new GZIPInputStream(in) : in;
	}
}
