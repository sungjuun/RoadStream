# web — 소통 상황 지도

마포구 도로의 최신 5분 소통 상황을 색으로 보여 주는 한 화면짜리 지도. 30초마다 새로 읽는다.

```
브라우저 ──▶ nginx (8085) ─┬▶ 화면 (정적 파일)
                           └▶ /api/ ──▶ api (8084)
```

- 막힐수록 굵게 칠한다. 회색은 지나간 차가 없는 도로, 흐린 색은 차량 1~2대로 낸 값이다
- 왕복 도로는 두 방향을 나란히 그린다. 우리나라 도로처럼 진행 방향의 오른쪽이다
- 도로를 누르면 이름, 방향, 속도, 차량 수가 나온다

설계 결정: [0023 소통 상황 지도](../docs/decisions/0023-traffic-map.md)

기술: React 19, MapLibre GL 6, TypeScript 7, Vite 8. 배경지도는 [OpenFreeMap](https://openfreemap.org/) (OpenStreetMap 데이터).

## 실행

[저장소 README](../README.md) 의 "한 번에 띄우기"로 전체를 띄우고 http://localhost:8085 를 연다.

화면을 고칠 때는 api 까지 띄워 둔 채로 개발 서버를 쓴다 (Node.js 22 이상). 저장하면 바로 반영된다.

```powershell
cd web
npm ci
npm run dev      # http://localhost:5173. /api 요청은 localhost:8084 로 넘긴다
```

## 테스트

```powershell
cd web
npm test         # 겹치는 도로 찾기, 방향 이름, 안내 문구
npm run build    # 타입 검사까지 한다
```

이미지를 만들 때도 둘 다 실행하므로, 실패하면 이미지가 만들어지지 않는다.

## 구조

| 파일 | 내용 |
|---|---|
| `src/App.tsx` | 30초마다 속도를 읽고, 도로 모양은 한 번만 읽는다 |
| `src/TrafficMap.tsx` | 지도. 도로를 한 번 그려 두고 등급만 바꾼다(`feature-state`) |
| `src/mapStyle.ts`, `src/levels.ts` | 도로 선의 모양, 등급별 색과 굵기 |
| `src/basemap.ts` | 배경지도. 받지 못하면 빈 바탕에 도로만 그린다 |
| `src/Panel.tsx`, `src/RoadSign.tsx`, `src/notice.ts` | 기준 시각과 범례, 도로를 눌렀을 때의 표지판, 상태 안내 |
| `nginx.conf` | 화면과 `/api` 를 한 주소로 내보낸다 |

## 검증 상태 (2026-12-23)

- [x] 테스트 7개와 타입 검사 통과 (이미지를 만들 때 실행)
- [x] 가상 차량 1,000대가 달리는 동안 색, 두 방향, 표지판, 30초 갱신을 화면에서 확인
- [x] 30초마다 물을 때 값이 그대로면 본문 없이 304 를 받는다. 브라우저가 알아서 하는 일이라 화면 코드에는 없다
- [x] api 를 멈추면 전에 받은 색을 두고 알리고, 다시 켜면 다음 갱신에 저절로 돌아온다
- [x] 배경지도 서버가 응답하지 않아도 도로와 색이 나온다
- [x] 폭 375px 화면에서 안내판이 아래로 옮겨 가고 도로를 가리지 않는다
- [ ] Chromium 에서만 확인했다. Safari 와 Firefox 는 열어 보지 않았다
