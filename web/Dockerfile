# syntax=docker/dockerfile:1

# ---- 빌드 단계: 시험하고 정적 파일로 묶는다 ----
FROM node:22-alpine AS build
WORKDIR /src
# 의존성 목록만 먼저 복사한다. 소스만 바뀌면 이 층은 캐시를 재사용한다.
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts --no-audit --no-fund
COPY . .
RUN npm test && npm run build

# ---- 실행 단계: 정적 파일과 nginx 만 담는다 ----
FROM nginx:1.30.2-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 80
