package io.roadstream.matcher.network;

/**
 * GPS 점 하나가 실제로 있었을 수 있는 자리.
 *
 * @param link     링크 번호 ({@link RoadNetwork#link})
 * @param offset   링크 시작점에서 진행 방향으로 잰 거리(m)
 * @param distance GPS 점에서 그 자리까지의 거리(m)
 * @param heading  그 자리에서 도로가 향하는 방위각(도)
 */
public record Candidate(int link, double offset, double distance, double heading) {
}
