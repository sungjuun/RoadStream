package io.roadstream.matcher.hmm;

/** 매칭 중에 세어 둘 만한 일. 앞의 셋은 결과가 나가지 않는 점이다. */
public enum MatchEvent {

	/** 이미 받은 점과 측정 시각이 같거나 거의 같다. 수집기가 at-least-once 라서 같은 점이 다시 올 수 있다. */
	DUPLICATE,
	/** 경로를 기억하는 시간보다 더 늦게 왔다. */
	TOO_LATE,
	/** 근처에 대상 도로가 없다. */
	NO_CANDIDATE,
	/** 오래 끊겼다 다시 와서 새 궤적으로 시작했다. */
	RESTART_AFTER_GAP,
	/** 어떤 후보로도 이어 달릴 수 없어 새 궤적으로 시작했다. */
	RESTART_NO_ROUTE
}
