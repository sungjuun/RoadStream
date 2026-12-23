"""맵매칭 처리량과 재시작 시험 (사용법은 matcher/README.md). 표준 라이브러리만 쓴다.

  throughput  점을 Kafka 에 미리 쌓아 두고, 맵매칭이 얼마나 빨리 소화하는지 잰다.
  live        차량마다 1초에 한 점씩 실제 속도로 보내, 밀리지 않고 따라오는지와 CPU·지연을 잰다.
  restart     처리 도중 강제 종료(kill -9)하고 다시 띄운 뒤, 빠지거나 두 번 나간 점이 있는지 입력과 대조한다.

입력은 시뮬레이터의 기록(기본 100대 × 1시간)을 여러 벌 복사해 차량 수를 늘린 것이다. 벌마다 시작 시점을 다르게 잘라 쓴다.
같은 점이 연달아 들어가면 CPU 캐시 덕에 실제보다 빠르게 나오기 때문이다.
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
SILENCE_S = 20  # 차량이 조용해진 뒤 마무리까지 기다리는 시간. 운영값(60초)보다 줄여 시험을 빨리 끝낸다
LIVE_S = 60  # live 에서 실제 속도로 보내는 시간


def compose(args, *command):
    base = ["docker", "compose", "--env-file", str(args.env_file), "-f", "infra/docker-compose.yml", "-f", "matcher/loadtest/compose.yml"]
    done = subprocess.run([*base, *command], cwd=ROOT, capture_output=True, text=True, encoding="utf-8")
    if done.returncode != 0:
        sys.exit(done.stderr)


def kafka(tool, *options):
    return ["docker", "exec", "-i", "roadstream-kafka", f"/opt/kafka/bin/{tool}.sh", "--bootstrap-server", "localhost:9092", *options]


# ---- 입력 만들기 ----

def read_ticks(path):
    """도착 순서로 적힌 gps.jsonl 을 1초씩 묶는다. 도착 시계는 지금까지 본 측정 시각의 최댓값이다 (simulator 의 replay 와 같다)."""
    ticks, clock = [], 0
    with open(path, encoding="utf-8") as lines:
        for line in lines:
            row = json.loads(line)
            ts = round(datetime.fromisoformat(row["ts"]).timestamp() * 1000)
            if ts > clock:
                clock = ts
                ticks.append((clock, []))
            rest = json.dumps({k: row[k] for k in ("lat", "lon", "speed_kmh", "heading_deg")}, separators=(",", ":"))[1:]
            ticks[-1][1].append((row["vehicle_id"], ts, rest))
    return ticks


def messages(ticks, vehicles, seconds, begin):
    """수집기가 만드는 형식(ADR 0009)의 메시지를 1초 분량씩 낸다: (보낼 줄들, 그 점들의 (차량, 측정 시각))."""
    copies = vehicles // len({vehicle for _, rows in ticks for vehicle, _, _ in rows})
    stride = (len(ticks) - seconds) // copies
    for second in range(seconds):
        lines, keys = [], []
        for copy in range(copies):
            start = ticks[copy * stride][0]
            for vehicle, ts, rest in ticks[copy * stride + second][1]:
                if ts < start:
                    continue  # 잘라 낸 구간이 시작되기 전에 잰 점이 늦게 온 것. 이 기록에는 그때의 경로가 없다
                key, event_ts = f"{vehicle}-{copy}", begin + ts - start
                lines.append(f'{key}\t{{"schema_version":1,"vehicle_id":"{key}","event_ts_ms":{event_ts},'
                             f'"received_ts_ms":{begin + second * 1000},{rest}\n')
                keys.append((key, event_ts))
        yield "".join(lines).encode(), keys


def create_topic(topic):
    subprocess.run(kafka("kafka-topics", "--create", "--topic", topic, "--partitions", "6"), check=True, capture_output=True)


def open_producer(topic):
    return subprocess.Popen(
        kafka("kafka-console-producer", "--topic", topic, "--reader-property", "parse.key=true", "--compression-codec", "lz4",
              "--batch-size", "200000", "--command-property", "linger.ms=20"),
        stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def close_producer(producer):
    producer.stdin.close()
    if producer.wait() != 0:
        sys.exit("Kafka 에 넣지 못했다")


def fill(ticks, vehicles, seconds, end=None):
    """토픽을 채우고, 토픽 이름과 넣은 점의 (차량, 측정 시각) 목록을 돌려준다. end 는 기록이 끝나는 시각(초)으로, 없으면 지금이다.

    같은 크기로 채워 둔 토픽이 있으면 다시 쓴다. 설정만 바꿔 가며 같은 입력으로 비교할 수 있다.
    """
    prefix = f"load.raw.{vehicles}x{seconds}."
    topics = subprocess.run(kafka("kafka-topics", "--list"), check=True, capture_output=True, text=True).stdout.split()
    topic = next((t for t in topics if t.startswith(prefix)), None)
    if topic:
        begin = int(topic.removeprefix(prefix))
        sent = [key for _, keys in messages(ticks, vehicles, seconds, begin) for key in keys]
        print(f"차량 {vehicles:,}대, 점 {len(sent):,}개를 쌓아 둔 토픽을 다시 쓴다", flush=True)
        return topic, sent
    begin = round(((end or time.time()) - seconds) * 1000)
    topic = f"{prefix}{begin}"
    create_topic(topic)
    producer, sent = open_producer(topic), []
    for lines, keys in messages(ticks, vehicles, seconds, begin):
        producer.stdin.write(lines)
        sent += keys
    close_producer(producer)
    print(f"차량 {vehicles:,}대, 점 {len(sent):,}개를 쌓았다", flush=True)
    return topic, sent


# ---- 맵매칭 컨테이너 ----

class Matcher:
    """시험용 맵매칭. 이름마다 소비자 그룹과 결과 토픽이 달라 같은 입력을 처음부터 다시 읽는다."""

    def __init__(self, args, raw_topic):
        self.name, self.port, self.matched_topic = f"roadstream-match-{args.name}", args.port, f"matched.{args.name}"
        env = {"ROADSTREAM_MATCHER_TOPICS_RAW": raw_topic, "ROADSTREAM_MATCHER_TOPICS_MATCHED": self.matched_topic,
               "ROADSTREAM_MATCHER_SILENCE": f"{SILENCE_S}s", "SPRING_KAFKA_STREAMS_APPLICATION_ID": f"load-{args.name}",
               **dict(setting.split("=", 1) for setting in args.set)}
        compose(args, "run", "-d", "--name", self.name, "-p", f"{self.port}:8082",
                *(option for key, value in env.items() for option in ("-e", f"{key}={value}")), "matcher")

    def metrics(self):
        """Prometheus 지표를 이름별로 더한 값. 아직 뜨지 않았으면 모두 0."""
        totals = Counter()
        try:
            with urllib.request.urlopen(f"http://localhost:{self.port}/actuator/prometheus", timeout=5) as response:
                for line in response.read().decode().splitlines():
                    if line.startswith(("roadstream_match_", "process_cpu_usage", "kafka_producer_outgoing_byte_total")):
                        name, value = line.rsplit(" ", 1)
                        totals[name.split("{")[0]] += float(value)
                        if name.startswith("roadstream_match_events_total"):
                            totals[name.split('"')[1]] += float(value)
        except (urllib.error.URLError, OSError):
            state = subprocess.run(["docker", "inspect", "-f", "{{.State.Running}}", self.name], capture_output=True, text=True).stdout
            if state.strip() != "true":  # 설정이 잘못돼 뜨지 못했으면 끝없이 기다리지 않는다
                sys.exit(f"맵매칭이 멈췄다. docker logs {self.name} 로 이유를 본다")
        return totals

    def received(self):
        return self.metrics()["roadstream_match_received_total"]

    def kill_and_restart(self):
        subprocess.run(["docker", "kill", "--signal", "KILL", self.name], check=True, capture_output=True)
        killed = time.time()
        subprocess.run(["docker", "start", self.name], check=True, capture_output=True)
        while self.received() == 0:
            time.sleep(0.2)
        return time.time() - killed

    def results(self):
        """트랜잭션이 끝난 결과만 읽는다."""
        reader = subprocess.Popen(kafka("kafka-console-consumer", "--topic", self.matched_topic, "--from-beginning",
                                        "--isolation-level", "read_committed", "--timeout-ms", "5000"),
                                  stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        for line in reader.stdout:
            if line.startswith(b"{"):
                yield json.loads(line)

    def remove(self):
        subprocess.run(["docker", "rm", "-f", self.name], check=True, capture_output=True)


def summarize(samples):
    """(시각, 지표) 표본들에서 처리 속도, CPU, 점당 Kafka 로 보낸 양을 구한다."""
    (t0, first), (t1, last) = samples[0], samples[-1]
    points = last["roadstream_match_received_total"] - first["roadstream_match_received_total"]
    sent_bytes = last["kafka_producer_outgoing_byte_total"] - first["kafka_producer_outgoing_byte_total"]
    cpu = sum(m["process_cpu_usage"] for _, m in samples) / len(samples)
    return (f"{points / (t1 - t0):,.0f}건/초 ({t1 - t0:.0f}초 평균), CPU {100 * cpu:.0f}%, "
            f"결과와 상태 백업을 합쳐 점 하나당 Kafka 로 {sent_bytes / points / 1000:.2f}KB")


# ---- 시험 ----

def throughput(args, ticks):
    topic, sent = fill(ticks, args.vehicles, args.seconds)
    matcher = Matcher(args, topic)
    samples = []
    while not samples or samples[-1][1]["roadstream_match_received_total"] < len(sent):
        time.sleep(1)
        samples.append((time.time(), matcher.metrics()))
    # 차량 상태는 기록 3분이 지나야 다 차고 그때부터 느려진다. 가장 느린 이 구간만 잰다.
    # 끝부분은 먼저 끝난 파티션이 생겨 스레드가 놀기 때문에 뺀다
    steady = [s for s in samples if 0.6 * len(sent) <= s[1]["roadstream_match_received_total"] <= 0.95 * len(sent)]
    if len(steady) < 2:
        sys.exit("재기에는 너무 빨리 끝났다. --vehicles 나 --seconds 를 늘린다")
    print("상태가 다 찬 뒤:", summarize(steady), flush=True)
    time.sleep(SILENCE_S + 13)
    last = matcher.metrics()
    dropped = {event: int(last[event]) for event in ("DUPLICATE", "TOO_LATE", "NO_CANDIDATE")}
    print(f"받은 점 {last['roadstream_match_received_total']:,.0f}, 내보낸 점 {last['roadstream_match_matched_total']:,.0f}, 버린 점 {dropped}")
    matcher.remove()


def live(args, ticks):
    topic = f"load.live.{args.name}"
    create_topic(topic)
    matcher = Matcher(args, topic)
    # 상태가 다 찬 상황을 재려고 앞부분 기록은 한꺼번에 넣어 두고, 마지막 LIVE_S 초만 실제 속도로 보낸다
    warmup = args.seconds - LIVE_S
    live_from = time.time() + 80
    producer, sent, samples, waiting = open_producer(topic), 0, [], []
    for second, (lines, keys) in enumerate(messages(ticks, args.vehicles, args.seconds, round((live_from - warmup) * 1000))):
        if second >= warmup:
            time.sleep(max(0.0, live_from + second - warmup - time.time()))
            samples.append((time.time(), matcher.metrics()))
            waiting.append(sent - samples[-1][1]["roadstream_match_received_total"])  # 1초 전까지 보낸 것 중 아직 처리하지 못한 점
        producer.stdin.write(lines)
        producer.stdin.flush()
        sent += len(keys)
    close_producer(producer)
    print("실제 속도로 보내는 동안:", summarize(samples[10:]))
    print(f"밀린 점: 최대 {max(waiting[10:]):,.0f}, 마지막 {waiting[-1]:,.0f}", flush=True)
    time.sleep(SILENCE_S + 13)
    # 실제 속도로 보낸 점 가운데 뒤로 30초 넘게 더 이어진 점만 본다.
    # 미리 넣어 둔 점과 끝 무렵의 점은 이어지는 점이 아니라 "조용한 차량" 처리로 확정돼 지연이 다르다
    delays = sorted((r["matched_ts_ms"] - r["event_ts_ms"]) / 1000 for r in matcher.results()
                    if not r["late"] and 0 <= r["event_ts_ms"] / 1000 - live_from < LIVE_S - 35)
    print(f"측정부터 확정까지: p50 {delays[len(delays) // 2]:.1f}초, p99 {delays[len(delays) * 99 // 100]:.1f}초 ({len(delays):,}점)")
    matcher.remove()


def restart(args, ticks):
    topic, sent = fill(ticks, args.vehicles, args.seconds)
    matcher = Matcher(args, topic)
    for _ in range(args.kills):
        # 다시 뜨면 받은 점 수가 0부터 세어지므로, 매번 전체의 일정 비율을 처리했을 때 죽인다
        while matcher.received() < len(sent) / (args.kills + 2):
            time.sleep(0.05)
        print(f"kill -9 → {matcher.kill_and_restart():.0f}초 뒤 처리 재개", flush=True)
    previous = 0
    while (received := matcher.received()) == 0 or received != previous:  # 0 은 아직 뜨는 중이다
        previous = received
        time.sleep(3)
    time.sleep(SILENCE_S + 13)
    results, expected = Counter((r["vehicle_id"], r["event_ts_ms"]) for r in matcher.results()), Counter(sent)
    print(f"입력 {len(sent):,}점, 결과 {results.total():,}점 → 빠진 점 {(expected - results).total():,}, 두 번 나간 점 {(results - expected).total():,}")
    matcher.remove()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("test", choices=["throughput", "live", "restart"])
    parser.add_argument("--vehicles", type=int, help="차량 수 (원본 차량 수의 배수). 기본 10000, restart 는 1000")
    parser.add_argument("--seconds", type=int, default=300, help="차량마다 넣을 기록 길이(초)")
    parser.add_argument("--kills", type=int, default=2, help="강제 종료 횟수 (restart)")
    parser.add_argument("--set", action="append", default=[], metavar="환경변수=값", help="맵매칭 설정 바꾸기 (여러 번 가능)")
    parser.add_argument("--name", help="컨테이너·소비자 그룹 이름. 같은 이름을 다시 쓰면 지난번에 읽은 곳부터 이어 읽으므로 기본값은 매번 다르다")
    parser.add_argument("--port", type=int, default=18082)
    parser.add_argument("--env-file", type=Path, default=ROOT / ".env")
    args = parser.parse_args()
    args.vehicles = args.vehicles or (1_000 if args.test == "restart" else 10_000)
    args.name = args.name or f"{args.test}-{datetime.now():%H%M%S}"
    compose(args, "up", "-d", "--wait", "collector")
    ticks = read_ticks(ROOT / "simulator/data/output/gps.jsonl")
    try:
        {"throughput": throughput, "live": live, "restart": restart}[args.test](args, ticks)
    except KeyboardInterrupt:
        subprocess.run(["docker", "rm", "-f", f"roadstream-match-{args.name}"], capture_output=True)
        sys.exit("중단했다")


if __name__ == "__main__":
    main()
