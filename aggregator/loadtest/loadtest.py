"""집계 처리량과 재시작 시험 (사용법은 aggregator/README.md). 표준 라이브러리만 쓴다.

  throughput  맵매칭 결과를 Kafka 에 미리 쌓아 두고, 집계가 얼마나 빨리 소화하는지 잰다.
  live        차량마다 1초에 한 점씩 실제 속도로 보내, 맵매칭부터 API 까지 밀리지 않는지와 값이 언제 보이는지 잰다.
  restart     같은 입력을 두 번 처리한다. 두 번째에는 도중에 집계를 강제 종료(kill -9)하고 PostgreSQL 도 멈춘다.
              PostgreSQL 에 저장된 값이 첫 번째와 모두 같은지 대조한다.

입력은 시뮬레이터의 GPS 기록을 실제 맵매칭에 통과시켜 만든다. 집계는 레코드 타임스탬프(측정 시각)로 5분 구간을 정하는데,
Kafka 의 콘솔 도구로 직접 넣으면 타임스탬프가 넣은 시각이 되기 때문이다.
기록을 복사해 차량 수를 늘리고 Kafka 에 넣는 코드는 맵매칭 시험 도구(matcher/loadtest)의 것을 그대로 쓴다.
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import time
import urllib.error
import urllib.request
from collections import Counter
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "matcher/loadtest"))
import loadtest as matching  # noqa: E402  이 파일이 아니라 바로 위에서 찾을 곳으로 정한 맵매칭의 것이다

WINDOW_S = 300
POINTS = "roadstream_aggregate_points_total"
MATCHED = "roadstream_match_matched_total"
KAFKA_BYTES = "kafka_producer_outgoing_byte_total"


def compose(args, *command):
    base = ["docker", "compose", "--env-file", str(args.env_file), "-f", "infra/docker-compose.yml", "-f", "aggregator/loadtest/compose.yml"]
    done = subprocess.run([*base, *command], cwd=ROOT, capture_output=True, text=True, encoding="utf-8")
    if done.returncode != 0:
        sys.exit(done.stderr)


def docker(*command):
    return subprocess.run(["docker", *command], check=True, capture_output=True, text=True, encoding="utf-8").stdout


class Service:
    """지표를 읽을 수 있는 맵매칭이나 집계 컨테이너."""

    def __init__(self, container, port):
        self.container, self.port = container, port

    @classmethod
    def run(cls, args, service, name, inner_port, settings):
        """설정을 바꿔 따로 띄운다. 이름마다 소비자 그룹이 달라 같은 토픽을 처음부터 다시 읽는다."""
        started = cls(f"roadstream-load-{name}", 10_000 + inner_port)
        settings = {"SPRING_KAFKA_STREAMS_APPLICATION_ID": f"load-{name}", **settings}
        compose(args, "run", "-d", "--name", started.container, "-p", f"{started.port}:{inner_port}",
                *(option for key, value in settings.items() for option in ("-e", f"{key}={value}")), service)
        return started

    def metrics(self):
        """Prometheus 지표를 이름별로 더한 값. 아직 뜨지 않았으면 모두 0."""
        totals = Counter()
        try:
            with urllib.request.urlopen(f"http://localhost:{self.port}/actuator/prometheus", timeout=5) as response:
                for line in response.read().decode().splitlines():
                    if line.startswith(("roadstream_", "process_cpu_usage", KAFKA_BYTES)):
                        name, value = line.rsplit(" ", 1)
                        totals[name.split("{")[0]] += float(value)
        except (urllib.error.URLError, OSError):
            if docker("inspect", "-f", "{{.State.Running}}", self.container).strip() != "true":  # 뜨지 못했으면 끝없이 기다리지 않는다
                sys.exit(f"컨테이너가 멈췄다. docker logs {self.container} 로 이유를 본다")
        return totals

    def kill_and_restart(self):
        docker("kill", "--signal", "KILL", self.container)
        killed = time.time()
        docker("start", self.container)
        while self.metrics()[POINTS] == 0:
            time.sleep(0.2)
        return time.time() - killed

    def remove(self):
        docker("rm", "-f", self.container)


def fill(args, ticks):
    """차량 수를 늘린 GPS 를 맵매칭에 통과시켜 쌓는다. 토픽 이름과 점 수를 돌려준다. 같은 크기로 쌓아 둔 것이 있으면 다시 쓴다."""
    # 이미 공개할 때가 된(끝나고 60초가 지난) 구간에서 기록이 끝나게 한다. 그래야 마지막 구간까지 기다리지 않고 대조할 수 있다
    raw, sent = matching.fill(ticks, args.vehicles, args.seconds, end=(time.time() - 60) // WINDOW_S * WINDOW_S)
    topic = raw.replace("raw", "matched")
    if topic not in subprocess.run(matching.kafka("kafka-topics", "--list"), check=True, capture_output=True, text=True).stdout.split():
        matcher = Service.run(args, "matcher", f"matcher-{args.name}", 8082, {
            "ROADSTREAM_MATCHER_TOPICS_RAW": raw, "ROADSTREAM_MATCHER_TOPICS_MATCHED": topic,
            "ROADSTREAM_MATCHER_SILENCE": "20s"})  # 끝까지 조용한 차량을 마무리하는 시간. 운영값(60초)보다 줄여 빨리 끝낸다
        while matcher.metrics()[MATCHED] < len(sent):
            time.sleep(1)
        time.sleep(3)  # 마지막 트랜잭션(1초마다)이 끝나기를 기다린다
        matcher.remove()
        print("맵매칭 결과를 쌓았다", flush=True)
    return topic, len(sent)


def start_aggregator(args, topic, name):
    return Service.run(args, "aggregator", name, 8083, {
        "ROADSTREAM_AGGREGATOR_TOPICS_MATCHED": topic, "ROADSTREAM_AGGREGATOR_TOPICS_SPEED": f"speed.{name}",
        **dict(setting.split("=", 1) for setting in args.set)})


def summarize(samples):
    """(시각, 지표) 표본들에서 처리 속도, CPU, 점당 Kafka 로 보낸 양을 구한다."""
    (t0, first), (t1, last) = samples[0], samples[-1]
    points = last[POINTS] - first[POINTS]
    cpu = sum(m["process_cpu_usage"] for _, m in samples) / len(samples)
    return (f"{points / (t1 - t0):,.0f}건/초 ({t1 - t0:.0f}초 평균), CPU {100 * cpu:.0f}%, "
            f"점 하나당 Kafka 로 {(last[KAFKA_BYTES] - first[KAFKA_BYTES]) / points / 1000:.2f}KB")


# ---- 시험 ----

def throughput(args, ticks):
    topic, points = fill(args, ticks)
    aggregator = start_aggregator(args, topic, args.name)
    samples = [(time.time(), Counter())]
    while samples[-1][1][POINTS] < points:
        time.sleep(0.5)
        samples.append((time.time(), aggregator.metrics()))
        if len(samples) > 60 and 0 < samples[-1][1][POINTS] == samples[-60][1][POINTS]:
            sys.exit("30초째 더 들어오는 점이 없다. 쌓다가 중단한 토픽이면 시험 데이터를 지우고(down -v) 다시 한다")
    # 시작 직후(준비 운전)와 끝부분(먼저 끝난 파티션이 생겨 스레드가 논다)은 뺀다
    steady = [s for s in samples if 0.3 * points <= s[1][POINTS] <= 0.95 * points]
    if len(steady) < 2:
        sys.exit("재기에는 너무 빨리 끝났다. --vehicles 나 --seconds 를 늘린다")
    print(summarize(steady))
    print(f"쌓은 점 {points:,}, 더한 점 {samples[-1][1][POINTS]:,.0f}, 너무 늦어 버린 점 {samples[-1][1]['roadstream_aggregate_too_late_total']:,.0f}")
    aggregator.remove()


def live(args, ticks):
    """전체 파이프라인을 띄우고, 5분 구간이 끝나기 30초 전부터 80초 뒤까지 실제 속도로 보낸다."""
    compose(args, "up", "-d", "--wait", "aggregator", "api")
    matcher, aggregator = Service("roadstream-matcher", 8082), Service("roadstream-aggregator", 8083)
    end = ((time.time() + 130) // WINDOW_S + 1) * WINDOW_S  # 잴 구간이 끝나는 시각
    begin = end + 80 - args.seconds
    print(f"{datetime.fromtimestamp(end):%H:%M} 에 끝나는 구간을 잰다", flush=True)
    time.sleep(end - 130 - time.time())
    before = matcher.metrics()[MATCHED] - aggregator.metrics()[POINTS]
    producer, expected, samples, waiting, shown = matching.open_producer("gps.raw.v1"), 0, [], [], None
    for second, (lines, keys) in enumerate(matching.messages(ticks, args.vehicles, args.seconds, round(begin * 1000))):
        now = begin + second
        if now >= end - 30:  # 앞부분은 한꺼번에 넣어 상태를 채워 둔다
            time.sleep(max(0.0, now - time.time()))
            matched = matcher.metrics()[MATCHED]
            samples.append((time.time(), aggregator.metrics()))
            waiting.append(matched - samples[-1][1][POINTS] - before)
            shown = shown or shown_window(end)
        producer.stdin.write(lines)
        producer.stdin.flush()
        expected += sum((end - WINDOW_S) * 1000 <= event_ts < end * 1000 for _, event_ts in keys)
    matching.close_producer(producer)
    print("실제 속도로 보내는 동안:", summarize(samples[10:]))
    rate = (samples[-1][1][POINTS] - samples[10][1][POINTS]) / (samples[-1][0] - samples[10][0])
    print(f"맵매칭이 내보내고 집계가 아직 더하지 않은 점: 최대 {max(waiting[10:]):,.0f} ({max(waiting[10:]) / rate:.1f}초 분량), 마지막 {waiting[-1]:,.0f}")
    if not shown:
        sys.exit("구간이 끝나고 80초가 지나도 API 에 보이지 않는다")
    delay, links = shown
    print(f"구간이 끝나고 {delay:.1f}초 뒤 API 에서 보였다: {len(links)}개 링크, "
          f"구간의 점 {expected:,}개 중 {sum(link['point_count'] for link in links):,}개가 들어 있다")


def shown_window(end):
    """API 가 end 에 끝난 구간을 내주기 시작했으면 (끝난 뒤 지난 시간, 링크들)."""
    with urllib.request.urlopen("http://localhost:8084/api/v1/speeds/latest", timeout=5) as response:
        body = json.load(response)
    if not body["window_end"] or datetime.fromisoformat(body["window_end"]).timestamp() != end:
        return None
    return time.time() - end, body["links"]


def restart(args, ticks):
    topic, points = fill(args, ticks)
    straight = process(args, topic, points, f"{args.name}-1")
    print(f"끊김 없이: 값 {len(straight):,}개, 점 {points_of(straight):,} / {points:,}", flush=True)
    broken = process(args, topic, points, f"{args.name}-2", faults=True)
    different = sum(broken.get(key) != value for key, value in straight.items()) + len(broken.keys() - straight.keys())
    print(f"죽여 가며: 값 {len(broken):,}개, 점 {points_of(broken):,} / {points:,} → 다르거나 없는 값 {different:,}개")


def process(args, topic, points, name, faults=False):
    """토픽을 처음부터 끝까지 처리하고 PostgreSQL 에 저장된 값을 돌려준다."""
    sql("TRUNCATE link_speed_5m")
    aggregator = start_aggregator(args, topic, name)
    if faults:
        # 다시 뜨면 점 수가 0부터 세어지므로, 매번 전체의 1/4 을 처리했을 때 죽인다
        wait_until(lambda: aggregator.metrics()[POINTS] >= points / 4)
        print(f"kill -9 → {aggregator.kill_and_restart():.0f}초 뒤 처리 재개", flush=True)
        docker("stop", "roadstream-postgres")
        stopped = time.time()
        wait_until(lambda: aggregator.metrics()[POINTS] >= points / 4)
        print(f"PostgreSQL 이 멈춘 채로 kill -9 → {aggregator.kill_and_restart():.0f}초 뒤 처리 재개", flush=True)
        time.sleep(max(0.0, stopped + args.db_down - time.time()))
        docker("start", "roadstream-postgres")
        print(f"PostgreSQL 을 {time.time() - stopped:.0f}초 만에 다시 켰다", flush=True)
    values, changed = {}, time.time()
    while time.time() - changed < 25:  # 공개는 5초마다 한다. 25초 동안 바뀌지 않으면 끝난 것이다
        time.sleep(3)
        if (now := stored()) != values or not values:
            values, changed = now, time.time()
    aggregator.remove()
    return values


def wait_until(condition):
    while not condition():
        time.sleep(0.05)


def sql(statement):
    return docker("exec", "roadstream-postgres", "psql", "-U", "roadstream", "-Atc", statement)


def stored():
    """저장된 값 전부: {(링크, 구간): (속도, 차량 수, 점 수)}. PostgreSQL 이 아직 뜨는 중이면 비어 있다."""
    try:
        rows = sql("SELECT link_id, window_start, speed_kmh, vehicle_count, point_count FROM link_speed_5m").splitlines()
    except subprocess.CalledProcessError:
        return {}
    return {(link, window): (speed, int(vehicles), int(points)) for link, window, speed, vehicles, points in (row.split("|") for row in rows)}


def points_of(values):
    return sum(points for _, _, points in values.values())


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("test", choices=["throughput", "live", "restart"])
    parser.add_argument("--vehicles", type=int, help="차량 수 (원본 차량 수의 배수). 기본 10000, restart 는 1000")
    parser.add_argument("--seconds", type=int, help="차량마다 넣을 기록 길이(초). 기본 300, restart 는 900")
    parser.add_argument("--db-down", type=int, default=60, help="PostgreSQL 을 멈춰 둘 시간(초) (restart)")
    parser.add_argument("--set", action="append", default=[], metavar="환경변수=값", help="집계 설정 바꾸기 (여러 번 가능, live 제외)")
    parser.add_argument("--env-file", type=Path, default=ROOT / ".env")
    args = parser.parse_args()
    args.vehicles = args.vehicles or (1_000 if args.test == "restart" else 10_000)
    args.seconds = args.seconds or (900 if args.test == "restart" else 300)
    args.name = f"{args.test}-{datetime.now():%H%M%S}"  # 같은 이름을 다시 쓰면 지난번에 읽은 곳부터 이어 읽으므로 매번 다르게 한다
    compose(args, "up", "-d", "--wait", "collector")
    ticks = matching.read_ticks(ROOT / "simulator/data/output/gps.jsonl")
    try:
        {"throughput": throughput, "live": live, "restart": restart}[args.test](args, ticks)
    except KeyboardInterrupt:
        left = docker("ps", "-aq", "--filter", f"name=roadstream-load-.*{args.name}").split()
        if left:
            docker("rm", "-f", *left)
        sys.exit("중단했다")


if __name__ == "__main__":
    main()
