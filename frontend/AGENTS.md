# frontend — React 화면

React 19, Vite 8, Tailwind CSS 4, TanStack Query 5(서버 상태), axios, react-router-dom 7.

```bash
npm run dev       # 개발 서버
npm test          # vitest
npm run lint      # oxlint
npm run build     # 배포용 빌드
```

- 기능별 화면과 훅은 `src/features/`, 통신은 `src/api/`에 있다.
- `src/mocks/`(MSW)의 응답은 실제 백엔드 응답과 맞춘다. 어긋나면 시험은 통과하고 실제 화면이 깨진다.
- 로그인은 HttpOnly 쿠키로 한다. 토큰은 JS에서 다루지 않고, CSRF 처리는 `../docs/api/README.md`를 따른다.
