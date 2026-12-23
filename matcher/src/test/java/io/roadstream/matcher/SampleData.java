package io.roadstream.matcher;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;

import io.roadstream.matcher.eval.Dataset;
import io.roadstream.matcher.eval.GeoJsonNetwork;
import io.roadstream.matcher.network.LinkShape;
import io.roadstream.matcher.network.RoadNetwork;

/** 저장소에 들어 있는 작은 표본(src/test/resources/sample). 여러 테스트가 함께 쓰도록 한 번만 읽는다. */
public final class SampleData {

	public static final List<LinkShape> LINKS;
	public static final RoadNetwork NETWORK;
	public static final Dataset DATA;

	static {
		try {
			Path folder = Path.of("src/test/resources/sample");
			LINKS = GeoJsonNetwork.read(folder.resolve("links.geojson.gz"));
			NETWORK = RoadNetwork.of(LINKS);
			DATA = Dataset.read(folder, NETWORK);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private SampleData() {
	}
}
