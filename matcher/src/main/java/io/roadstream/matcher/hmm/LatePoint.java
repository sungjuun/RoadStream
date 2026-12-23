package io.roadstream.matcher.hmm;

/** 뒤에 잰 점보다 늦게 도착한 점. 그 시각의 경로가 확정되면 붙인다. 좌표는 평면(m). */
record LatePoint(long tsMs, double x, double y, double speedKmh) {
}
