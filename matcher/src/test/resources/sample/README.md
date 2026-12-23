# 회귀 테스트용 표본

정확도가 코드 수정으로 떨어지지 않는지 확인하는 작은 고정 데이터.

- `links.geojson.gz`: 마포구 간선도로망 774개 링크. © OpenStreetMap contributors, [ODbL](https://www.openstreetmap.org/copyright)
- `gps.jsonl.gz`, `truth.jsonl.gz`: 시뮬레이터가 만든 가상 차량 20대, 10분 (GPS 11,635점). 실제 차량 데이터가 아니다.

만든 방법 (`simulator/` 에서 실행한 뒤 gzip 으로 압축):

```
python -m roadstream_sim run --vehicles 20 --minutes 10 --seed 7 --out-dir <폴더>
```

맵매칭 설정값은 다른 난수(seed 42)로 만든 데이터를 보며 골랐다. 여기서는 일부러 다른 난수를 쓴다.
