package io.roadstream.matcher.eval;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import io.roadstream.matcher.network.LinkShape;
import tools.jackson.databind.JsonNode;

/** 시뮬레이터가 만든 links.geojson 을 DB 없이 바로 읽는다. 운영에서는 같은 파일을 적재한 PostGIS 에서 읽는다. */
public final class GeoJsonNetwork {

	private GeoJsonNetwork() {
	}

	public static List<LinkShape> read(Path file) throws IOException {
		List<LinkShape> links = new ArrayList<>();
		for (JsonNode feature : JsonLines.readTree(file).get("features")) {
			JsonNode properties = feature.get("properties");
			JsonNode coordinates = feature.get("geometry").get("coordinates");
			double[] lon = new double[coordinates.size()];
			double[] lat = new double[coordinates.size()];
			for (int i = 0; i < lon.length; i++) {
				lon[i] = coordinates.get(i).get(0).asDouble();
				lat[i] = coordinates.get(i).get(1).asDouble();
			}
			links.add(new LinkShape(properties.get("link_id").asString(), properties.get("u").asLong(),
					properties.get("v").asLong(), lon, lat));
		}
		return links;
	}
}
