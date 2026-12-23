package io.roadstream.matcher.network;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.roadstream.matcher.TestNetworks;
import io.roadstream.matcher.hmm.GpsPoint;

class RoadNetworkTest {

	/*
	 * 동서로 뻗은 양방향 도로 A(0~200m) 끝에서 북쪽으로 일방통행 B(100m) 가 갈라지고, C 가 B 끝에서 A 시작점으로 돌아온다.
	 */
	final RoadNetwork network = new TestNetworks()
			.twoWay("A", 0, 0, 100, 0, 200, 0)
			.oneway("B", 200, 0, 200, 100)
			.oneway("C", 200, 100, 0, 100, 0, 0)
			.build();

	@Test
	void projectsPointToNearestPlaceOnLink() {
		Candidate c = at("A", 150, 8);

		assertThat(c.offset()).isCloseTo(150, within(0.1));
		assertThat(c.distance()).isCloseTo(8, within(0.1));
		assertThat(c.heading()).isCloseTo(90, within(0.1)); // 동쪽
	}

	@Test
	void oppositeDirectionHasSameDistanceButReversedOffsetAndHeading() {
		Candidate back = at("A-back", 150, 8);

		assertThat(back.distance()).isCloseTo(8, within(0.1));
		assertThat(back.offset()).isCloseTo(50, within(0.1));
		assertThat(back.heading()).isCloseTo(270, within(0.1)); // 서쪽
	}

	@Test
	void pointBeyondLinkEndSnapsToTheEnd() {
		Candidate c = at("A", 230, 0);

		assertThat(c.offset()).isCloseTo(200, within(0.1));
		assertThat(c.distance()).isCloseTo(30, within(0.1));
	}

	@Test
	void findsOnlyLinksWithinRadius() {
		assertThat(ids(100, 10, 30)).containsExactly("A", "A-back");
		assertThat(ids(190, 10, 30)).containsExactly("A", "A-back", "B");
		assertThat(ids(100, 50, 30)).isEmpty();
	}

	@Test
	void diagonalLinkIsNotFoundOnlyBecauseItsBoundingBoxIsNear() {
		RoadNetwork diagonal = new TestNetworks().oneway("D", 0, 0, 300, 300).build();
		GpsPoint corner = TestNetworks.gps(0, 280, 20, 0, 0); // 사각형 범위 안이지만 대각선에서는 멀다

		assertThat(diagonal.candidates(diagonal.projection().x(corner.lon()), diagonal.projection().y(corner.lat()), 50)).isEmpty();
	}

	@Test
	void routeDistanceFollowsRoadDirection() {
		assertThat(route("A", 50, "A", 80)).isCloseTo(30, within(0.1));
		assertThat(route("A", 150, "B", 40)).isCloseTo(50 + 40, within(0.1));
		// 같은 링크의 뒤쪽 자리: 링크 끝에서 반대 방향 링크로 돌아 한 바퀴(양방향 도로라 200m 끝에서 되돌아온다)
		assertThat(route("A", 80, "A", 50)).isCloseTo(120 + 200 + 50, within(0.1));
		// 일방통행 B 를 거꾸로 갈 수 없으므로 C 와 A 를 지나 돌아온다
		assertThat(route("B", 60, "B", 20)).isCloseTo(40 + 300 + 200 + 20, within(0.1));
	}

	@Test
	void unreachablePlaceIsInfinitelyFar() {
		RoadNetwork twoRoads = new TestNetworks().oneway("N", 0, 0, 0, 100).oneway("S", 500, 0, 500, 100).build();

		assertThat(twoRoads.routeDistance(0, 0, 1, 0)).isInfinite();
	}

	@Test
	void linkNumberDoesNotDependOnReadingOrder() {
		TestNetworks shapes = new TestNetworks().oneway("b", 0, 0, 100, 0).oneway("a", 100, 0, 200, 0);
		List<LinkShape> reversed = List.of(shapes.shapes().get(1), shapes.shapes().get(0));

		assertThat(RoadNetwork.of(reversed).links()).extracting(RoadLink::id).containsExactly("a", "b");
		assertThat(shapes.build().links()).extracting(RoadLink::id).containsExactly("a", "b");
	}

	@Test
	void rejectsEmptyNetwork() {
		assertThatThrownBy(() -> RoadNetwork.of(List.of())).isInstanceOf(IllegalArgumentException.class);
	}

	private Candidate at(String linkId, double x, double y) {
		GpsPoint p = TestNetworks.gps(0, x, y, 0, 0);
		return link(linkId).project(network.projection().x(p.lon()), network.projection().y(p.lat()));
	}

	private List<String> ids(double x, double y, double radius) {
		GpsPoint p = TestNetworks.gps(0, x, y, 0, 0);
		return network.candidates(network.projection().x(p.lon()), network.projection().y(p.lat()), radius).stream()
				.map(c -> network.link(c.link()).id()).toList();
	}

	private double route(String from, double fromOffset, String to, double toOffset) {
		return network.routeDistance(link(from).index(), fromOffset, link(to).index(), toOffset);
	}

	private RoadLink link(String id) {
		return network.links().stream().filter(l -> l.id().equals(id)).findFirst().orElseThrow();
	}
}
