package io.roadstream.matcher.hmm;

/**
 * HMM 점수식의 설정값. 바꾸면 정확도를 다시 재야 하므로 운영 설정(application.yml)에 두지 않고 코드에 둔다.
 *
 * @param candidateRadius    이 거리(m) 안의 링크만 후보로 본다
 * @param gpsSigma           GPS 위치 오차의 축별 표준편차(m). 평균 오차 10m 를 1.25 로 나눈 값
 * @param headingSigma       단말이 잰 방향과 도로 방향의 차이를 어느 정도까지 흔한 일로 볼지(도). 0 이면 방향을 쓰지 않는다
 * @param headingMinSpeedKmh 이보다 느리면 단말의 방향 값을 믿을 수 없어 쓰지 않는다
 * @param distanceBeta       예상 이동거리와 도로 주행거리의 차이를 어느 정도까지 흔한 일로 볼지(m)
 * @param distanceFromSpeed  예상 이동거리를 속도 × 시간으로 구할지(true), 두 점 사이 직선거리로 구할지(false)
 * @param stopPenalty        링크에 막 들어선 자리에 서 있다고 보는 후보의 벌점. 0 이면 쓰지 않는다
 */
public record HmmParams(double candidateRadius, double gpsSigma, double headingSigma, double headingMinSpeedKmh,
		double distanceBeta, boolean distanceFromSpeed, double stopPenalty) {

	/** 위치만 쓰는 표준 방식 (Newson & Krumm, 2009). */
	public static final HmmParams POSITION_ONLY = new HmmParams(50, 8, 0, 10, 3, false, 0);

	/** 진행 방향을 더한 방식. */
	public static final HmmParams WITH_HEADING = new HmmParams(50, 8, 20, 10, 3, false, 0);

	/** 진행 방향과 속도를 모두 쓰는 방식. */
	public static final HmmParams WITH_HEADING_AND_SPEED = new HmmParams(50, 8, 20, 10, 3, true, 0);

	/** 운영에서 쓰는 값: 방향, 속도, 정지 위치를 모두 본다. */
	public static final HmmParams DEFAULT = new HmmParams(50, 8, 20, 10, 3, true, 3);
}
