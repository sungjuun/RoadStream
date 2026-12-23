# 회귀 테스트용 표본

대표속도의 정확도가 코드 수정으로 떨어지지 않는지 확인하는 작은 고정 데이터.

- `links.geojson.gz`, `truth.jsonl.gz`: 맵매칭의 표본(`matcher/src/test/resources/sample`)과 같은 파일. 시뮬레이터가 만든
  가상 차량 20대, 10분이다. 실제 차량 데이터가 아니다. 도로망은 © OpenStreetMap contributors, [ODbL](https://www.openstreetmap.org/copyright)
- `matched.jsonl.gz`: 그 표본의 GPS 를 맵매칭한 결과 11,635점. 형식은 `gps.matched.v1` 과 같다.

만든 방법 (`matcher/` 에서 실행한 뒤 gzip 으로 압축):

```
./gradlew exportMatched -Pdata=<표본 폴더>
```

맵매칭이나 표본을 바꾸면 세 파일을 함께 바꾼다.
