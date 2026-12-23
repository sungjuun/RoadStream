package io.roadstream.aggregator.eval;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

/** 시뮬레이터가 만든 links.geojson 에서 평가에 쓰는 값만 읽은 도로망. */
final class RoadLinks {

	/** @param name 도로명. 없으면 빈 문자열 */
	record Link(String id, long fromNode, long toNode, double lengthM, String highway, String name) {
	}

	private final Map<String, Link> byId = new LinkedHashMap<>();
	private final Map<Long, List<Link>> leaving = new HashMap<>();

	RoadLinks(Collection<Link> links) {
		for (Link link : links) {
			byId.put(link.id(), link);
			leaving.computeIfAbsent(link.fromNode(), node -> new ArrayList<>()).add(link);
		}
	}

	static RoadLinks read(Path file) throws IOException {
		List<Link> links = new ArrayList<>();
		for (JsonNode feature : JsonLines.readTree(file).get("features")) {
			JsonNode p = feature.get("properties");
			links.add(new Link(p.get("link_id").asString(), p.get("u").asLong(), p.get("v").asLong(), p.get("length_m").asDouble(),
					p.get("highway").asString(), p.path("name").asString("")));
		}
		return new RoadLinks(links);
	}

	Link get(String linkId) {
		return byId.get(linkId);
	}

	Collection<Link> all() {
		return byId.values();
	}

	/** 이 노드에서 출발하는 링크. */
	List<Link> leaving(long node) {
		return leaving.getOrDefault(node, List.of());
	}
}
