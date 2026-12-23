package io.roadstream.matcher.network;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.io.ParseException;
import org.locationtech.jts.io.WKBReader;

/**
 * PostGIS 의 road_link 표에서 도로망을 읽는다.
 * 시작할 때 한 번만 읽으므로 연결을 여러 개 유지하는 커넥션 풀은 두지 않는다.
 */
public final class PostgisNetworkReader {

	private PostgisNetworkReader() {
	}

	public static List<LinkShape> read(String url, String username, String password) {
		String sql = "SELECT link_id, from_node, to_node, ST_AsBinary(geom) AS geom FROM road_link";
		List<LinkShape> links = new ArrayList<>();
		try (Connection connection = DriverManager.getConnection(url, username, password);
				Statement statement = connection.createStatement();
				ResultSet row = statement.executeQuery(sql)) {
			WKBReader wkb = new WKBReader();
			while (row.next()) {
				Geometry line = wkb.read(row.getBytes("geom"));
				double[] lon = new double[line.getNumPoints()];
				double[] lat = new double[line.getNumPoints()];
				for (int i = 0; i < lon.length; i++) {
					lon[i] = line.getCoordinates()[i].x;
					lat[i] = line.getCoordinates()[i].y;
				}
				links.add(new LinkShape(row.getString("link_id"), row.getLong("from_node"), row.getLong("to_node"), lon, lat));
			}
		} catch (SQLException | ParseException e) {
			throw new IllegalStateException("도로망을 읽지 못했다 (" + url + "). road_link 표가 적재됐는지 확인한다", e);
		}
		return links;
	}
}
