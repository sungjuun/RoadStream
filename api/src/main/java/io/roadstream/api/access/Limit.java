package io.roadstream.api.access;

/**
 * 한 이용자가 부를 수 있는 횟수.
 *
 * @param perSecond 길게 이어서 부를 때 초당 몇 번까지
 * @param burst     쉬었다가 한꺼번에 부를 때 몇 번까지
 */
public record Limit(double perSecond, int burst) {

	public Limit {
		if (!(perSecond > 0) || burst < 1) {
			throw new IllegalArgumentException("per-second 는 0보다 크고 burst 는 1 이상이어야 한다: " + perSecond + ", " + burst);
		}
	}
}
