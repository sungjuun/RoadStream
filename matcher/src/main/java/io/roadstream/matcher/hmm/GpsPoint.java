package io.roadstream.matcher.hmm;

/**
 * 차량이 보낸 위치 한 점.
 *
 * @param tsMs       측정 시각 (epoch ms)
 * @param lon        경도 (WGS84)
 * @param lat        위도 (WGS84)
 * @param speedKmh   단말이 잰 속도
 * @param headingDeg 진행 방향. 북쪽이 0도, 시계 방향
 */
public record GpsPoint(long tsMs, double lon, double lat, double speedKmh, double headingDeg) {
}
