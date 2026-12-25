# Styling & Theme Guide

## 1. 토큰 두 층

| 층 | 파일 | 하는 일 |
|----|------|---------|
| 중립 토큰 | `packages/ui/src/tokens.css` | `--cf-*` 원시 토큰 기본값 + Tailwind `@theme inline` 연결 |
| 브랜드 테마 | `packages/theme-<brand>/theme.css` | `--cf-*` 값만 덮어쓴다 |

사용 가능한 클래스: `bg-bg` `text-fg` `bg-muted` `text-muted-fg` `border-border` `bg-primary` `text-primary-fg` `text-danger` `border-danger` `ring-primary` `bg-accent` `text-accent-fg` `rounded-md` `font-sans` `font-display` `font-serif`.

| 글꼴 클래스 | 토큰 | 용도 |
|-------------|------|------|
| `font-sans` | `--cf-font-sans` | 본문 · 메뉴 · 상품명 · 가격 (기본) |
| `font-display` | `--cf-font-display` | 영문 제목 · 워드마크 |
| `font-serif` | `--cf-font-serif` | 한글 감성 문구 |

`bg-accent` 는 히어로처럼 **일부 구간에만** 쓰는 강조 배경이다. 사이트 전체 배경으로 쓰지 않는다.
새 토큰이 필요하면 `tokens.css` 에 `--cf-*` 와 `@theme` 연결을 같이 더하고 이 목록을 갱신한다.

## 2. 규칙

- 임의 색 값(`bg-[#fff]`, `text-[rgb(...)]`)을 쓰지 않는다. ESLint `no-restricted-syntax` 가 막는다.
- 앱 코드에 브랜드 이름·색을 하드코딩하지 않는다. 이름은 `brand.name`(`@cf/brand`).
- 어드민은 브랜드 테마 CSS 를 import 하지 않는다(중립 토큰).
- 폰트: 테마가 `--cf-font-*` 를 정하고 **웹폰트도 테마가 로딩한다** — `theme.css` 첫머리에서 npm 폰트 패키지의 CSS 를 `@import` 한다(self-host, 버전은 `pnpm-workspace.yaml` catalog).
  앱 코드(`layout.tsx`)는 브랜드 글꼴을 모른다. 그래서 브랜드를 바꿔도 앱을 고치지 않는다.
  한글 글꼴은 unicode-range 로 나뉜 CSS(`*-dynamic-subset.css`, Fontsource 의 굵기별 CSS)를 써서 쓰는 글자 구간만 내려받게 한다. 굵기도 쓰는 것만 import 한다.
  `next/font` 를 쓰지 않으므로 preload · 폴백 크기 보정은 없다(`font-display: swap`).
- 다크 모드는 아직 없다.
- 가장 작은 글자 `text-xs` 는 토큰 `--cf-text-xs` 다(중립 12px). 브랜드가 최소 글자 크기를 정하면 테마가 덮어쓴다.

### 2-1. 디자인 금지 목록 (#57 §5, #118)

스토어프론트 화면이 함께 지키는 규칙이다. 섹션 레이아웃 명세는 #59 · #60 댓글이다.

- 제목 위 작은 라벨(eyebrow)을 두지 않는다 — `HomeSection` 타입에도 없다. 필요한 정보는 제목 · 첫 문장 · 버튼 문구에 넣는다.
- `01 / 02 / 03` 번호 매기기를 하지 않는다.
- 장식용 가는 구분선 · 1px 테두리 박스를 쓰지 않는다. 구분은 **여백**이나 **배경 톤 한 단계**(`bg-muted` · `bg-accent`)로 한다.
  예외: 입력 · 선택 컨트롤(옵션 버튼 · 수량 · 입력칸)의 테두리, 콘텐츠 위에 떠 있는 층(고정 헤더 · 모바일 하단 구매 바)의 경계선, 진짜 표(`<table>`).
- 버튼은 한 모양 — 직각 + 단색 채움. 주 버튼 `primary`(Soft Black), 보조 버튼 `secondary`(accent 채움, 테두리 없음).
- 판매 상태(`품절` · `프리오더`)는 이미지 위 뱃지 · pill 이 아니라 가격 줄 뒤 글자로.
- 본문(설명 · 제작 포인트 · 룩 설명)은 `fg`, 회색(`muted-fg`)은 보조 정보(정가 · 메뉴 설명 · 안내)에만.
- 그림자 · 그라데이션 · 둥근 카드 · 유리 효과 · 이모지 · 한 단어만 이탤릭/색 강조를 쓰지 않는다.

### 2-2. 스토어 테마 내부 미리보기 (#73)

