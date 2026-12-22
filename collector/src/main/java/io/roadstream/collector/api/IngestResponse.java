package io.roadstream.collector.api;

import java.util.List;

/**
 * 수집 응답. 일부만 정상이어도 202 와 함께 거부된 레코드의 위치·사유를 돌려준다(부분 수락).
 *
 * @param accepted 저장된 레코드 수
 * @param rejected 거부된 레코드 수
 * @param errors   거부된 레코드: 요청 배열에서의 위치(index), 사유, 문제 필드
 */
public record IngestResponse(int accepted, int rejected, List<RejectedRecord> errors) {

	public record RejectedRecord(int index, String reason, String field) {
	}
}
