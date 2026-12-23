package io.roadstream.matcher.hmm;

/**
 * 링크가 확정된 점.
 *
 * @param tsMs     측정 시각 (epoch ms)
 * @param link     링크 번호
 * @param offset   링크 시작점에서 진행 방향으로 잰 거리(m)
 * @param distance GPS 점과 링크 사이 거리(m). 크면 매칭을 의심할 근거가 된다
 * @param speedKmh 단말이 잰 속도
 * @param late     늦게 도착해, 이미 확정된 경로에 시각으로 붙인 점인가
 */
public record MatchedPoint(long tsMs, int link, double offset, double distance, double speedKmh, boolean late) {
}