어드민 `/store/theme/preview`에 주소로 들어가 저장된 초안과 색상·글꼴 프리셋을 확인한다. 기존 `SETTINGS_READ` 권한으로
어드민 BFF를 통해 `GET /api/v1/admin/store/theme`를 읽는다. 저장된 초안이 비어 있으면 중립 프리셋부터 볼 수 있다.
프리셋 선택은 브라우저의 읽기 전용 샘플에만 반영된다. 샘플은 모바일 390px·PC 1440px의 격리된 iframe에서 시스템 글꼴을 사용한다.
색상과 글꼴은 [BE #72 계약](../../backend/docs/store-theme-guide.md)의 허용 값만 적용하며, 같은 11개 대비 조합을 반올림 전 값으로 검사해 WCAG AA 4.5:1 미달을 표시한다.

초안 저장·게시와 게시 이력 조회·복원은 페이지의 소스 게이트를 켰을 때 ADMIN·OWNER에게 열린다. 기본값은 꺼져 있으며 쓰기 권한은 백엔드가 `SETTINGS_MANAGE`로 확인한다.
미리보기 토큰이 마지막으로 확인한 저장된 초안과 일치하면 해당 편집 버전을 확인하고 게시할 수 있다. 어드민 BFF의 `POST /api/v1/admin/store/theme/publication`에 `{expectedVersion}`을 보낸다.
게시 성공 응답으로 초안 버전과 게시 번호를 갱신한다. 같은 게시본이면 두 값이 유지되며 화면에 변경 없음을 표시한다.
`409` 충돌이 발생하면 캐시 없이 최신 초안 버전과 게시 번호를 즉시 다시 읽는다. 쓰기 결과가 불명확하거나 충돌 뒤 조회가 실패하면 운영자가 **최신 초안 다시 불러오기**를 눌러 조회한다.
화면은 기존 미리보기를 유지하며 운영자가 최신 초안으로 바꾸고 게시를 다시 확인할 수 있다.
저장 응답의 색상과 글꼴이 제출한 선택과 다르면 결과 미확인으로 처리한다. 게시 응답을 잃은 뒤에는
재조회한 초안의 토큰이 게시 대상으로 확인한 값과 같고 편집 버전·게시 번호가 모두 바로 다음 값이면
현재 게시본과 초안이 같음을 표시하고 같은 초안의 재게시를 막는다.

**게시 이력 보기**를 누르면 어드민 BFF에서 `GET /api/v1/admin/store/theme/history?page=0&size=20`을 캐시 없이 읽는다.
목록은 게시 번호 내림차순으로 번호와 게시 시각을 표시한다. 복원하려면 게시 번호와 현재 초안 버전을 확인한다.
`POST /api/v1/admin/store/theme/history/{revision}/restoration`에 `{expectedVersion}`을 보내 선택한 색상과 글꼴로 초안을 교체한다.
복원 성공 시 미리보기에 복원된 초안을 반영하며 같은 초안의 복원 버튼은 비활성화한다. 스토어에 반영하려면 복원한 초안을 별도로 게시한다.
충돌과 응답을 확인할 수 없는 경우의 초안 재조회는 게시와 같은 흐름을 따른다.

### 2-3. 게시 테마 글꼴과 첫 HTML (#73)

[스토어 테마 API](../../backend/docs/store-theme-guide.md)는 어드민 저장에서 슬롯별 프리셋 ID를 받고, 공개 `GET /api/v1/store/theme`의
`tokens`에는 그 ID를 해석한 CSS 스택을 넣는다.

| 슬롯 | 저장 ID와 공개 스택 |
|------|---------------------|
| `--cf-font-sans` | `system-sans` → `system-ui, sans-serif` · `arial` → `Arial, sans-serif` |
| `--cf-font-display` | `georgia` → `Georgia, serif` · `system-sans` → `system-ui, sans-serif` |
| `--cf-font-serif` | `system-serif` → `serif` · `georgia` → `Georgia, serif` |

현재 ID는 모두 방문자 기기에 설치된 글꼴 또는 시스템 대체 글꼴로 해석된다. 국문·영문 첫 HTML에는 유효한 공개 스택을
`<html style>`에 적용한다. 홈에서 세 슬롯에 시스템 스택을 선택하면 웹폰트 요청과 글꼴 preload가 모두 0건이다.
슬롯을 생략하면 해당 브랜드 기본 CSS가 적용된다. 현재 브랜드의 Pretendard·Cormorant Garamond·Noto Serif KR은
이 경로에서 번들에 포함된 같은 출처 자산을 CSS와 사용 글리프에 따라 읽으며 `font-display: swap`으로 대체 글꼴을 먼저 표시한다.
홈 히어로 제목은 기존 크기와 지정된 줄을 사용한다. 선택한 글꼴로 줄이 제목 영역보다 넓어지면 그 영역 안에서 줄바꿈해
모바일에서 제목 끝이 잘리거나 PC에서 사진 위로 넘어가는 것을 막는다.

공개 응답에 프리셋 ID, 해당 슬롯에서 허용하지 않는 스택이나 브랜드 글꼴명, 임의 URL이 들어오면 응답 전체를 버리고
브랜드 기본 CSS로 표시한다. 공개 스택 검사는 출시 게이트를 켠 경로에서 수행하며 출시 전 기본값은 꺼짐이다.

#### 배포 전 확인

같은 빌드의 `.next/standalone`과 `.next/static`을 함께 제공한다. 현재 배포 후보의 기본 게이트 상태에서는 국문 `/`와 영문 `/en`이
공개 테마를 조회하지 않고 번들 기본 글꼴을 쓰는지 확인한다. standalone 합성 시험은 국·영문 홈과 검색 첫 응답의 HTML·HTTP `Link`와
동일 출처 글꼴의 전송을 대조한다. 게시본을 읽는 경우는 기존 시험처럼 격리된 소스 복사본에서만 게이트를
켜고 별도로 빌드한다. 시스템 프리셋·슬롯 생략·미게시·잘못된 응답은 새 Chromium 컨텍스트에서 원본 HTML의 `lang`과
`<html style>`, 실제 표시 글꼴로 확인한다. 유효한 시스템 프리셋으로 세 슬롯을 채운 홈은 글꼴 preload와 요청이 0건이다.
생략이나 응답 폴백으로 번들 글꼴을 쓰면 같은 출처의 필요한 `.woff`·`.woff2`만 200으로 응답한다. 원본 HTML과 최종 HTTP `Link`
헤더에서 font preload가 0건인지 확인한다. 배포 앞단에서 103 Early Hints를 사용하는 환경은 그 힌트도 확인한다.
번들 글꼴 응답을 지연해도 대체 글꼴이 표시되고 주요 링크를 조작할 수 있는지 확인한다. 시스템 프리셋은 첫 표시와 수화 뒤에
같은 게시 스택을 적용하는지 대조한다. 국·영문 홈에서 한 슬롯씩 생략해 그 슬롯의 번들 글꼴만 요청하는지도 확인한다.
영문 제목 슬롯을 생략한 게시본에서는 제목용 Latin 300 파일에 합성 404를 반환해 게시 스타일과 시스템 폴백 글리프가 표시되는지 확인한다.
[Chromium 글꼴 시험](../browser-tests/store-theme-publish-ssr.test.mjs) · [빌드 산출물 배치](deploy.md)

#### `next/font/local` 채택 전 승인과 검증

파일을 가리키는 게시 프리셋은 먼저 승인한다. 승인 자료에 슬롯별 저장 ID와 공개 스택, 로컬 파일의 출처·버전·라이선스, 지원 글리프·
서브셋·굵기·스타일을 기록한다. 국문과 영문에서 실제로 표시하는 텍스트를 기준으로 역할별 파일을 고른다. 국문 홈의 영문 제목처럼
한 화면에 언어가 섞일 수 있다. 이전 번들이 새 공개 스택을 읽는 경우와 새 번들이 이전 캐시·게시본의 스택을 읽는 경우에 유효한
글꼴이나 기존 번들 폴백을 사용하는지 확인한다. 두 방향은 배포 순서와 되돌리기 검증에 포함한다.

`next/font/local`의 기본 `preload: true`는 한 호출에 속한 파일 전체에 적용되며 공용 레이아웃에서 호출하면 하위 경로 전체에
힌트를 보낼 수 있다. 선택을 변수나 클래스에서만 처리하는 경우에도 원본 HTML과 HTTP 힌트를 검사한다. 현재 응답에 적용된
프리셋의 첫 화면에 필요한 같은 출처 파일만 사전 로딩 대상으로 정한다. 미선택 파일, 해당 화면에서 쓰지 않는 서브셋·굵기·스타일,
동일 파일의 중복 preload와 외부 글꼴 요청은 0건이어야 한다. 브라우저 네트워크 기록에서 CSS가 미리 읽은 파일을 재사용하는지
확인한다. 시스템 프리셋 슬롯의 후보 글꼴 preload는 0건이다. 미게시, 응답 실패 또는 출시 게이트가 꺼진 요청에서도 후보 글꼴
preload는 0건이다.

현행 Fontsource와 후보를 같은 국문·영문 문서, Chromium 버전, 화면 크기, 네트워크 조건의 빈 캐시에서 비교한다. 글꼴 요청 수와
실제 전송 바이트, 첫 콘텐츠 표시 시간(FCP), 레이아웃 이동(CLS)을 기록하고 느린 글꼴 응답 중의 가독성과 링크 조작을 확인한다.
배포 판정에 적용할 허용 회귀 폭은 측정 결과와 함께 승인한다.

## 3. 메뉴 (navigation)

헤더 메뉴는 컴포넌트가 아니라 브랜드 설정 `brand.content[locale].navigation`(`NavItem[]`, 타입은 `@cf/ui`)이 갖는다. 사업자마다 메뉴가 다르기 때문이다.

브랜드 문구(SEO · 메뉴 · 푸터 링크 · 메인 섹션)는 언어마다 `brand.content.ko` · `brand.content.en` 으로 나눈다(`BrandContent`). `brand.locales` 에 둔 언어는 모두 채운다. `href` 는 언어 접두어 없는 앱 경로로 적는다 — 앱의 `Link` 가 붙인다.

| 필드 | 쓰는 곳 |
|------|---------|
| `label` · `description` · `href` | 전체 메뉴 패널 — 대제목 + 한 줄 설명 (2열, 모바일 1열 전체 화면) |
| `primary: true` | PC(`lg` 이상) 헤더의 로고 아래 1차 메뉴 |
| `shortcut: true` | 모바일 헤더의 바로가기 줄 — 첫 화면에서 핵심 목록으로 가는 길 |

- 순서는 배열 순서다. 메뉴를 바꿀 때 `apps/storefront/src/components/header/*` 를 고치지 않는다.
- **브랜드 기본값의 링크(메뉴 · 푸터 · 메인 버튼)는 실제 화면만 가리킨다(#836).** 아직 없는 화면(컬렉션 · 브랜드 이야기 · 저널 · 입점처 · 고객센터)은
  기본값에 두지 않는다 — 게시 전이나 메뉴 API 장애 때 고객이 '준비 중'(404)으로 가지 않게 한다. 화면이 생기면 운영자가 메뉴 게시(#602)로 넣는다.
  `apps/storefront/src/lib/default-links.test.ts` 가 기본 링크의 첫 경로 조각이 `app/[locale]` 라우트인지 확인한다. 헤더 검색 아이콘은 상품 검색 화면 `/search`로 이어진다(#896).
- **게시 메뉴가 정본이다(#602).** 어드민 **쇼핑몰 설정 > 메뉴**가 게시한 메뉴(BE #599 `GET /api/v1/store/navigation?locale=`)를 `[locale]` 레이아웃이 푸터처럼 요청마다
  `loadStoreNavigation`(`src/lib/store-navigation.ts`, no-store · 3초)으로 읽는다. 게시본이 없거나(404) 읽지 못하면(장애 · 시간 초과 · 모양 불일치) 위 브랜드 설정 메뉴로 그린다(`navigationFor`). 빈 게시본은 빈 메뉴다.
  - 최상위 = `NavItem`(설명이 없으면 빈 값), 하위 = `children`(`NavLink`, 3단계는 그 `children`, 전체 메뉴 패널에서 대제목 · 설명 아래 링크 · 들여쓴 목록). 하위 설명은 헤더가 쓰지 않는다.
  - INTERNAL 은 경로 그대로(앱 `Link`), CATEGORY 는 `shopHref`(`/shop?category=`), EXTERNAL 은 `external: true` — 새 창(`noopener noreferrer`) + 스크린리더 새 창 안내, NONE 은 `href: null`(링크 없는 글자).
    틀린 항목(모르는 유형 · 빈 표시명 · 안전하지 않은 주소)은 하위째 빼고 나머지를 보인다.
  - 링크 없는 대제목은 1차 메뉴 · 바로가기 줄에 두지 않는다. 두 줄은 넘치면 가로로 스크롤하고(헤더 높이를 바꾸지 않는다), 패널의 긴 표시명은 줄바꿈한다(말줄임 없음).
- 아직 없는 화면도 링크로 둘 수 있다. 앱의 `not-found.tsx` 가 "준비 중" 문구로 받는다(상태는 404).

### 3-1. 메인 화면 (home)

메인 섹션도 브랜드 설정 `brand.content[locale].home`(`HomeSection[]`, 타입은 `@cf/ui`)이 위에서부터 정한다. `apps/storefront/src/components/home/*` 는 데이터만 그린다.

| 유형 | 내용 | 데이터 |
|------|------|--------|
| `HERO` | 제목(줄 배열) · 문구 · 주 버튼 `cta` + 보조 `secondaryCta`, PC · 모바일 세로 4:5 화보(따로), 선택 영상 | 설정 |
| `PRODUCT_PICK` | 대표 상품 n개 | 상품 목록 API(`categoryId` · `limit`) — 이름 · 가격을 설정에 적지 않는다 |
| `STORY` | 제목 · 본문 · 링크, `asymmetric`(이미지 2장 비대칭) / `centered` / `curtain`(전폭 사진 2~3장 스크롤 고정 · 캡션) / `panel`(어두운 면 · 단락 · 모티프 사진) | 설정 |
| `LOOK` | 착장 화보 + 구성 상품(옵션 선택 · 함께 담기) | 상품 상세 API(`productIds`) |
| `DETAIL` | Display 제목 + 같은 전신 사진(`frame`)을 스크롤 · 지점 클릭으로 확대(포인트별 `focus`). 스크립트 없으면 클로즈업 + 포인트 세로 | 설정 |

- 유형 이름은 BE 메인 전시 API(#63)의 섹션 유형과 같다. API 가 생기면 `content.home` 대신 응답을 넘긴다. `ROMANTIC_EDIT` 같은 브랜드 이름은 유형이 아니라 `title` 값이다.
- 화보가 없으면 `image: null` 과 `placeholder`(필요한 사진 · 비율)를 둔다. 같은 비율의 빈 자리가 그려져 레이아웃이 밀리지 않는다.
- API 를 쓰는 섹션은 실패하거나 비면 그리지 않는다(메인을 깨뜨리지 않는다).
- 새 유형을 더하면 `HomeSections` 의 `switch` 가 컴파일 오류로 알려 준다.
- 섹션 간격은 모바일 96 · 태블릿 120 · PC 160px(`HomeSections`), 섹션 제목은 Title 단계(28 / 48px). 레이아웃 명세 정본은 #59 댓글이다.
- 첫 화면을 채우거나 스크롤 고정(sticky)하는 요소는 헤더 높이 `--site-header-h`(`app/globals.css`)를 기준으로 한다 — `h-[calc(100svh-var(--site-header-h))]`, `top-[var(--site-header-h)]`. 헤더 줄 높이를 바꾸면 이 값도 바꾼다.
- 브랜드 모티프 모양은 토큰 `--cf-motif-radius`(border-radius 값, 중립은 0)다 — MOKOYURI 는 저고리 배래 곡선. 페이지당 1~2장(메인 Our Story 인물 사진 등)에만 쓰고 상품 이미지에는 쓰지 않는다.
- 섹션 첫 등장 모션(#57 §6): `HomeSections` 가 히어로를 뺀 섹션을 `Reveal` 로 감싸고, 섹션 안 요소에 `data-reveal="title|text|media"` 를 단다(`SectionHeading` · `MediaFrame` 은 기본으로 단다). 지연은 종류로 정한다(제목 0 → 글 75 → 사진 150ms, 24px). 하이드레이션 뒤 화면 아래 섹션만 숨김으로 바꾸므로 서버 렌더 · 스크립트 실패 · 움직임 줄이기면 그대로 보인다. 고정 위치 버튼을 품은 요소(`LookPicker`)에는 달지 않는다 — 움직이는 동안 transform 이 fixed 의 기준을 바꾼다.
- 스크롤에 따라 바뀌는 화면(Craft 확대)은 서버 렌더 · 하이드레이션 전에 스크립트 없는 기본 화면을 그린다(`useSyncExternalStore` 로 하이드레이션 여부를 읽는다 — effect 안 setState 금지). transform 만 움직이고 `motion-reduce` 면 전환을 끈다.
- 메인 `LOOK` 의 `LookPicker` 는 `floatingAction` 으로 모바일 하단 고정 담기 버튼을 쓴다(목록이 보일 때만). 상품 상세는 구매 패널 하단 바가 있어 쓰지 않는다.
- 가로 스와이프 목록(`overflow-x-auto`)에는 `relative` 를 준다 — 안의 `sr-only`(absolute)가 스크롤 상자 밖 기준으로 잡혀 페이지 가로 스크롤을 만든다.
- 상품 상세 이미지(`ProductGallery`, #60)는 4:5 · 각진 모서리. PC 는 7열 폭에 한 장씩 세로로 이어 붙이고(오른쪽 5열 구매 정보가 sticky), 모바일은 전폭 가로 스와이프 + 아래 `1 / n` 글자(점 금지). 목록 카드는 3:4 그대로다.
  착용 영상(`images[].mediaType === 'VIDEO'`, BE #61)은 같은 4:5 칸에 노출 순서대로 섞인다(`ProductVideo`). 포스터(`posterUrl`) + 재생 표시를 먼저 보이고 영상 파일은 받지 않는다. 누르면 그 자리에서 `<video controls muted playsInline>` 로 바꿔 재생한다 — 자동재생 없음, 소리는 꺼진 채 시작, 움직임 줄이기 설정이면 반복하지 않고, 가로 스와이프로 화면 밖에 나가면 멈춘다. 크게 보기는 이미지만 넘겨 보고 `1 / n` 위치 글자는 영상까지 센다. 영상 URL 은 BE 가 우리 스토리지 URL 만 내려 화면에서 거르지 않는다. JSON-LD `image` 에는 영상을 넣지 않는다.
- 상품 상세 모바일 첫 화면에 가격 · 배송 안내 · 구매 버튼이 보여야 한다(하단 고정 바 포함) — 사진을 헤더 바로 아래에 붙이고 경로(breadcrumb)는 PC 에서만, 요약은 모바일에서 구매 패널 아래로 내린다. 하단 바는 패널의 수량 · 담기 버튼 묶음이 바 위로 올라와 보일 때만 숨는다(가격 줄을 기준으로 하면 화면 높이에 따라 첫 화면부터 숨는다).
- 배송 안내(`lib/catalog/delivery-note`)는 가격 바로 아래 · 하단 바에 보인다 — 프리오더 발송 예정 + 배송비 정책(기본 배송비 · 무료배송 기준). 맞춤 제작 기간은 맞춤 제작 안내 블록에만 둔다(중복 금지).
  - **프리오더**(상세 `preorder`, BE #61 · api-design-guide §2-7)는 `프리오더 · 11월 20일부터 순차 발송`(예정일이 null 이거나 읽을 수 없으면 `프리오더 · 발송일 추후 안내`) 한 줄을 `bg-accent` 블록으로 가격 바로 아래 · 바텀시트 상단에 보이고, 하단 바 한 줄은 배송비 대신 이 문구다. 배송비 줄은 일반 상품과 같이 그 아래에 둔다. 일반 상품은 블록이 없다.
  - 예정일은 `yyyy-MM-dd`(스토어 현지 날짜, 시간대 없음)라 `new Date(문자열)` 로 읽지 않는다(`parseDateOnly` — UTC 날짜로 고정). 표시는 스토어 언어 `Intl.DateTimeFormat`(국문 `11월 20일`, 영문 `November 20`), 올해가 아니면 연도를 붙인다. 상세는 서버에서 문구를 만들어 넘긴다(`preorderNote`).
  - 프리오더의 판매 가능 · 품절 판정은 일반 상품과 같다 — 화면은 안내만 더하고 구매 흐름(`purchaseTarget`)은 바꾸지 않는다.
- 하단 바의 구매하기는 옵션 · 수량 · 담기를 담은 바텀시트(`<dialog>`)를 연다 — 패널과 같은 선택 상태를 쓴다. 맞춤 제작 · 판매중이 아닌 상품은 패널로 스크롤한다(`purchaseTarget`). 시트의 여백은 dialog 가 아니라 안쪽 wrapper 에 둔다(dialog 를 직접 누른 것만 배경 클릭). 열린 동안 뒤 페이지 스크롤을 막고, `lg` 이상으로 넓어지면 닫는다(보이지 않는 modal 이 페이지를 inert 로 만든다).
- 상품 목록 카드(`ProductCard`, #60)는 모바일 2열 · 좌우 여백과 가로 간격 8px · 이름 한 줄 말줄임 · 13px, PC 4열 · 24 / 56px · 14px. 두 번째 이미지(`hoverImage`)가 있으면 hover · 포커스 때 겹쳐 바꾸고, 한 장이면 살짝 확대만 한다. `hoverImage` 는 목록 `GET /api/v1/products` · 메인 전시 상품 카드가 함께 주는 BE 확정 필드다(BE #300, 모양은 `thumbnail` 과 같다) — 정지 이미지 중 두 번째이고 영상은 세지 않으며, 1장 이하면 `null` 이다. 메인 상품 픽 카드도 같은 `ProductCard` 라 똑같이 바뀐다. 목록 `preorder: true` 면 가격 줄 뒤에 `· 프리오더` 를 글자로 붙인다(pill 금지). 판매중이 아니면 판매 상태만 보인다. 목록에는 예정일이 오지 않는다.
- 상품 상세 공통 안내(`ProductInfoAccordion`, #60)는 구매 패널 아래 `<details>` 아코디언이다(선 없이 여백, 스크립트 없이 동작). 사이즈 가이드 표 · 배송 · 교환 문구는 브랜드 설정 `content[locale].productInfo` 이고, null 인 항목은 그리지 않는다 — 기간 · 교환 조건 · 치수는 고객사 확인 값만 넣는다. 배송비 줄은 브랜드 설정이 아니라 delivery 정책 API 값이다(`architecture.md` §8, #171) — 정책이 있으면 브랜드 문단이 없어도 배송 · 교환 항목을 그리고 맨 위에 둔다. 상품 사이즈표(#218)가 있으면 사이즈 가이드 항목을 그 표로 그리고, 표의 첫 열(사이즈)은 가로 스크롤해도 왼쪽에 고정된다(`architecture.md` §8-1). 상품마다 다른 소재 · 관리 · 핏은 상품 데이터가 생기면 같은 아코디언에 더한다.
- 상품 목록 모바일(`ShopFilters`, #60)은 최상위 카테고리 줄만 화면에 두고, 정렬 · 세부 카테고리는 하단 고정 버튼 `정렬 · 필터` 로 여는 바텀시트에 둔다. 시트는 Popover API(`popover` · `popoverTarget`)라 스크립트 없이 열리고 바깥 · ESC 로 닫힌다. 시트에 `key={shopHref(query)}` 를 줘서 링크로 주소가 바뀌면 닫힌 채로 다시 그린다.

### 3-2. Shop the Look

메인 `LOOK` 과 상품 상세 SHOP THE LOOK 은 같은 구성품 목록 `components/product/look/LookPicker` 를 쓴다.

- 상세는 룩 API(BE #62, 계약 정본 BE `api-design-guide.md` §2-11) `GET /api/v1/products/{productId}/looks` → `{looks:[{lookId, title, image, products}]}` 를 부른다.
  `products` 는 상품 목록 항목과 같은 카드이고 숨긴 룩 · 숨긴 상품은 서버가 뺀다. 없거나(404) 실패하거나 비면 영역을 그리지 않는다.
  룩은 4개까지, 하나면 화보 | 구성품 두 칸, 여럿이면 PC 3열 · 모바일 가로 스와이프(72vw).
- 응답은 `normalizeProductLooks`(`lib/catalog/product-looks.ts`)로 계약 모양에 맞춘다 — `looks` 가 배열이 아니면 빈 목록, 아이디 · 제목 없는 룩 · 중복 룩은 빼고,
  `products` 가 없으면 빈 배열, 이미지 주소가 없으면 화보 없이 둔다. 모양이 어긋나도 상세 페이지는 깨지지 않는다.
- 구성품 카드는 순서 · 아이디만 쓰고 옵션 · SKU 는 상품 상세 API 로 받는다(같은 상품은 한 번). 못 받은 상품은 빠진다.
  구성품이 없으면(`products: []` · 상세를 모두 못 받음) 룩은 남기고 "함께 담기" 만 숨긴다. 화보도 구성품도 없는 룩은 그리지 않는다.
- 제목 · 설명 · 대체 텍스트는 평문이라 텍스트 노드 · 속성으로만 넣는다(HTML 로 해석하지 않는다). 설명의 개행은 `whitespace-pre-line` 으로 살린다
  (설명은 룩 상세 응답에만 있어 상품별 룩에서는 비어 있다).
- 판매중 · 일반 상품만 함께 담기에 넣은 채로 시작한다. 품절 · 판매 종료는 막고 상태를 글자로, 맞춤 제작은 치수가 필요해 상품 상세로 보낸다.
- 담을 SKU 는 `lookCartLines` 가 정한다. 옵션이 덜 골라진 상품이 하나라도 있으면 담지 않는다(일부만 담기지 않게). 합계는 보이지 않는다 — 금액은 장바구니가 서버 값으로 보인다.
- "함께 담기" 는 고른 SKU 를 한 줄씩 차례로 장바구니(#26)에 담는다. 중간에 거절되면(상한 · 품절) 나머지는 담고 담긴 수와 이유를 함께 알린다(`docs/architecture.md` 담기 버튼).

## 4. 고객사 정보

사업자등록번호·대표자 등 실정보는 테마 · env · 번들에 넣지 않는다(공개 저장소). 정본은 어드민 **쇼핑몰 설정 > 쇼핑몰 정보**(#568)가
저장하는 쇼핑몰 공개 정보(BE #566, `backend/docs/api-design-guide.md` 쇼핑몰 공개 정보)다. 저장 즉시 공개된다.

- 스토어프론트 `[locale]` 레이아웃이 요청마다 `loadStoreProfile`(`src/lib/store-profile.ts`)로 익명 `GET /api/v1/store/profile` 을 부른다.
  BE 계약대로 캐시하지 않고(no-store) 3초에 끊는다. 같은 요청의 메타데이터와는 React `cache` 로 한 번만 부른다.
- 상태는 셋이다. **등록**: 푸터(`components/footer/SiteFooter`)가 법정 정보(상호 · 대표 · 등록번호 · 통신판매업 신고번호 · 주소)를 아래 13px,
  고객센터(전화 · 이메일 · 운영 시간)를 위 줄 오른쪽에 보이고, 탭 제목 · 저작권 표시 이름을 쇼핑몰 이름으로 쓴다.
  **미등록**(404 `STORE_PROFILE_001`): 사업자 · 고객센터 블록 없이 브랜드 패키지 이름으로 그린다.
  **장애**(그 밖의 실패 · 시간 초과 · 모양 불일치): 지난 값 · 다른 브랜드 값을 대신 보이지 않고 안내 한 줄만 둔다.
- 등록번호 이름 · 공개 확인 링크는 국가 코드로 고른다(`src/lib/business-info.ts` 의 `REGISTRIES`). 지금은 KR 만 규칙이 있다 —
  사업자등록번호 10자리면 공정위 사업자 정보 확인 링크. 규칙이 없는 국가는 일반 이름(`footer.registrationNumber`)으로 번호만 보인다.
- 워드마크 · 로고 · 폰트 · 색은 쇼핑몰 정보가 아니라 브랜드 패키지다.
- 푸터 구성(#59): 위 줄 링크 · 연락처 → 화면 폭 가득 워드마크(`Wordmark`, 브랜드 이름을 SVG `textLength` 로 자간만 벌려 양 끝을 맞춘다) → 법정 정보. 모바일은 링크 1열부터 같은 순서다.
- 메인에서만 브랜드 설정 `brand.content[locale].footerBackdrop` 화보를 밝기 0.62 로 깔고 글을 Porcelain(`text-bg`)으로 바꾼다. 화보가 null 이면 같은 어두운 단색 면이다. 메인 판별은 `useSelectedLayoutSegment() === null`(`FooterSurface`) — proxy rewrite 뒤 `usePathname` 은 주소와 다를 수 있다. 그라데이션 금지라 스크림을 두지 않으니 화보는 아래쪽이 어두운 컷으로 고른다.
- 푸터의 약관 · 개인정보처리방침 링크는 브랜드 설정 `brand.content[locale].footerLinks`에 둔다. 개인정보처리방침은 `emphasis: true`로 굵게 둔다.
- 고객센터(#897)는 `/customer-care`에서 공개 프로필의 공용 이메일과 유효한 선택 전화번호를 국문 · 영문 화면에 표시한다. 유효한 공개 이메일이 없거나 프로필 조회에 실패하면 화면을 404로 처리하고 푸터 · 메뉴에서 해당 링크를 숨긴다. 메뉴 게시본(#602)이 있으면 게시 항목을 따르며, 게시본이 없으면 브랜드 기본 메뉴에 조건부로 추가한다.
- 배송비 원천은 기존 공개 배송비 정책이다. 배송 기간과 교환·반품은 공개 고객 안내 API(`GET /api/v1/store/customer-care-guides?locale=ko|en`)로 현재 언어의 게시본을 조회한다. 요청에는 인증 정보를 싣지 않으며 응답을 캐시하지 않는다. 게시된 문구는 줄바꿈을 유지한 평문으로 표시한다. 페이지에서 게시 안내의 제목·본문을 검색한다. 검색어는 브라우저 안에서만 쓰고 조회나 주소에 싣지 않는다.
  일치하는 항목 없음, 미게시·빈 안내, 조회 오류를 구분하며 공개 연락처 표시를 유지한다. 위젯 설정이 켜져 있으면 기존 회원 상담 또는 로그인으로 이어진다.
  이 검색은 공개 고객 안내의 두 항목을 대상으로 한다. FAQ는 검색에 섞지 않는다(#469은 내부 검색을 제공한다). 공개 프로필의 자유 형식 운영 시간은 로케일이 지정되지 않아 고객센터 화면에서 보류한다.
- 자주 묻는 질문(#223)은 공개 FAQ API(`GET /api/v1/support/faqs?locale=KO|EN`, #222)를 인증 정보 없이 캐시 없이 서버에서 조회해 같은 화면의 FAQ 섹션에 10개씩 보인다(`lib/customer-faqs.ts`).
  카테고리 · 검색어 · 페이지는 주소 쿼리 `faqCategory`(BE 코드) · `faqKeyword` · `faqPage`(1부터, 1이면 생략)이고 링크는 `#customer-care-faq` 로 섹션에 돌아온다. 모르는 카테고리 · 양의 정수가 아닌 페이지는 API에 보내지 않고 전체 · 첫 페이지로 둔다. 낱말 검색은 JS 없이 동작하는 GET 폼이며 현재 언어 경로 · 카테고리를 유지하고 첫 페이지로 간다.
  검색어는 앞뒤 공백을 빼고, 비었거나 100자(UTF-16)를 넘으면 API에 보내지 않는다. 카테고리 · 이전 · 다음 링크는 검색어를 유지하고, 고객이 쓴 글이라 로그로 남기지 않는다. 정식 주소는 쿼리 없는 `/customer-care` 하나다.
  카테고리 표시 이름은 응답의 국문 metadata name 대신 언어 사전에서 코드로 찾고, 모르는 코드는 항목만 라벨 없이 보인다. 질문을 누르면 네이티브 `details` 로 답변을 펼치며, 질문·답변은 줄바꿈을 유지한 평문으로 표시한다.
  비어 있음(전체 · 카테고리별), 페이지 범위 초과(첫 페이지 링크), 조회 실패를 구분하고, 실패해도 연락처 · 배송비 · 고객 안내는 그대로 보인다.
- 브랜드 인스타그램은 브랜드 설정 `brand.content[locale].instagram`(계정 주소 · 계정 이름 · 사진 4장, 없으면 null)이다. 메인 06 Our Story 아래 줄로만 쓴다(`docs/architecture.md` §10). 계정 주소는 공개 정보라 저장소에 둔다.
- 테스트 · 예시에는 실정보가 아닌 자리 값(`000-00-00000`, `홍길동`)만 쓴다.

## 5. 새 브랜드 추가

1. `packages/theme-mokoyuri` 를 복사해 `packages/theme-<brand>` 를 만들고 이름·`theme.css` 값·`brand.ts`(여는 언어 `locales`, 언어별 `content`)를 바꾼다.
2. 앱 `package.json` 의 `"@cf/brand": "workspace:@cf/theme-<brand>@*"` 한 줄을 바꾼다.
3. `pnpm install && pnpm build`.

## 6. 현재 MOKOYURI 테마 — "Romantic Heritage" (#57)

배경은 아이보리, 핑크는 일부 구간만. 고급스러운 로맨틱 70% · 한국적 정체성 20% · 현대적 미니멀 10%.

| 토큰 | 값 | 이름 | 대비(배경 대비) |
|------|-----|------|-----------------|
| `bg` | `#f7f3ef` | Porcelain | — |
| `fg` · `primary` | `#302b2c` | Soft Black | 12.6:1 |
| `muted-fg` | `#6e5f5e` | Dusty Rose 를 어둡게 | 5.5:1 |
| `border` | `#b9a7a5` | Dusty Rose | 입력 · 선택 컨트롤 테두리 전용 (글자로 쓰면 2.1:1 로 AA 미달) |
| `accent` | `#e7d4d7` | Blush | 위 글자는 `accent-fg`(Soft Black, 9.8:1) |
| `muted` | `#efe8e3` | Porcelain 한 단계 짙게 | — |

- 모서리 `--cf-radius-md: 0` — 이미지 · 버튼을 각지게, 둥근 카드 UI 를 쓰지 않는다.
- 최소 글자 `--cf-text-xs: 0.8125rem`(13px) — #57 §4 "13px 미만 금지". 메뉴 · 상품명 · 가격 · 법정 정보의 Small 단계 하한이다.
- 글꼴: 본문 Pretendard(가변), 영문 제목 Cormorant Garamond(300 · 400 · 400 italic), 한글 감성 문구 Noto Serif KR(400). 모두 OFL-1.1.
  마루부리는 npm 배포가 없어 Noto Serif KR 로 갔다 — 바꾸려면 `--cf-font-serif` 와 import 만 바꾼다.
- 세일 · 강조용 버건디 포인트는 아직 넣지 않았다(고객사 확인 대상).
