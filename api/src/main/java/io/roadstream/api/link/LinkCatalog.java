package io.roadstream.api.link;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.DigestUtils;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 도로 링크 목록. 시작할 때 road_link 표에서 한 번 읽어 둔다. 도로망을 다시 적재했으면 api 도 다시 시작한다.
 */
@Component
public class LinkCatalog {

	/** 좌표는 소수점 아래 6자리(약 10cm)까지만 담는다. 지도에 그리기에 충분하다. */
	private static final String SELECT = """
			SELECT link_id, name, highway, length_m, speed_limit_kmh, ST_AsGeoJSON(geom, 6) AS geometry
			FROM road_link ORDER BY link_id
			""";

	private final Map<String, RoadType> roadTypes = new HashMap<>();
	private final byte[] geoJson;
	private final String etag;

	LinkCatalog(JdbcTemplate jdbc) {
		JsonMapper json = JsonMapper.builder().build();
		ObjectNode collection = json.createObjectNode().put("type", "FeatureCollection");
		ArrayNode features = collection.putArray("features");
		jdbc.query(SELECT, row -> {
			RoadType type = RoadType.of(row.getString("highway"), row.getString("name"));
			roadTypes.put(row.getString("link_id"), type);
			ObjectNode feature = features.addObject().put("type", "Feature");
			feature.set("geometry", json.readTree(row.getString("geometry")));
			feature.putObject("properties")
					.put("link_id", row.getString("link_id"))
					.put("name", row.getString("name"))
					.put("road_type", type.name())
					.put("length_m", Math.round(row.getDouble("length_m") * 10) / 10.0)
					.put("speed_limit_kmh", row.getDouble("speed_limit_kmh"));
		});
		if (features.isEmpty()) {
			throw new IllegalStateException("road_link 표가 비어 있다. 도로망을 먼저 적재한다 (simulator/README.md 의 도로망 준비)");
		}
		geoJson = json.writeValueAsBytes(collection);
		// 앞에 W/ 를 붙인 약한 태그여야 한다. 강한 태그는 바이트까지 같다는 뜻이라 Tomcat 이 응답을 압축하지 않는다
		etag = "W/\"" + DigestUtils.md5DigestAsHex(geoJson) + "\"";
	}

	/** 모든 링크의 모양과 이름 (GeoJSON FeatureCollection). */
	byte[] geoJson() {
		return geoJson;
	}

	/** 내용이 바뀌면 달라지는 표식. */
	String etag() {
		return etag;
	}

	/** 링크의 도로 종류. 지금 도로망에 없는 링크면 비어 있다. */
	public Optional<RoadType> roadType(String linkId) {
		return Optional.ofNullable(roadTypes.get(linkId));
	}
}
