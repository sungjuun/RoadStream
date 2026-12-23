package io.roadstream.matcher.hmm;

import java.nio.ByteBuffer;
import java.util.Map;

/**
 * 차량 상태를 바이트로 바꾸고 되돌린다. 점이 올 때마다 하는 일이라 JSON 대신 작고 빠른 이진 형식을 쓴다.
 *
 * <p>맨 앞에 형식 번호와 도로망 지문을 적는다. 상태 안의 링크는 번호로 적혀 있어, 도로망이 바뀌면 같은 번호가
 * 다른 링크를 가리키기 때문이다.
 */
public final class VehicleStateCodec {

	private static final byte FORMAT = 1;
	private static final int HEADER_BYTES = 1 + 8 + 8 + 1;
	private static final int LAYER_BYTES = 8 + 8 + 8 + 8 + 2;
	private static final int CANDIDATE_BYTES = 4 + 4 + 4 + 2;
	private static final int PATH_BYTES = 8 + 4;
	private static final int LATE_POINT_BYTES = 8 + 8 + 8 + 8;

	private final long networkFingerprint;

	public VehicleStateCodec(long networkFingerprint) {
		this.networkFingerprint = networkFingerprint;
	}

	public byte[] write(VehicleState state) {
		int candidates = state.layers.stream().mapToInt(Layer::size).sum();
		ByteBuffer out = ByteBuffer.allocate(HEADER_BYTES + 4 * Integer.BYTES
				+ state.layers.size() * LAYER_BYTES + candidates * CANDIDATE_BYTES + state.scores.length * Double.BYTES
				+ state.path.size() * PATH_BYTES + state.waiting.size() * LATE_POINT_BYTES);
		out.put(FORMAT).putLong(networkFingerprint).putLong(state.latestTsMs).put((byte) (state.firstDecided ? 1 : 0));
		out.putInt(state.layers.size());
		for (Layer layer : state.layers) {
			out.putLong(layer.tsMs()).putDouble(layer.x()).putDouble(layer.y()).putDouble(layer.speedKmh());
			out.putShort((short) layer.size());
			for (int i = 0; i < layer.size(); i++) {
				out.putInt(layer.links()[i]).putFloat(layer.offsets()[i]).putFloat(layer.distances()[i]).putShort(layer.previous()[i]);
			}
		}
		out.putInt(state.scores.length);
		for (double score : state.scores) {
			out.putDouble(score);
		}
		out.putInt(state.path.size());
		for (Map.Entry<Long, Integer> point : state.path.entrySet()) {
			out.putLong(point.getKey()).putInt(point.getValue());
		}
		out.putInt(state.waiting.size());
		for (LatePoint point : state.waiting) {
			out.putLong(point.tsMs()).putDouble(point.x()).putDouble(point.y()).putDouble(point.speedKmh());
		}
		return out.array();
	}

	/** 형식이나 도로망이 달라 이어 쓸 수 없는 상태면 null. */
	public VehicleState read(byte[] bytes) {
		ByteBuffer in = ByteBuffer.wrap(bytes);
		if (in.get() != FORMAT || in.getLong() != networkFingerprint) {
			return null;
		}
		VehicleState state = new VehicleState();
		state.latestTsMs = in.getLong();
		state.firstDecided = in.get() == 1;
		int layers = in.getInt();
		for (int i = 0; i < layers; i++) {
			state.layers.add(readLayer(in));
		}
		state.scores = new double[in.getInt()];
		for (int i = 0; i < state.scores.length; i++) {
			state.scores[i] = in.getDouble();
		}
		int path = in.getInt();
		for (int i = 0; i < path; i++) {
			state.path.put(in.getLong(), in.getInt());
		}
		int waiting = in.getInt();
		for (int i = 0; i < waiting; i++) {
			state.waiting.add(new LatePoint(in.getLong(), in.getDouble(), in.getDouble(), in.getDouble()));
		}
		return state;
	}

	private static Layer readLayer(ByteBuffer in) {
		long tsMs = in.getLong();
		double x = in.getDouble();
		double y = in.getDouble();
		double speedKmh = in.getDouble();
		int size = in.getShort();
		Layer layer = new Layer(tsMs, x, y, speedKmh, new int[size], new float[size], new float[size], new short[size]);
		for (int i = 0; i < size; i++) {
			layer.links()[i] = in.getInt();
			layer.offsets()[i] = in.getFloat();
			layer.distances()[i] = in.getFloat();
			layer.previous()[i] = in.getShort();
		}
		return layer;
	}
}
