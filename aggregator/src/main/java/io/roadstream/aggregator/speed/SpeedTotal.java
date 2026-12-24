package io.roadstream.aggregator.speed;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * 한 링크의 5분 구간 하나에 모인 점의 합계. 점을 모두 저장하지 않아도 평균을 낼 수 있게 합과 개수만 둔다.
 *
 * <p>대표속도는 점 속도의 산술평균이다. 점이 일정한 간격으로 오므로 (달린 거리의 합 ÷ 머문 시간의 합)과 같은 값이 된다.
 * 식을 고른 과정은 ADR 0018 에 있다.
 *
 * <p>속도는 실수가 아니라 정수(0.001km/h 단위)로 더한다. 실수는 더하는 순서에 따라 끝자리가 달라지는데, 여러 차량의 점이
 * 섞이는 순서는 재시작할 때마다 다를 수 있다. 정수로 더하면 순서와 상관없이 언제나 같은 값이 나온다.
 *
 * <p>선 점은 따로도 센다. 점이 1초마다 오므로 그 수가 곧 차들이 신호 등에 서 있던 시간(초)이다.
 */
public final class SpeedTotal {

	/** 이보다 느리면 서 있는 것으로 본다(0.001km/h 단위). 멈춰 있어도 GPS 가 재는 속도는 0 근처에서 조금씩 흔들린다. */
	private static final int STOPPED_BELOW = 5_000;

	private static final byte FORMAT = 2;
	private static final int HEADER_BYTES = 1 + Long.BYTES + 3 * Integer.BYTES;

	private long speedSum; // 0.001km/h 단위
	private int points;
	private int stopped; // 그중 선 점
	private int publishedPoints; // 마지막으로 공개할 때의 점 수
	private long[] vehicles = {}; // 지나간 차량들. ID 를 64비트 숫자로 줄여 적는다

	public void add(String vehicleId, double speedKmh) {
		long speed = Math.round(speedKmh * 1000);
		speedSum += speed;
		points++;
		if (speed < STOPPED_BELOW) {
			stopped++;
		}
		long vehicle = hash(vehicleId);
		for (long known : vehicles) {
			if (known == vehicle) {
				return;
			}
		}
		vehicles = Arrays.copyOf(vehicles, vehicles.length + 1);
		vehicles[vehicles.length - 1] = vehicle;
	}

	/** 대표속도 (km/h, 소수 첫째 자리). */
	public double speedKmh() {
		return Math.round((double) speedSum / (points * 100L)) / 10.0;
	}

	/** 점 속도의 합 (km/h). 점 하나가 1초라서 달린 거리에 비례한다. */
	double speedSumKmh() {
		return speedSum / 1000.0;
	}

	public int points() {
		return points;
	}

	/** 그중 서 있던 점 수. */
	public int stopped() {
		return stopped;
	}

	/** 지나간 차량 수. 적으면 값이 실제와 다를 수 있어 함께 내보낸다. */
	public int vehicles() {
		return vehicles.length;
	}

	/** 마지막으로 공개한 뒤에 점이 더 왔는가. 한 번도 공개하지 않았으면 언제나 참이다. */
	public boolean hasNewPoints() {
		return points > publishedPoints;
	}

	public boolean wasPublished() {
		return publishedPoints > 0;
	}

	public void markPublished() {
		publishedPoints = points;
	}

	public byte[] toBytes() {
		ByteBuffer out = ByteBuffer.allocate(HEADER_BYTES + vehicles.length * Long.BYTES);
		out.put(FORMAT).putLong(speedSum).putInt(points).putInt(stopped).putInt(publishedPoints);
		out.asLongBuffer().put(vehicles);
		return out.array();
	}

	/** 형식이 달라 이어 쓸 수 없는 값이면 null. */
	public static SpeedTotal fromBytes(byte[] bytes) {
		ByteBuffer in = ByteBuffer.wrap(bytes);
		if (in.get() != FORMAT) {
			return null;
		}
		SpeedTotal total = new SpeedTotal();
		total.speedSum = in.getLong();
		total.points = in.getInt();
		total.stopped = in.getInt();
		total.publishedPoints = in.getInt();
		total.vehicles = new long[in.remaining() / Long.BYTES];
		in.asLongBuffer().get(total.vehicles);
		return total;
	}

	/** FNV-1a 64비트 해시. 한 구간에 차량이 1만 대여도 서로 다른 차가 같은 값이 될 확률은 1조 분의 3 이다. */
	private static long hash(String vehicleId) {
		long hash = 0xcbf29ce484222325L;
		for (int i = 0; i < vehicleId.length(); i++) {
			hash = (hash ^ vehicleId.charAt(i)) * 0x100000001b3L;
		}
		return hash;
	}
}
