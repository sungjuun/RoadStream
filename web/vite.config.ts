import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [react()],
  // 개발 서버에서도 운영(nginx)처럼 같은 주소의 /api 로 부른다
  server: { proxy: { '/api': 'http://localhost:8084' } },
  // 대부분이 지도 라이브러리(MapLibre)다. 지도가 곧 첫 화면이라 나눠 받을 이유가 없다
  build: { chunkSizeWarningLimit: 1500 },
});
