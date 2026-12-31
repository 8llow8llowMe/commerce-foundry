# 페이지 빌더 문서 기반 (#74)

product-service의 `pagedocument`가 페이지 slug와 불변 문서 버전을 소유한다. 메인 전시(#63)는 기존 섹션을 사용한다.
페이지 문서는 관리자 초안과 불변 문서 버전, 별도의 게시 이력으로 다룬다. 고객 조회는 명시적으로 게시한 문서 원문을 제공한다.
스토어프론트 공개 렌더러는 스키마 1·2(이미지 블록 포함)를 그린다([공개 렌더러](../../frontend/docs/page-builder-public-renderer.md)). 어드민의 이미지 블록 추가는 빌더(#75)의 후속 범위다. 게시 문서가 참조하는 이미지는 [익명 게시 이미지 조회](#익명-게시-이미지-조회)로 내준다.

## 고객 게시 문서 조회

- `GET /api/v1/pages/{slug}`는 로그인 없이 호출한다. Gateway는 이 slug 경로와 아래 [게시 이미지](#익명-게시-이미지-조회) 경로의 GET만 product-service로 전달한다.
- 성공 응답은 200이며 공통 `Response` 봉투의 `dataBody.documentJson`에 저장 당시 JSON 문자열을 담는다. 원문의 `schemaVersion`과 `blocks`를 그대로 전달한다.
- 해당 slug의 페이지가 없거나 문서를 게시한 적이 없으면 404 `PAGE_DOCUMENT_001`이다. 잘못된 slug는 400 `PAGE_DOCUMENT_101`이다. 성공과 이 두 오류 응답에는 `Cache-Control: no-store`를 적용한다.
- 가장 큰 게시 버전 번호에 해당하는 같은 페이지의 불변 문서를 반환한다. 편집 또는 복원으로 생긴 초안은 관리자가 명시적으로 게시한 시점부터 고객 조회에 반영된다.
- 상품·룩 참조는 원문에 저장된 ID를 반환한다. 참조 상세의 조회와 가시성 처리 및 화면 렌더링은 후속 범위다.

### 익명 게시 이미지 조회

`GET /api/v1/pages/{slug}/assets/{assetId}`(#75)는 로그인 없이 현재 게시본(가장 큰 게시 버전)이
[버전별 자산 참조](#페이지-이미지-자산)에 기록한 이미지만 바이트로 반환한다. 스토어프론트는 문서의 `assetId`로 이 경로를 만들어 `<img src>`에 쓴다.

- 성공은 200이며 원장에 확정한 MIME, `Content-Length`, `Cache-Control: public, max-age=300`, `X-Content-Type-Options: nosniff`,
  `Content-Security-Policy: sandbox`를 쓴다. 공개 캐시 헤더는 동시 읽기 자리를 얻고 객체를 다 읽은 뒤에만 쓴다.
- 잘못된 slug는 400 `PAGE_DOCUMENT_101`이다. 미게시 페이지, 최신 초안이나 이전 게시본에만 있는 이미지, 다른 페이지의 자산, 없는 자산,
  형식이 틀린 자산 ID(대문자 포함)는 모두 404 `PAGE_DOCUMENT_003`이다. 게시 여부를 따로 알려 주지 않으며, 형식 오류는 DB를 조회하기 전에 거른다.
- 동시 읽기 포화는 503 `PAGE_DOCUMENT_030`과 `Retry-After: 1`, 스토리지 장애와 원장은 있는데 객체가 없는 경우는 `Retry-After` 없는 503 `030`이다.
  모든 오류는 `Accept: image/*` 요청에도 JSON 봉투이고 `Cache-Control: no-store`다. 404를 캐시하면 게시 직후에도 깨진 이미지가 남는다.
- 판정은 짧은 읽기 트랜잭션 한 번이고, 스토리지 HEAD·GET 중에는 DB 커넥션을 쥐지 않는다. 객체 전체(최대 10MiB)를 메모리로 읽어
  응답을 다 쓸 때까지 쥔다. 관리자 미리보기와 자리를 나눈 바이트 가중 공정 세마포어로 동시에 올리는 합을 80MiB(1MiB 단위 올림)로 묶고,
  자리를 기다리거나 쥔 요청이 이미 32건이면(Tomcat 기본 풀 200의 약 16%) 기다리지 않고, 2초 기다려도 자리가 없으면 포화로 답한다.
  익명 포화는 DEBUG로만 남긴다(누구나 부를 수 있어 폭주가 로그 양으로 번지지 않게).
- Gateway는 이 GET을 세지 않는다. 정책 밖 전역 익명 폭주는 LB가 맡는다([보안 가이드](security-guide.md) §7-3·§7-4).
- 회수는 이미지를 뺀 새 버전을 게시하는 것이다. 원본 서버는 재게시 커밋 즉시 404로 바뀌지만 CDN 퍼지를 두지 않으므로
  브라우저·BFF·CDN 사본은 최대 300초 남는다(2026-12-16 결정, 수용 범위). 이미 받은 파일은 회수할 수 없다.
  판정과 응답 사이에 재게시가 끼면 옛 이미지가 한 번 더 나갈 수 있으며, 이것도 같은 수용 범위다.
- 바이트를 다시 인코딩하지 않으므로 EXIF 등 메타데이터가 그대로 익명에게 나간다. 제거 여부는 [게이트](#스키마-2-쓰기-게이트) 조건이다.
- Bearer 토큰을 보내면 공개 경로여도 Gateway가 검증하므로, 만료된 토큰이 실린 요청은 401이다. 스토어프론트 BFF의 일반 프록시는 로그인 사용자의
  `/api/v1/**` 요청에 쿠키의 토큰을 붙이지만(`frontend/packages/api-client/src/server/proxy.ts`), 스토어프론트 BFF 는 전용 핸들러로 토큰 없이 중계한다
  ([익명 이미지 중계](../../frontend/docs/architecture.md#익명-이미지-중계-75)). 응답은 사용자와 무관해 정보 노출은 없고, 토큰이 실리면 검증 비용과 401 한 번의 깨짐만 생긴다.

## 관리자 초안 API

Gateway는 아래 메서드·경로 조합을 product-service에 전달한다. 공통 어드민 JWT 체인이 운영자 역할을 확인하고, product-service가 기능 권한을 판정한다.

| HTTP | 요청 | 응답 | 권한 |
|---|---|---|---|
| `POST /api/v1/admin/pages` | `slug`, `title`, `documentJson` | 201, 생성한 버전 1. `Location`은 단건 초안 경로 | `CATALOG_MANAGE` |
| `GET /api/v1/admin/pages/{pageId}` | 양수 페이지 ID | 200, 최신 초안 버전 | `CATALOG_READ`와 `CATALOG_MANAGE` |
| `PUT /api/v1/admin/pages/{pageId}` | `expectedVersion`, `title`, `documentJson` | 200, 새 버전 | `CATALOG_MANAGE` |

- 생성·편집·게시·복원은 운영자별 `admin-page-draft-write` 버킷을 공유한다. 기본 분당 12회·순간 5회이며, 초과 시 429 `GATEWAY_006`과 `Retry-After`를 받는다. 조회는 세지 않는다.
- 이미지 업로드 발급·확정 POST는 초안 버킷을 쓰지 않고 운영자별 `admin-page-image-upload` 버킷(기본 분당 60회·순간 20회)으로 센다. 초과 응답은 같다. 이미지 미리보기 GET은 세지 않는다.
- Gateway의 기본 2MB 상한은 인코딩된 요청 본문 전체에 적용된다. 초과 시 413 `GATEWAY_007`이며, product-service는 별도로 `documentJson` 원문의 65,536바이트 상한을 검증한다.
- 공통 `Response` 봉투의 `dataBody`에 문자열 `pageId`·`authoredBy`, 고정 `slug`, `version`, `title`, `schemaVersion`, `documentJson`, UTC `createdAt`을 담는다. 성공 응답은 `no-store`다.
- `documentJson`은 JSON 문서가 들어 있는 문자열이다. 원문을 그대로 검증해 UTF-8 바이트 수와 중복 키를 판정한다. `expectedVersion`은 직전 조회나 저장 응답의 양의 정수 `version`이다.
- Gateway 본문 상한 검사 이후 익명은 401이며, 고객 토큰은 403이다. 형식에 맞는 요청에서 기능 권한이 없는 운영자도 403이다. 인증 후에는 MVC 바인딩 오류가 메서드 인가보다 먼저 400으로 반환될 수 있다. 미게시 문서의 조회·생성·저장은 이 권한을 가진 관리자와 소유자에게만 허용한다. 저장 작성자는 인증 토큰에서 가져온다.
- 없는 페이지는 404 `PAGE_DOCUMENT_001`, 중복 slug는 409 `PAGE_DOCUMENT_020`, 버전 불일치와 잠금 경합은 409 `PAGE_DOCUMENT_021`이다. 충돌 시 최신 초안을 다시 조회한다.
- 400 입력 오류는 `PAGE_DOCUMENT_101`~`110`, 이미지 자산 참조 `PAGE_DOCUMENT_112` 또는 형식 오류의 상품 서비스 공통 봉투 코드로 반환한다. 감사는 생성·저장 행위, 작업자와 페이지 ID, 결과를 기록한다.

## 관리자 버전 이력 API

공통 어드민 JWT를 사용하며, 최신 초안 조회와 같은 `CATALOG_READ`와 `CATALOG_MANAGE` 권한을 모두 요구한다.

| HTTP | 요청 | 응답 |
|---|---|---|
| `GET /api/v1/admin/pages/{pageId}/versions` | 양수 페이지 ID, `page` 기본 0, `size` 기본 20(1~100) | 200, 버전 번호 내림차순 `PageResponse` |
| `GET /api/v1/admin/pages/{pageId}/versions/{version}` | 양수 페이지 ID와 버전 번호 | 200, 지정 버전의 저장 당시 문서와 메타데이터 |

- 목록의 `contents`에는 문자열 `pageId`·`authoredBy`, `version`, `title`, `schemaVersion`, UTC `createdAt`을 담는다. 문서 본문은 단건 응답에서 볼 수 있다.
- 마지막 페이지를 넘으면 빈 `contents`와 같은 전체 건수를 반환한다. 한 목록 요청의 범위와 전체 건수는 읽기 시작 시 페이지의 최신 버전에 맞춘다.
- 단건 응답은 최신 초안과 같은 응답 구조이며, 저장 당시의 `documentJson` 문자열을 반환한다. 쓰기 시점의 검증 규칙은 다시 적용하지 않는다.
- 페이지가 없거나 해당 페이지에 요청한 버전이 없으면 404 `PAGE_DOCUMENT_001`이다. 잘못된 페이지·버전 번호는 400 `PAGE_DOCUMENT_109`·`PAGE_DOCUMENT_111`, 페이지네이션 범위 오류는 400 `PRODUCT_101`·`PRODUCT_102`, 숫자 형식 오류는 400 `PRODUCT_198`이다.
- 두 응답은 `no-store`다. 조회는 버전을 생성하거나 쓰기 감사(`PAGE_DOCUMENT_CREATE`·`PAGE_DOCUMENT_SAVE`)를 남기지 않는다.
  권한이 없는 운영자의 403은 기존 `ADMIN_ACCESS_DENIED` 감사 정책을 따른다.

## 관리자 게시 이력과 초안 복원

동일한 어드민 JWT와 Gateway 본문 상한을 적용한다. 세 응답 모두 기존 성공 봉투와 `no-store`를 쓴다.

| HTTP | 요청 | 응답 | 권한 |
|---|---|---|---|
| `POST /api/v1/admin/pages/{pageId}/publication` | `expectedVersion`에 사용자가 확인한 최신 초안 버전 | 200, 게시 기록 | `CATALOG_MANAGE` |
| `GET /api/v1/admin/pages/{pageId}/publications` | `page` 기본 0, `size` 기본 20(1~100) | 200, 문서 버전 번호 내림차순 게시 기록 `PageResponse` | `CATALOG_READ`와 `CATALOG_MANAGE` |
| `POST /api/v1/admin/pages/{pageId}/publications/{version}/restoration` | 경로에 복원할 게시 문서 버전, 본문 `expectedVersion`에 확인한 최신 초안 버전 | 200, 복원 요청 뒤 최신 초안 | `CATALOG_MANAGE` |

- 게시 기록은 문자열 `pageId`·`publishedBy`, 정수 `version`, UTC `publishedAt`을 담는다. 게시 이력이 비어 있으면 미게시다.
  가장 큰 게시 버전 번호가 현재 게시본이며, 원문은 기존 문서 단건 조회로 확인한다. 이력은 해당 요청이 읽은 최대 게시 번호를 범위의 상한으로 사용한다.
- 최초·후속 게시 모두 기존 페이지 행 잠금 후 `expectedVersion`과 최신 초안 버전의 일치를 확인한다.
  같은 최신 버전을 다시 게시하면 최초 게시자·시각을 유지하고 이력을 추가하지 않는다. 새 게시에서는 저장 당시 문서에 기존 쓰기 입력·상품·룩 참조 검사를 적용한다.
- 복원은 같은 페이지에 실제 게시된 버전의 제목·원문을 기존 쓰기 규칙으로 확인하고 새 초안 버전으로 저장한다.
  대상 게시 버전이 이미 최신 초안이면 해당 초안을 반환한다. 현재 게시본은 명시적으로 새 초안을 게시할 때 갱신된다.
  복원은 쓰기이므로 [스키마 2 쓰기 게이트](#스키마-2-쓰기-게이트)가 닫혀 있으면 새 초안을 만드는 스키마 2 게시본의 복원도 400 `PAGE_DOCUMENT_105`다.
  복원으로 새로 저장한 버전의 작성자는 호출한 운영자다.
- 기대 버전 불일치 또는 행 잠금 경합은 409 `PAGE_DOCUMENT_021`이다. 최신 초안을 다시 조회한 뒤 재시도한다.
  페이지나 그 페이지의 게시 기록이 없으면 404 `PAGE_DOCUMENT_001`이다.
  400 입력 오류는 기대 버전 `PAGE_DOCUMENT_108`, 페이지 ID `PAGE_DOCUMENT_109`, 복원 대상 `PAGE_DOCUMENT_111`,
  페이지 범위 `PRODUCT_101`·`PRODUCT_102`, JSON 본문 형식 `PRODUCT_100`을 사용한다. 저장 당시 문서 검사에서는 미지원 스키마
  `PAGE_DOCUMENT_105`, 상품·룩 참조 `PAGE_DOCUMENT_106`·`107`, 이미지 자산 참조 `PAGE_DOCUMENT_112`가 나올 수 있다.
- 인증 토큰이 제공하는 작업자와 페이지 ID·성공 여부를 `PAGE_DOCUMENT_PUBLISH`·`PAGE_DOCUMENT_RESTORE` 감사에 남긴다.
  게시 이력 조회에는 쓰기 감사가 없다.

## 초안과 버전

- slug는 1~80자의 영문 소문자·숫자와 단일 하이픈 구분을 쓴다. DB에서 유일하며 생성 뒤 고정된다. 같은 slug의 재생성은 충돌로 처리한다.
- 버전마다 제목(1~100 UTF-16 단위), JSON 문서, 문서 스키마 버전, 작성자 ID와 UTC 시각을 저장한다. 첫 버전은 1이다.
- 생성과 첫 버전 INSERT, 이후 root 갱신과 새 버전 INSERT는 각각 하나의 트랜잭션이다. 같은 페이지의 편집은 행 잠금으로 직렬화한다.
  잠금 경합과 호출자가 제출한 최신 버전 번호 불일치는 버전 충돌로 처리한다. 읽고 잠근 행은 현재 값으로 새로 읽는다. 기존 버전 읽기는 저장값을 반환하며 현재 쓰기 검증으로 다시 판정하지 않는다.
- 상품과 룩 참조는 각 담당 컨텍스트에서 조회한다. 숨김은 존재 판정에 포함하고 삭제된 상품과 없는 ID는 거부한다.
  검증은 초안 저장 시점의 조회 결과에 기반한다. 변경을 만드는 게시·복원에서도 검증 시점에 같은 규칙을 적용한다. 게시 후 참조가 삭제된 경우에도 문서 원문은 보존한다.

## 문서 스키마 1

루트는 `schemaVersion: 1`과 `blocks` 배열만 허용한다. UTF-8 문서 상한은 65,536바이트, 전체 블록 60개, 깊이 4단계다.
빈 루트 배열은 유효한 비어 있는 초안이다. 각 블록의 `desktopSpan`·`mobileSpan`은 12열 그리드에서 1~12 정수다.
같은 배열 안에서 문서 순서대로 그리드에 배치한다.

| type | 추가 필드 |
|---|---|
| `group` | 비어 있지 않은 `children` 블록 배열 |
| `text` | `runs` 배열 1~32개. 각 항목은 최대 2,048 UTF-16 단위의 `text`와 `marks` 배열(`bold`, `italic`, 중복 금지)을 가진다 |
| `detail` | 스토리와 같은 현지화 제목 `title`과 본문 `body` 객체 |
| `story` | 현지화 제목 `title`과 본문 `body` 객체(각각 국문 `ko` 필수, 영문 `en` 선택) |
| `hero` | 현지화 제목 객체 `title`(국문 `ko` 필수, 영문 `en` 선택) |
| `spacer` | 높이 문자열 `size` (`sm` → `h-4`, `md` → `h-8`, `lg` → `h-12`) |
| `product` | 양수 Long의 십진 문자열 `productId` |
| `look` | 양수 Long의 십진 문자열 `lookId` |

`spacer`는 두 스키마 버전에서 최상위와 그룹 하위에 둘 수 있다. `type`, `desktopSpan`, `mobileSpan`, `size`만 받으며,
허용된 문자열과 정확히 일치하지 않는 `size`나 추가 필드는 400 `PAGE_DOCUMENT_104`다.
편집에서 `spacer`를 사용하기 전에 이를 지원하는 API, 관리자 편집기, 스토어프론트 렌더러를 배포한다.

`hero`는 두 스키마 버전의 최상위와 그룹 하위에 둘 수 있으며 블록 하나로 센다. 기존 문서의 버전을 올리지 않아도 제목을 저장할 수 있다.
제목의 각 언어는 보이는 글자가 있는 1~100 UTF-16 단위 평문이다. 번역이 없으면 `en`을 생략한다. 영문 공개 페이지에 번역이 없으면 국문 제목을 표시한다.
스키마 1에서는 `type`, `desktopSpan`, `mobileSpan`, `title`만 받는다. 필드·문자열 규칙 위반은 400 `PAGE_DOCUMENT_104`다.

`story`는 두 스키마에서 하나의 블록으로 세며 최상위와 그룹 하위에 둘 수 있다. 제목은 히어로 제목과 같은 규칙을 쓴다.
본문은 보이는 글자가 있는 1~2,048 UTF-16 단위 평문이다. 줄바꿈 LF만 제어 문자 예외로 받아 원문에 보존한다.
영문 제목과 본문은 각각 생략할 수 있으며, 생략된 곳은 공개 영문 페이지에서 국문으로 표시한다.
스키마 1에서는 `type`, `desktopSpan`, `mobileSpan`, `title`, `body`만 받는다.

`detail`은 제작 설명과 선택 클로즈업 하나를 표시하는 블록이다. 두 스키마에서 제목·본문과 그룹 규칙은 `story`와 같다.
영문 제목과 본문을 각각 생략할 수 있으며, 생략한 곳은 국문으로 표시한다.

필드 누락·추가, 중복 JSON 키, 뒤따르는 JSON 값, 범위 밖 크기와 미지원 버전을 거부한다.
제목과 텍스트에는 꺾쇠, Unicode 제어·서식 문자, 쌍이 없는 surrogate를 허용하지 않는다.
HTML, 스크립트, 사용자 URL·스타일 필드는 저장 구조에 없다. 이후 렌더러는 텍스트와 허용된 서식만 컴포넌트로 렌더링한다.

## 문서 스키마 2 (#75)

[관리형 미디어 계약](../../frontend/docs/page-builder-managed-media-contract.md)에서 승인된 이미지 블록을 담는다(2026-12-16 승인, 영상 제외).
스키마 1 원문은 일괄 변환하지 않고 그대로 읽고 저장한다. 스키마 1에서 `image` 타입은 계속 거절한다.

- 루트 `schemaVersion: 2`와 `blocks`, 크기·블록 수·깊이·칸 수 규칙은 스키마 1과 같다. 스키마 1의 블록 타입을 모두 허용한다.
- `image` 블록은 아래 두 형태만 허용한다. 그룹 안에도 둘 수 있고 전체 블록 60개에 포함한다(2026-12-16 결정).

  | 형태 | 필드 |
  |---|---|
  | 장식 이미지 | `type`, `desktopSpan`, `mobileSpan`, `assetId`, `decorative: true`. `alt` 키를 두지 않는다 |
  | 의미 있는 이미지 | 위 필드와 `decorative: false`, `alt: {"ko": "...", "en": "..."}` |

  - `assetId`는 소문자 정규 UUID 문자열이다. URL·스토리지 키·서명은 원문에 없다.
  - `decorative`는 JSON 불리언으로 반드시 명시한다. 누락·`null`·문자열·숫자는 거절한다.
  - `alt`는 `ko`·`en` 두 키만 가진 객체다. 둘 다 필수이고 다른 언어 키, 대소문자가 다른 키, 중복 키는 거절한다.
    각 값은 1~160 UTF-16 단위 문자열이며 제목·텍스트와 같은 안전 문자 규칙(꺾쇠, Unicode 제어·서식 문자, 쌍이 없는 surrogate 금지)을 따른다.
  - 원문을 다시 직렬화하지 않고 그대로 저장하므로, 앞뒤 공백을 다듬은 결과가 원문과 같아야 한다. 앞뒤 공백(전각 공백·줄 바꿈 없는 공백 포함)이 있거나
    공백만 있는 값은 거절한다. 클라이언트가 다듬어 보낸다. 값 안쪽의 공백은 그대로 둔다.
  - 보이는 글자가 하나는 있어야 한다. 결합 기호와 빈칸으로 그려지는 채움 문자(U+115F·U+1160·U+3164·U+FFA0·U+2800)만으로 된 값은 거절한다.
    값 안쪽의 U+2028·U+2029는 제목·텍스트와 같이 받는다.
  - 장식 여부 누락, `decorative: true`에 `alt`가 있음(`null`·빈 객체 포함), `decorative: false`에 `alt` 누락·빈 값·한쪽 언어 누락·161단위 이상·문자열이 아닌 값·추가 키는
    모두 400 `PAGE_DOCUMENT_104`(문서 구조)다. 별도 코드를 두지 않는다.
- 스키마 2의 `hero`에는 선택적으로 `image` 객체를 둘 수 있다. 객체는 위 이미지 블록의 `assetId`, `decorative`, 필요한 경우 `alt`만 받는다.
  같은 페이지의 이미지 자산과 버전 참조를 위 이미지 블록과 공유한다. 게시 이미지가 조회되지 않아도 제목은 표시한다.
- 스키마 2의 `story`도 같은 선택 `image` 객체를 받는다. 저장·게시·복원 시 같은 페이지 자산과 버전 참조를 확인하며, 공개 이미지 조회가 실패해도 제목과 본문을 표시한다.
- 스키마 2의 `detail`도 같은 선택 `image` 객체를 받는다. 공개 이미지 조회가 실패하면 프레임과 제작 설명을 보존한다.
- 이미지가 없는 스키마 2 문서도 유효하다. 미디어를 도입하는 저장에서만 스키마 2로 바꾸는 것은 클라이언트 책임이다.
- 저장·게시·복원 시 모든 `assetId`가 [페이지 이미지 자산](#페이지-이미지-자산)에 같은 페이지·`IMAGE` 종류로 있어야 한다.
  없거나 다른 페이지의 자산이면 400 `PAGE_DOCUMENT_112`다. 새 페이지 생성 요청에는 아직 귀속된 자산이 없으므로 이미지 블록이 있으면 112다.
  이미지가 없는 문서는 자산을 조회하지 않는다.

### 스키마 2 쓰기 게이트

product-service `page-document.schema-v2-write-enabled`(환경 변수 `PAGE_DOCUMENT_SCHEMA_V2_WRITE_ENABLED`, 기본 `false`, 비밀 아님)가 닫혀 있으면 스키마 2 문서의 생성·저장,
스키마 2 버전의 게시, 스키마 2 게시본의 복원을 400 `PAGE_DOCUMENT_105`로 거절한다. 버전 판독 직후에 검사하므로 닫힌 상태에서는
블록 구조가 틀린 스키마 2 문서도 105다. 조회 API(최신 초안·버전·이력·고객 게시 조회)는 저장된 원문을 그대로 반환한다.
이미 게시된 최신 버전의 재게시와 이미 최신 초안인 게시본의 복원은 행을 쓰지 않고 기존 기록을 돌려주는 멱등 경로라 게이트와 무관하게 200이다.
게이트가 닫혀 있는 동안에는 스키마 2 버전이 새로 생기지 않으므로 이 경로에 스키마 2가 오지 않는다.

배포를 되돌릴 때는 게이트를 닫고 스키마 2를 읽을 수 있는 릴리스를 유지한다. 이미 게시된 스키마 2는 계속 조회되며,
스키마 1 게시본을 복원해 재게시하면 공개본이 스키마 1로 돌아간다.

게이트를 열기 전에 아래를 모두 갖춘다.

1. (구현됨) `decorative: false` + 국·영문 `alt` 구현([스키마 2](#문서-스키마-2-75) 이미지 블록 두 형태)
2. (구현됨) 어드민 편집기·스토어프론트 렌더러의 스키마 2 읽기, 104·105·112 오류 안내. 게이트를 열기 전에 두 앱을 배포한다
3. (구현됨) [이미지 업로드·미리보기 API](#관리자-이미지-업로드와-미리보기-api)와 Gateway 경로, 버전별 자산 참조 기록,
   현재 게시본 참조만 허용하는 [익명 조회](#익명-게시-이미지-조회)
4. (결정됨) 익명 이미지 응답 `Cache-Control: public, max-age=300`, CDN 퍼지 연동 없음(2026-12-16). 회수는 재게시이고 공유 캐시 사본은 최대 5분 남는다
5. 운영 DDL(`product.page_document_asset`·`product.page_document_version_asset`) 적용. 테이블 없이 게이트가 열리면 이미지 저장이 500이 된다
6. 실제 버킷에서 `page-media/`·`uploads/page-media/` 익명 GET이 403인지 확인
7. EXIF 등 메타데이터 제거 여부 결정. 지금은 바이트를 그대로 익명에게 내준다
8. (구현됨) 어드민 편집기 블록 삭제(이미지 회수 수단). 회수는 이미지를 뺀 새 버전을 게시하는 것이다. 편집기는 플래그와 무관하게 최상위·그룹 하위 블록을 지우고,
   빈 그룹은 만들지 않는다([그리드 편집기](../../frontend/docs/page-builder-grid-preview-prototype.md#블록-삭제-75-fe-3)).
   게이트를 닫은 상태에서는 이미지를 지운 문서도 스키마 2라 저장이 105로 거절된다. 그때 회수는 스키마 1 게시본 복원이다

게이트는 운영 DDL 적용이 먼저라 코드 PR에서 열지 않는다. 위 조건을 갖춘 뒤 운영자가 그 환경의 배포 값에 `PAGE_DOCUMENT_SCHEMA_V2_WRITE_ENABLED=true`를 넣고
product-service를 모든 인스턴스에 다시 배포해 연다. 되돌릴 때는 `false`로 바꾸고 다시 배포한다.
배포 compose(`docker-compose-product-service.yml`)가 기본 `false`로 넘긴다(#1881). 앱은 조건을 확인하지 않으므로 값만 넣으면 DDL이 없어도 열린다. 켜기 전에 위 목록을 직접 확인한다.
어드민 `ADMIN_PAGE_IMAGE_BLOCK_ENABLED`·스토어프론트 `STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED`는 화면 플래그라 게이트와 별개다([배포 문서](../../frontend/docs/deploy.md)).

### 페이지 이미지 자산

`product.page_document_asset`가 페이지에 귀속된 확정 이미지의 원장이다. 행은 자산 UUID, 업로드 키, 페이지 ID, 종류(`IMAGE`),
검사한 MIME(JPEG·PNG·WebP만)과 크기, 비공개 객체 키, 확정한 운영자와 시각을 가진다. 행은 불변이며 갱신·삭제 코드가 없다.
참조가 남은 자산은 물리 삭제하지 않는다.

- 자산 ID는 확정할 때 서버가 새로 만들며 클라이언트가 가진 업로드 키와 다르다. 같은 업로드 키의 재확정은 유일 제약으로 같은 자산을 돌려준다.
- 게시 문서는 익명에게 자산 ID를 보여 주므로, 객체 키는 자산 ID로 추론할 수 없게 만든다. 익명 조회는 스토리지 경로가 아니라
  서버의 현재 게시본 참조 확인만 거친다.
- 저장·게시·복원은 페이지 행을 잠근 뒤 자산 소유를 확인한다. 없는 페이지는 112보다 404가 먼저다. 이후 자산 정리 작업을 넣으면
  같은 페이지 행 잠금으로 새 참조 저장과 직렬화한다.
- 행은 아래 업로드 확정 API만 쓴다. 보존·정리 정책은 후속이다.
- `product.page_document_version_asset`은 버전마다 그 버전이 참조한 자산 ID를 `(asset_id, page_id, version_number)` 기본 키로 한 번 기록한다(불변, FK 제약 없이 코멘트만).
  생성·편집·복원이 새 버전을 넣는 같은 트랜잭션에서 쓰고, 게시는 버전을 만들지 않으므로 쓰지 않는다. 같은 자산을 여러 블록이 가리켜도 한 행이며,
  스키마 1과 이미지가 없는 문서는 0행이다. 익명 조회는 원문 JSON을 다시 파싱하지 않고 이 행과 게시 이력으로 판정한다.
  기본 키 선두가 `asset_id`라 이후 정리 작업의 "아직 참조하는 버전이 있는가"도 같은 키가 덮는다.
- 익명 조회를 배포하기 전에 두 테이블의 운영 DDL을 모두 적용한다. 참조 테이블이 없으면 이미지가 있는 버전의 저장과 익명 이미지 GET이 500이다(스키마 1 저장은 참조 행을 쓰지 않아 영향이 없다).
  테이블 이전에 만든 스키마 2 버전(게이트를 연 환경만 해당)은 참조 행이 없어 게시해도 이미지가 404이므로, 다시 저장해 새 버전을 게시한다.

### 관리자 이미지 업로드와 미리보기 API

product-service가 처리한다. Gateway는 아래 세 메서드·경로 조합만 전달하고, 발급·확정 POST는 운영자별 `admin-page-image-upload` 버킷(기본 분당 60회·순간 20회)으로 센다. 미리보기 GET은 세지 않는다.

| HTTP | 요청 | 응답 | 권한 |
|---|---|---|---|
| `POST /api/v1/admin/pages/{pageId}/image-uploads` | `contentType`(JPEG·PNG·WebP), `contentLength`(1바이트~10MiB) | 201, `uploadKey`(`{UUID}.{jpg\|png\|webp}`)·`uploadUrl`·`method`·`headers`·`expiresAt` | `CATALOG_MANAGE` |
| `POST /api/v1/admin/pages/{pageId}/image-uploads/{uploadKey}/confirm` | 본문 없음 | 200, `assetId`·`contentType`·`contentLength` | `CATALOG_MANAGE` |
| `GET /api/v1/admin/pages/{pageId}/assets/{assetId}` | 자산 UUID | 200, 이미지 바이트 | `CATALOG_READ`와 `CATALOG_MANAGE` |

1. 발급 응답의 메서드·헤더로 스토리지에 직접 PUT한 뒤 같은 운영자가 같은 페이지로 확정한다. 확정 응답의 `assetId`를 이미지 블록에 넣는다.
2. 원본은 서버가 페이지·JWT 작업자로 `uploads/page-media/{pageId}/{actorId}/{업로드 키}`를 재구성한다. 다른 페이지나 다른 운영자의 업로드 키는
   없는 업로드와 같은 404 `PAGE_DOCUMENT_002`다. 확정은 HEAD 크기, strong ETag, HEAD MIME과 키 형식, 앞 12바이트 시그니처를 검사하고
   같은 ETag 조건으로 `page-media/{pageId}/{해시}.{ext}`에 `private, no-store` 사본을 만든 뒤 원장 행을 넣는다. 해시는 작업자·업로드 키·ETag에서 만들어
   재시도가 같은 객체를 쓰고 자산 ID로는 추론할 수 없다. 검사와 복사 사이에 원본이 바뀌면 409 `PAGE_DOCUMENT_022`다.
3. 같은 업로드 키의 재확정(응답 유실, 504 뒤 재시도, 동시 요청)은 스토리지를 다시 읽지 않고 같은 자산을 돌려준다.
   확정은 HEAD·range·copy를 차례로 하므로 Gateway 시간 제한을 넘길 수 있다. 그때는 같은 키로 다시 확정한다.
4. 미리보기는 해당 페이지의 원장 행만 읽는다. 형식이 틀린 ID나 다른 페이지의 자산은 404 `PAGE_DOCUMENT_003`이다.
   응답은 원장의 MIME, `Cache-Control: private, no-store`, `X-Content-Type-Options: nosniff`, `Content-Security-Policy: sandbox`를 쓴다.
   원장 크기만큼만 메모리로 읽고, 응답을 다 쓸 때까지 동시 미리보기 4건으로 제한한다. 포화는 503 `PAGE_DOCUMENT_030`과 `Retry-After: 1`이다.
   스토리지 장애와 원장은 있는데 객체가 없는 경우도 503 `030`이다. 미리보기 오류는 `Accept: image/*` 요청에도 JSON 봉투로 답한다
   (양수가 아닌 페이지 ID `PAGE_DOCUMENT_109`, 숫자가 아닌 페이지 ID `PRODUCT_198`). 성공 응답은 `Content-Length`를 준다. 어드민 화면은 Bearer 인증이 필요하므로 `<img src>`로 직접 쓰지 않고 BFF로 받아 표시한다.
5. 발급·확정 성공 응답은 `no-store`다. 서명 URL·헤더·업로드 키·객체 키를 로그와 감사에 남기지 않는다. 감사는 `PAGE_IMAGE_UPLOAD_ISSUE`·
   `PAGE_IMAGE_UPLOAD_CONFIRM`으로 작업자·페이지·성공 여부를 남긴다. 미리보기는 감사하지 않는다.
6. 400 입력 오류는 업로드 키 `PAGE_DOCUMENT_113`, 형식 `114`, 크기 `115`다. 없는 페이지는 404 `PAGE_DOCUMENT_001`, 스토리지 비활성·장애와
   strong ETag를 주지 않는 스토리지는 503 `030`이다. 형식이 틀린 업로드 키는 메서드 검증에서 거절되어 감사 줄이 남지 않는다.
7. 복사 뒤 원장 기록이 실패하고 재시도하지 않거나, 같은 키에 다른 바이트를 다시 PUT해 경합하면 원장 없는 `page-media/` 객체가 남을 수 있다.
   보존·정리 작업은 `page-media/` 목록을 원장 `object_key`와 대조해 이런 객체를 찾는다. 원본 `uploads/page-media/`는 재시도를 위해 지우지 않고 수명 규칙이 치운다.

| 접두어 | 공개 | 수명 규칙 |
|---|---|---|
| `uploads/page-media/` | 익명 금지 | 기존 `uploads/` 1일 만료 |
| `page-media/` | 익명 금지. CDN이 버킷 전체를 프록시하지 않는다 | 만료 금지. 게시 이력이 참조하는 자산을 보존한다 |

product-service는 상품 이미지와 같은 버킷을 쓰고 익명 GET은 `products/`·`displays/` 접두어에만 준다([부트스트랩 규칙](bootstrap-conventions.md)).
`page-media/`는 그 밖이므로 비공개다. 바이트를 다시 인코딩하지 않으므로 EXIF 등 메타데이터는 그대로 남고 익명 조회로도 그대로 나간다. 제거 여부는 게이트 조건 7이다.
