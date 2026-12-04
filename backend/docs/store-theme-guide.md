# 스토어 테마 API (#72)

스토어 운영 설정을 소유하는 operations-service의 `storetheme`에 배포당 테마 하나를 둔다.
상품과 전시를 맡는 product-service와 연동 없이 기존 Gateway의 `/api/v1/store/**`, `/api/v1/admin/store/**`를 사용한다.

| 메서드와 경로 | 권한과 동작 |
|---|---|
| `GET /api/v1/store/theme` | 비로그인 허용. `dataBody: {tokens}`로 현재 게시 토큰을 읽는다. 첫 게시 전에는 `{tokens: {}}`다. |
| `GET /api/v1/admin/store/theme` | SETTINGS_READ. `{version, draft, publishedRevision, colorPresets, fontPresets}`를 반환한다. 등록 전 `version`·`publishedRevision`은 null이고 `draft`는 빈 객체다. |
| `PUT /api/v1/admin/store/theme` | SETTINGS_MANAGE. `{expectedVersion, colorPreset?, colors?, fontPresets?}`로 초안을 전체 교체한다. 최초 저장의 `expectedVersion`은 null 또는 생략이다. |
| `POST /api/v1/admin/store/theme/publication` | SETTINGS_MANAGE. `{expectedVersion}`의 초안을 게시한다. 현재 게시본과 토큰이 같으면 이력과 버전을 유지한다. |
| `GET /api/v1/admin/store/theme/history?page=0&size=20` | SETTINGS_READ. 게시 번호 내림차순 `PageResponse`로 `{revision, tokens, publishedBy, publishedAt}`을 반환한다. 페이지 크기는 1~100이다. |
| `POST /api/v1/admin/store/theme/history/{revision}/restoration` | SETTINGS_MANAGE. `{expectedVersion}`으로 지정한 이력을 초안에 복사한다. 검토 후 별도로 게시하면 이전 테마가 새 게시 번호로 공개된다. |

두 설정 권한은 기존 정책대로 ADMIN·OWNER가 가진다. 그 밖의 로그인 역할은 403, 익명 어드민 요청은 401이다.
성공한 쓰기는 어드민 상세를 반환하며, 편집 버전은 JSON 정수로 주고받으며 상태가 실제로 바뀌면 증가한다. `publishedBy`는 문자열 회원 ID다.
어드민 응답은 `no-store`다. 공개 응답은 `public, max-age=60`과 게시 번호 기반 약한 ETag를 제공한다.
조건부 GET은 ETag가 일치하면 304로 응답하며, 게시 후 최대 60초간 캐시에 직전 응답이 남을 수 있다.

## 토큰과 프리셋

요청에서 `colorPreset` ID(중립 `neutral`, 네이비 `navy`) 또는 아래 10개 키로 구성한 `colors` 객체 중 하나를 보낸다.
어드민 상세의 `colorPresets`는 프리셋 ID별 토큰 맵이다. 사용자 지정 색의 형식은 6자리 HEX이고 저장 시 소문자로 정규화한다.

| 분류 | 허용 키 (`--cf-color-` 접두어) |
|---|---|
| 표면과 텍스트 | `bg`, `fg`, `muted`, `muted-fg`, `border`, `danger` |
| 주요·강조 | `primary`, `primary-fg`, `accent`, `accent-fg` |

WCAG 상대 휘도로 `fg/bg`, `muted-fg/bg`, `fg/muted`, `muted-fg/muted`, `primary-fg/primary`,
`accent-fg/accent`, `fg/accent`, `primary/bg`, `primary/muted`, `danger/bg`, `danger/muted`를 검사한다. 4.5:1 미만은 반올림 전 값으로 거절한다.
`fontPresets`는 `--cf-font-sans`, `--cf-font-display`, `--cf-font-serif`의 선택적 프리셋 ID를 받는다.
어드민 상세는 글꼴 키별 프리셋 ID와 안전한 CSS 스택을 공개한다. 초안과 게시본에는 해석된 스택을 저장한다.
생략한 글꼴 키는 빌드 시점 CSS 값을 계속 사용한다.

## 오류와 운영

- `400 STORE_THEME_002` 대비 미달, `STORE_THEME_003` 글꼴 키 또는 프리셋 미허용, `STORE_THEME_101` 색 키·프리셋·형식 오류.
- `400 STORE_THEME_100` JSON 형식 오류, `STORE_THEME_102` 버전·게시 번호·페이지 범위 오류, `STORE_THEME_198` 경로·쿼리 형식 오류.
- `404 STORE_THEME_004` 해당 게시 이력 없음. `409 STORE_THEME_005` 초안 없음.
- `409 STORE_THEME_001` 편집 버전 불일치 또는 동시 쓰기. 편집 상태를 다시 읽고 변경 사항을 확인한 후 재시도한다.

`operations.store_theme`에 초안과 편집 버전을 두고 `operations.store_theme_publication`에는 게시 스냅숏을 쌓는다.
운영 적용 전 PR의 Hibernate 생성 DDL을 실행한다. 기존 설정 데이터 이관·초기 삽입 및 새 런타임 환경 변수는 필요 없다.
#73은 어드민 미리보기·편집·복구 UI와 스토어프론트 토큰 적용을 담당한다. 공개 API 실패나 빈 토큰이면 기존 CSS를 사용한다.
API 계약 리뷰어는 `seonghoho`다.
