#!/bin/sh
# 10분 전부터 한 시간 뒤까지의 5분 구간마다, 링크 열에 아홉에 값을 넣는다. 모양은 집계가 저장하는 것(LatestSpeedStore)과 같다.
# 앞으로 올 구간까지 넣는 것은, 재는 동안 5분이 넘어가도 최신 구간이 비지 않게 하기 위해서다.
set -e
grep -o '"link_id": *"[^"]*"' /network/links.geojson | cut -d'"' -f4 | awk -v first=$(($(date +%s) / 300 * 300 - 600)) '
  { link[NR] = $0 }
  END {
    srand(1) # 다시 넣어도 같은 값이 나온다
    for (start = first; start <= first + 4200; start += 300)
      for (i = 1; i <= NR; i++) if (i % 10) {
        cars = 1 + int(rand() * 12)
        printf "HSET speed:5m:%d000 %s \047{\"schema_version\":1,\"link_id\":\"%s\",\"window_start_ms\":%d000,", start, link[i], link[i], start
        printf "\"speed_kmh\":%.1f,\"vehicle_count\":%d,\"point_count\":%d,\"published_ts_ms\":%d000}\047\n", 3 + rand() * 60, cars, cars * (8 + rand() * 30), start + 361
      }
  }' | redis-cli -e -h redis > /dev/null
echo "구간 $(redis-cli -h redis dbsize)개를 넣었다"
