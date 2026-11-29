# Frontend Conventions

## 1. 파일·이름

- 컴포넌트 파일은 `PascalCase.tsx`, 그 외는 `kebab-case.ts`.
- 앱 내부 import 는 `@/` 별칭(`src/`), 패키지는 `@cf/*` 이름으로 import 한다. 패키지 사이에 상대 경로로 넘나들지 않는다.
- 패키지 공개 API 는 `src/index.ts`(서버 전용은 `src/server/index.ts`)로만 내보낸다.

## 2. 코드

- TypeScript strict + `noUncheckedIndexedAccess`. `any` 대신 `unknown` 과 좁히기.
- TS 6 은 `types` 기본값이 `[]` 다. Node 전역을 쓰는 패키지는 tsconfig 에 `"types": ["node"]` 를 둔다.
- 사용자 문구는 한국어. 서버 `resultMessage` 를 우선한다.
- 서버 전용 모듈(`@cf/api-client/server`, `next/headers`)을 클라이언트 컴포넌트에서 import 하지 않는다.
- 환경변수는 앱의 `src/lib/env.ts` 에서만 읽는다.
- 서버가 준 HTML 원문(상품 상세 `descriptionHtml` 등)은 **서버 컴포넌트에서 `sanitizeProductHtml`(`@cf/sanitize`, 허용 목록 — 스토어프론트 · 어드민 공용)을 거친 뒤에만** `dangerouslySetInnerHTML` 에 넣는다. BE 가 저장 전에 정제한 값(#9 E1 이후 상품 설명 · #810 콘텐츠 블록 본문)이어도 이전 데이터는 원문일 수 있어 FE 는 늘 다시 거친다(이중 방어).
- JSON-LD 처럼 `<script>` 안에 운영 데이터를 넣을 때는 `<` 를 `\u003c` 로 이스케이프한다(`productJsonLd`).
- 스토어프론트 링크는 `next/link` 대신 `@/components/i18n/Link` 를 쓴다(언어 접두어). 사용자 문구는 사전(`lib/i18n/dictionaries`) · 브랜드 `content` 에 두고 컴포넌트에 쓰지 않는다.
- `<form>` 밖 라디오는 `name` 이 같으면 문서 전체가 한 묶음이다. 같은 페이지에 여러 번 나올 수 있는 옵션 선택(`OptionGroupsField`)은 `useId()` 로 만든 `namePrefix` 를 붙인다.

## 3. 테스트

- Vitest, 대상 파일 옆 `*.test.ts(x)`. 실행은 `frontend/` 루트에서 `pnpm test`.
- 앱 테스트에서도 `@/` 별칭을 쓴다. 루트 `vitest.config.ts` 가 가져오는 파일이 속한 앱의 `src/` 로 푼다(앱 tsconfig 의 `paths` 와 같다).
- 네트워크는 `fetch` 를 인자로 주입해 `vi.fn<typeof fetch>()` 로 대신한다.
- 컴포넌트는 `react-dom/server` 의 `renderToStaticMarkup` 문자열로 확인한다(DOM 환경 없음).
  effect · 포커스 · 브라우저 API(쿠키 · idle 예약 · beacon)가 맞물리는 연결부만 파일 첫 줄 `// @vitest-environment jsdom` 으로 jsdom 에서
  `react-dom/client` + `act` 로 그린다(예: `components/analytics/analytics-wiring.test.tsx`). 브라우저 API 는 가짜로 두고, `next/link` 처럼 앱 라우터가 필요한 것은 mock 한다.
- 새 분기·새 오류 kind 에는 테스트를 같이 더한다. CI 는 `packages/api-client` · `packages/ui` 테스트가 0 건이면 실패한다.

## 4. 포맷·lint

- Prettier: 작은따옴표, 세미콜론, trailing comma, 100자. md 는 포맷하지 않는다.
- ESLint: `eslint-config-next`(core-web-vitals + typescript) + 임의 색 값 금지. 설정 파일도 default export 를 변수에 담아 내보낸다.
