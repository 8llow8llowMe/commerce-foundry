# 페이지 빌더 문서 기반 (#74)

product-service의 `pagedocument`가 페이지 slug와 불변 문서 버전을 소유한다. 메인 전시(#63)는 기존 섹션을 사용한다.
페이지 문서는 관리자 초안 조회·생성·저장으로 다룬다. 게시 상태·시각, 고객 API, 게시·복원은 후속이다.
운영 피드백 후 빌더(#75)와 공개 경로·블록 추가를 함께 결정한다.

## 관리자 초안 API

Gateway는 아래 세 메서드·경로 조합을 product-service에 전달한다. 공통 어드민 JWT 체인이 운영자 역할을 확인하고, product-service가 기능 권한을 판정한다.

| HTTP | 요청 | 응답 | 권한 |
|---|---|---|---|
| `POST /api/v1/admin/pages` | `slug`, `title`, `documentJson` | 201, 생성한 버전 1. `Location`은 단건 초안 경로 | `CATALOG_MANAGE` |
| `GET /api/v1/admin/pages/{pageId}` | 양수 페이지 ID | 200, 최신 초안 버전 | `CATALOG_READ`와 `CATALOG_MANAGE` |
| `PUT /api/v1/admin/pages/{pageId}` | `expectedVersion`, `title`, `documentJson` | 200, 새 버전 | `CATALOG_MANAGE` |

- 생성·편집은 운영자별 `admin-page-draft-write` 버킷을 공유한다. 기본 분당 12회·순간 5회이며, 초과 시 429 `GATEWAY_006`과 `Retry-After`를 받는다. 조회는 세지 않는다.
- Gateway의 기본 2MB 상한은 인코딩된 요청 본문 전체에 적용된다. 초과 시 413 `GATEWAY_007`이며, product-service는 별도로 `documentJson` 원문의 65,536바이트 상한을 검증한다.
- 공통 `Response` 봉투의 `dataBody`에 문자열 `pageId`·`authoredBy`, 고정 `slug`, `version`, `title`, `schemaVersion`, `documentJson`, UTC `createdAt`을 담는다. 성공 응답은 `no-store`다.
- `documentJson`은 JSON 문서가 들어 있는 문자열이다. 원문을 그대로 검증해 UTF-8 바이트 수와 중복 키를 판정한다. `expectedVersion`은 직전 조회나 저장 응답의 양의 정수 `version`이다.
- Gateway 본문 상한 검사 이후 익명은 401이며, 고객 토큰은 403이다. 형식에 맞는 요청에서 기능 권한이 없는 운영자도 403이다. 인증 후에는 MVC 바인딩 오류가 메서드 인가보다 먼저 400으로 반환될 수 있다. 미게시 문서의 조회·생성·저장은 이 권한을 가진 관리자와 소유자에게만 허용한다. 저장 작성자는 인증 토큰에서 가져온다.
- 없는 페이지는 404 `PAGE_DOCUMENT_001`, 중복 slug는 409 `PAGE_DOCUMENT_020`, 버전 불일치와 잠금 경합은 409 `PAGE_DOCUMENT_021`이다. 충돌 시 최신 초안을 다시 조회한다.
- 400 입력 오류는 `PAGE_DOCUMENT_101`~`110` 또는 형식 오류의 상품 서비스 공통 봉투 코드로 반환한다. 감사는 생성·저장 행위, 작업자와 페이지 ID, 결과를 기록한다.

## 초안과 버전

- slug는 1~80자의 영문 소문자·숫자와 단일 하이픈 구분을 쓴다. DB에서 유일하며 생성 뒤 고정된다. 같은 slug의 재생성은 충돌로 처리한다.
- 버전마다 제목(1~100 UTF-16 단위), JSON 문서, 문서 스키마 버전, 작성자 ID와 UTC 시각을 저장한다. 첫 버전은 1이다.
- 생성과 첫 버전 INSERT, 이후 root 갱신과 새 버전 INSERT는 각각 하나의 트랜잭션이다. 같은 페이지의 편집은 행 잠금으로 직렬화한다.
  잠금 경합과 호출자가 제출한 최신 버전 번호 불일치는 버전 충돌로 처리한다. 읽고 잠근 행은 현재 값으로 새로 읽는다. 기존 버전 읽기는 저장값을 반환하며 현재 쓰기 검증으로 다시 판정하지 않는다.
- 상품과 룩 참조는 각 담당 컨텍스트에서 조회한다. 숨김은 존재 판정에 포함하고 삭제된 상품과 없는 ID는 거부한다.
  검증은 초안 저장 시점의 조회 결과에 기반한다. 이후 삭제에 대한 공개 동작과 게시 직전 재검증은 게시 단계에서 결정한다.

## 문서 스키마 1

루트는 `schemaVersion: 1`과 `blocks` 배열만 허용한다. UTF-8 문서 상한은 65,536바이트, 전체 블록 60개, 깊이 4단계다.
빈 루트 배열은 유효한 비어 있는 초안이다. 각 블록의 `desktopSpan`·`mobileSpan`은 12열 그리드에서 1~12 정수다.
같은 배열 안에서 문서 순서대로 그리드에 배치한다.

| type | 추가 필드 |
|---|---|
| `group` | 비어 있지 않은 `children` 블록 배열 |
| `text` | `runs` 배열 1~32개. 각 항목은 최대 2,048 UTF-16 단위의 `text`와 `marks` 배열(`bold`, `italic`, 중복 금지)을 가진다 |
| `product` | 양수 Long의 십진 문자열 `productId` |
| `look` | 양수 Long의 십진 문자열 `lookId` |

필드 누락·추가, 중복 JSON 키, 뒤따르는 JSON 값, 범위 밖 크기와 미지원 버전을 거부한다.
제목과 텍스트에는 꺾쇠, Unicode 제어·서식 문자, 쌍이 없는 surrogate를 허용하지 않는다.
HTML, 스크립트, 사용자 URL·스타일 필드는 저장 구조에 없다. 이후 렌더러는 텍스트와 허용된 서식만 컴포넌트로 렌더링한다.
