# Backend API Design Guide

저장된 결제 반영 결과 internal 계약(#14 · #308 C1a): [order-payment-result-guide.md](order-payment-result-guide.md).

주문 생성(#13 C3): `POST /api/v1/orders`는 CUSTOMER 전용이며 UUID `Idempotency-Key`가 필수다(누락 `ORDER_199`, 형식 오류 `ORDER_198`). 새 주문은 201, 동일 회원·키·정규화 본문 재생은 200이다. 본문은 items·shippingAddress·선택적 expectedTotalAmount이며 서버가 공유 주문서 계산으로 금액을 정한다. 배송지는 city·stateProvince를 포함하고 해외 city는 필수다. 응답은 주문·상품·맞춤 입력·배송지·배송비 스냅숏과 문자열 ID, `PENDING_PAYMENT`, 선점 만료와 같은 paymentDueAt을 포함한다. 동일 키 다른 본문은 `ORDER_019`, 유효한 처리 lease는 `ORDER_018`이다. 완료 재생은 원격 재계산 없이 소유 주문을 읽는다. FE는 재시도 동안 키와 본문을 유지한다. 장바구니 자동 비우기·결제 API·만료 스케줄러는 후속 범위다. 회원이 선점 TTL 창 안에 만든 다른 주문 생성 시도가 상한(기본 5) 이상이면 409 `ORDER_022`다(이 시도의 기록은 빼고 세므로 창 안의 같은 키 재시도는 막히지 않는다, 완료 재생은 세지 않는다, #231). 409 `ORDER_022` 뒤에는 새 키로 다시 누른다. FE 계약 검토자는 `seonghoho`다.

## 1. 경로 체계

| 구분 | 접두어 | 사용자 | 게이트웨이 | 진입 패키지 |
|------|--------|--------|-----------|-------------|
| 고객(스토어프론트) | `/api/v1/**` | 비로그인 · `CUSTOMER` | 라우팅 | `adapter/in/web` |
| 어드민 콘솔 | `/api/v1/admin/**` | `ADMIN` | 라우팅 + **ADMIN 역할 확인** | `adapter/in/admin` |
| 서비스 간 | `/internal/v1/**` | 다른 서비스 (서비스 토큰 · 허용 호출자, `security-guide.md` §9) | **라우팅하지 않는다** | `adapter/in/internal` |
| 외부 콜백 | `/api/v1/payments/webhooks/**` 등 | PG·택배사 | 라우팅 (JWT 없음) | `adapter/in/webhook` |
| 운영(개발용) | `/health/{service-id}`, `/docs/{service-id}/v3/api-docs/{customer\|admin}`, `/swagger-ui.html` | 개발자 | 정해진 경로만 서비스로 라우팅(`/actuator/health` · `/v3/api-docs/{group}` 으로 고정), Swagger UI 는 게이트웨이가 낸다 · **local·dev 만** (`gateway.dev-routes.enabled`) | — (서비스 actuator · springdoc) |

### 1-1. RESTful 원칙

- 컬렉션은 복수형 kebab-case: `products`, `categories`, `carts`, `orders`, `payments`, `deliveries`, `shipping-addresses`
- 상위 → 하위 리소스 순으로 깊이를 표현한다.
  - `GET /api/v1/products/{productId}/skus` (상품의 옵션 조합)
  - `GET /api/v1/members/me/shipping-addresses`
  - `POST /api/v1/orders/{orderId}/cancellation` (주문 취소 요청 — 동사 대신 명사 리소스)
  - `PATCH /api/v1/admin/orders/{orderId}/status`
- 컬렉션에 대한 계산·요약은 컬렉션 바로 아래 리터럴로 둔다: `POST /api/v1/orders/quotes` (주문서 금액 미리 계산).
  계산 리터럴을 자주 부르는 화면이면 게이트웨이 요청 제한에서 그 리터럴을 쓰기 정책보다 앞에 따로 둔다 — 미리보기는 `order-quote`, 생성은 `order-write` (`security-guide.md` §7-3).

### 1-2. 서비스별 경로 소유

| 서비스 | 고객 | 어드민 |
|--------|------|--------|
| auth-service | `/api/v1/auth/**`, `/api/v1/members/**` | `/api/v1/admin/members/**`, `/api/v1/admin/audit-logs/**`, `/api/v1/admin/admins/**`, `/api/v1/admin/me/**` |
| product-service | `/api/v1/categories/**`, `/api/v1/products/**`, `/api/v1/displays/**`, `/api/v1/looks/**`, `/api/v1/pages/{slug}`, `/api/v1/pages/{slug}/assets/{assetId}`(#75, GET) | `/api/v1/admin/categories/**`, `/api/v1/admin/products/**`, `/api/v1/admin/stocks/**`, `/api/v1/admin/displays/**`, `/api/v1/admin/size-chart-templates/**`, `/api/v1/admin/size-chart-drafts/**`, `/api/v1/admin/looks/**`, `/api/v1/admin/skus/**`, `/api/v1/admin/product-drafts/**`, `/api/v1/admin/pages`, `/api/v1/admin/pages/{pageId}`, `/api/v1/admin/pages/{pageId}/versions`, `/api/v1/admin/pages/{pageId}/versions/{version}`, `/api/v1/admin/pages/{pageId}/publication`, `/api/v1/admin/pages/{pageId}/publications`, `/api/v1/admin/pages/{pageId}/publications/{version}/restoration`, `/api/v1/admin/pages/{pageId}/image-uploads`(#75, POST), `/api/v1/admin/pages/{pageId}/image-uploads/{uploadKey}/confirm`(#75, POST), `/api/v1/admin/pages/{pageId}/assets/{assetId}`(#75, GET) |
| order-service | `/api/v1/carts/**`, `/api/v1/orders/**` | `/api/v1/admin/orders/**`, `/api/v1/admin/claims/**` |
| payment-service | `/api/v1/payments/**` | `/api/v1/admin/payments/**`, `/api/v1/admin/settlements/**` |
| delivery-service | `/api/v1/deliveries/**`, `/api/v1/shipping-fees/**` | `/api/v1/admin/deliveries/**`, `/api/v1/admin/shipping-policies/**` |
| operations-service | `/api/v1/store/**`, `/api/v1/analytics/events` | `/api/v1/admin/store/**`, `/api/v1/admin/jobs/**`, `/api/v1/admin/notifications/**`, `/api/v1/admin/onboarding/**`, `/api/v1/admin/campaigns/**`, `/api/v1/admin/analytics/**`, `/api/v1/admin/settlement-reconcile-jobs/**`, `/api/v1/admin/reports/**`(#220), `/api/v1/admin/assistant/questions`(#224, POST), `/api/v1/admin/assistant/questions/{questionId}`(#224, GET), `/api/v1/admin/assistant/sales-inquiries`(#224, POST), `/api/v1/admin/assistant/sales-inquiries/{inquiryId}`(#224, GET), `/api/v1/admin/assistant/findings`(#224 P3-1, GET), `/api/v1/admin/assistant/finding-explanations`(#224, POST), `/api/v1/admin/assistant/finding-explanations/{explanationId}`(#224, GET) |
| support-service | `/api/v1/support/**`, `/ws/v1/support/**` | `/api/v1/admin/support/**` |

스토어 테마의 `/api/v1/store/theme`와 `/api/v1/admin/store/theme/**`는
operations-service의 기존 스토어 라우트를 사용한다. 계약은 [스토어 테마 (#72)](store-theme-guide.md)를 따른다.

고객 게시 문서의 Gateway 경로는 `GET /api/v1/pages/{slug}`, 게시 문서가 참조하는 이미지는 `GET /api/v1/pages/{slug}/assets/{assetId}`(#75, 익명 · 세지 않음)다. 관리자 경로는 `POST /api/v1/admin/pages`, `GET`·`PUT /api/v1/admin/pages/{pageId}`,
`GET /api/v1/admin/pages/{pageId}/versions`, `GET /api/v1/admin/pages/{pageId}/versions/{version}`,
`POST /api/v1/admin/pages/{pageId}/publication`, `GET /api/v1/admin/pages/{pageId}/publications`,
`POST /api/v1/admin/pages/{pageId}/publications/{version}/restoration`이다.
페이지 이미지는 `POST /api/v1/admin/pages/{pageId}/image-uploads`(발급), `POST /api/v1/admin/pages/{pageId}/image-uploads/{uploadKey}/confirm`(확정),
`GET /api/v1/admin/pages/{pageId}/assets/{assetId}`(비공개 미리보기)만 연다(#75). 발급·확정은 초안 쓰기와 다른 `admin-page-image-upload` 버킷으로 센다(`security-guide.md` §7-3).
응답과 권한은 [페이지 문서 계약 (#74)](page-document-guide.md)을 따른다.

방문 수집(상품 조회 · 페이지 조회 · 체류 시간 · 유입 경로)과 어드민 집계(상품 순위 · 방문 요약 · 유입 경로 · UTM) 소비 계약은 [방문 분석](visit-analytics.md)을 따른다 (#226 · #227).

어드민 운영 비서의 순매출 질문은 [운영 비서 순매출 질문](operations-assistant.md)의 컬렉션 POST로 접수하고 단건 GET으로 읽는다 (#224).
문장으로 묻는 매출 문의는 `sales-inquiries` 컬렉션 POST로 접수하고 단건 GET으로 읽는다 — 요청 · 응답 · 오류는 같은 문서의 [매출 문장 문의](operations-assistant.md#매출-문장-문의)가 정본이다 (#224).
탐지 결과(업무 할 일) 목록은 정확한 컬렉션 경로의 GET 하나다(#224 P3-1, §7-6). 그 결과의 설명은 `finding-explanations` 컬렉션 POST로 접수하고 단건 GET으로 읽는다 —
정본은 같은 문서의 [탐지 결과 설명](operations-assistant.md#탐지-결과-설명)이다 (#224). 게이트웨이는 이 일곱 메서드 지정 경로만 연다 — `/api/v1/admin/assistant/**` 접두어는 열지 않는다.

게이트웨이 라우트는 이 표를 그대로 옮긴다. 새 경로 접두어를 만들면 이 표와 게이트웨이를 함께 고친다.
상품 사이즈표(#216)의 고객 · 어드민 조회는 새 접두어가 아니다 — `GET /api/v1/products/{productId}/size-chart`,
`GET|PUT /api/v1/admin/products/{productId}/size-chart` 는 기존 `products/**` 다. 템플릿 컬렉션만 `/api/v1/admin/size-chart-templates/**` 다.
AI 사이즈표 초안(#217)의 상품별 생성은 기존 `products/**` 이고, 초안 목록·상세·새로고침·적용은 새 `/api/v1/admin/size-chart-drafts/**` 다.
SKU 원가 이력(#361)은 SKU 하위 리소스라 `/api/v1/admin/skus/**` 를 새로 둔다(§2-12).
AI 상품 초안(#359)은 상품이 아직 없는 자원이라 `/api/v1/admin/product-drafts/**` 를 새로 둔다(§2-14).
고객 상담(#470)은 `support-service` 의 `/api/v1/support/**` · `/api/v1/admin/support/**` 다. 비회원 상담을 받으므로 고객 경로는 게이트웨이에서 무토큰도 통과하고 인가는 서비스가 정한다.
WebSocket 경로 `/ws/v1/support/**` 는 이 표의 REST 경로가 아니다 — 게이트웨이 WS 프록시와 함께 #470-C 에서 더한다.

- **관리자 로그인은 `POST /api/v1/auth/admin/login` 이다(고객 열의 `/api/v1/auth/**`, #6).** **이슈 #6 원문의 `/api/v1/admin/auth/login` 과 다르다** — `/api/v1/admin/**` 아래에 두지 않는다 —
  그 경로는 게이트웨이 · 서비스 URL 규칙이 둘 다 ADMIN 토큰을 요구해 토큰을 받으러 오는 익명 요청이 닿지 못한다. 진입 패키지도 `adapter/in/web` 이고
  `@PreAuthorize("permitAll()")` 다. 어드민 콘솔 화면의 API 는 로그인 하나만 빼고 모두 `/api/v1/admin/**` 이다.
  Swagger 는 경로가 아니라 쓰는 화면으로 묶어 `/api/v1/auth/admin/**` 을 어드민 그룹에 넣고 고객 그룹에서 뺀다(`AuthServiceSwaggerConfig`).

### 1-3. 서비스 간 벌크 조회 (`/internal/v1/**`)

여러 건을 한 번에 읽는 internal API(예: `GET /internal/v1/skus?ids=1,2,3`)는 아래를 지킨다. 호출하는 쪽이 루프에서 단건 API 를 부르지 않게 하려는 것이다 (`coding-conventions.md` §9-6).

| 규칙 | 내용 |
|------|------|
| 파라미터 | `ids` 하나. `ids=1,2,3` · `ids=1&ids=2` 모두 받는다. 컨트롤러 시그니처는 `@RequestParam @NotEmpty @Size(max = 100) List<@NotNull @Positive Long> ids` |
| 상한 | **100개** — 중복을 포함한 원문 개수로 센다. 넘으면 400 |
| 빈 목록 | `ids=` 는 400 이다. 호출하는 쪽은 조회할 것이 없으면 부르지 않는다 |
| 원소 | 0 · 음수 · 빈 원소(`1,,2`)는 400, 숫자가 아니면 400 (`{DOMAIN}_198`), 파라미터가 없으면 400 (`{DOMAIN}_199`) |
| 중복 | 첫 등장 순서로 한 번만 조회한다 |
| 없는 아이디 | **응답에서 뺀다** — 404 로 전체를 실패시키지 않는다. 누락을 보고 거절할지는 호출한 쪽이 정한다 |
| 순서 | 응답은 요청 순서(중복 제거 후)다. 호출한 쪽이 다시 맞추지 않아도 된다 |
| 쿼리 | 받은 아이디로 `in` 절 벌크 조회만 한다. 첫 조회가 0건이면 이어지는 조회를 보내지 않는다 |

- 검증은 Spring MVC 의 메서드 검증이 한다. 컨트롤러 클래스에 `@Validated` 를 달지 않는다 (`coding-conventions.md` §8-2).
- 서비스 토큰 인증을 통과한 요청에서는 메서드 검증이 `@PreAuthorize`(허용 호출자)보다 먼저 돈다 — 허용되지 않은 호출자도 형식이 틀리면 400 이다.
  인증 전 단계(internal 체인 — `security-guide.md` §9)에서는 401 `SECURITY_007` 이 먼저다.
- 응답 항목에 칸을 **더하는 것**은 하위 호환이다 — 호출하는 쪽 Feign DTO 는 자기가 읽는 칸만 선언하고 모르는 칸은 무시한다.
  이름 · 타입 변경과 삭제는 호출하는 쪽과 같은 PR 로 바꾼다. 값이 없을 수 있는 칸은 키를 빼지 않고 `null` 로 낸다
  (예: SKU `maxQuantityPerOrder` — `order-flow-guide.md` §2-1, `weightGrams` · `hsCode` — §2-2).
  `customOrderFields` 는 맞춤 제작 항목 정의(`fieldKey` · `inputType` · `required` · `min` · `max` · `step`)다. 맞춤 제작이 아니면 빈 배열이고,
  그 페이지의 맞춤 제작 상품 아이디로 in 절 한 번만 읽는다 (`order-flow-guide.md` §2-3, #97).
- 처음 만든 곳: product-service `SkuInternalController` (#8). 코드 표는 `ProductValidationMessage` (`PRODUCT_103` 빈 목록 · `PRODUCT_104` 100개 초과 · `PRODUCT_105` 양수 아님).
- 회원 표시 이름: auth-service `GET /internal/v1/member-display-names?ids=` (#322). 허용 호출자는 delivery-service.
  항목은 `{memberId, displayName}` 이고 `displayName` 은 마스킹된 이름만이다(원문 이름은 없다). 회원이 있으나 이름이 없으면 `displayName` 은 null, 없는 아이디는 빠진다.
  검증 코드는 `AUTH_137`(빈 목록) · `AUTH_138`(100개 초과) · `AUTH_139`(양수 아님). 배송비 정책 이력은 이 조회로 페이지당 한 번 이름을 붙이고, 실패하면 503 `DELIVERY_013` 이다.
- 운영자 온보딩 사실(단건): delivery-service `GET /internal/v1/onboarding-facts/shipping-policy?memberId=` (#357). 허용 호출자는 operations-service.
  운영자 한 명의 사실이라 `ids` 벌크가 아니다. `memberId` 는 양수(`DELIVERY_139`), 숫자가 아니면 `DELIVERY_198`, 없으면 `DELIVERY_199` 다. 계약은 아래 "운영자 온보딩 계약 (#357)".
- 운영자 온보딩 상품 사실(단건): product-service `GET /internal/v1/onboarding-facts/product-registration?memberId=` (#402). 허용 호출자는 operations-service.
  운영자 한 명의 사실이라 `ids` 벌크가 아니다. `memberId` 는 양수(`PRODUCT_039`), 숫자가 아니면 `PRODUCT_198`, 없으면 `PRODUCT_199` 다. 계약은 아래 "운영자 온보딩 계약 (#357)".
- 결제용 주문 요약(단건): order-service `GET /internal/v1/orders/{orderId}/payment-summary?memberId=` (#14). 허용 호출자는 payment-service.
  `orderId` · `memberId` 는 양수(`ORDER_141` · `ORDER_142`), 숫자가 아니면 `ORDER_198`, `memberId` 가 없으면 `ORDER_199` 다. 계약은 `order-flow-guide.md` §2-5.
- 회원 범위 주문 · 클레임 상태 관측(단건): order-service `GET /internal/v1/members/{memberId}/order-observation` (#884 BE-2). 허용 호출자는 auth-service 하나다
  (호출 연결은 BE-3a — auth `MemberOrderObservationClient` · 서킷 `order-service`, 고객 탈퇴 미리보기와 실행 §2-4). 회원 한 명의 사실이라 `ids` 벌크가 아니다. 상태별 건수만 내고 탈퇴 허가 · 거절을 판정하지 않는다. 계약은 §1-5e.
- 결제 조회(단건): payment-service `GET /internal/v1/payments/{paymentId}` (#308 PR-A2). 허용 호출자는 order-service — `payment-approved` 이벤트의 진위 재조회이고,
  부분 취소 접수 · 환불 미리보기(#684 PR-4a · PR-4b — 요청마다 한 번, 트랜잭션 밖)가 결제수단의 부분 취소 가능 여부를 읽는 곳이다. 고객 주문 상세는 부르지 않는다.
  회원을 거르지 않는다.
  응답은 `{paymentId, orderId, memberId, status(metadata), amount(§2-3), method(metadata) | null, approvedAt | null, partialCancelable(boolean) | null}` 이고
  (`partialCancelable` 은 #684 PR-3b — 모르면 키를 빼지 않고 null, 받는 쪽은 null 을 불가로 본다) 결제키 · 멱등 키 · 주문명 · PG 원문은 없다.
  없으면 404 `PAYMENT_001`, `paymentId` 가 양수가 아니면 `PAYMENT_115`, 숫자가 아니면 `PAYMENT_198`. 계약은 `payment-guide.md` §6.
- 결제 후 취소 무환불 판정(단건 명령): payment-service `POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/void` (#691 PR 1b). 허용 호출자는 order-service —
  어드민이 환불 실패 클레임을 거절하기 전에 부른다. 본문 `{orderId, amount, currency}`(접수 때 저장한 주문 · 환불액, `orderId` 는 결제의 주문과 대조),
  멱등 키 헤더 없음(경로 claimId 가 키). 판정은 200 데이터 `{paymentId, claimId, outcome, reason, paymentStatus(metadata), retainedAmount(§2-3), sealed}` 이고
  `outcome` 은 `NO_REFUND_CONFIRMED` · `REFUNDED` · `UNCONFIRMED` 다(`sealed` 는 영구 거부 행 존재 여부로 outcome 과 따로다).
  404 `PAYMENT_001`, 409 `PAYMENT_019` · `017` · `012`, 400 `PAYMENT_101` · `102` · `110` · `111` · `115` · `123` · `198`.
  계약 · 판정 표는 `payment-guide.md` §8-1.
- 외부 확인 환불 기록(단건 명령): payment-service `POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/external-refund` (#693 PR B). 허용 호출자는 order-service —
  어드민이 환불 실패 클레임을 수동 환불 확정하기 전에 부른다(order `ClaimRefundConfirmationPaymentProcessor` 가 자격 확인 tx1 뒤 동작 1회당 1회, #693 PR-2 —
  §2-16 "어드민 클레임"의 수동 환불 확정). 본문 `{orderId, amount, currency, channel(PG | OFF_PG)}` —
  운영자 · 사유 · 시각 · 거래키는 받지 않는다. 멱등 키 헤더 없음(경로 claimId 가 키, 기록된 claimId 는 PG 재조회 없이 같은 답).
  판정은 200 데이터 `{paymentId, claimId, outcome, reason, channel | null, paymentStatus(metadata), refundedAmount(§2-3), retainedAmount(§2-3)}` 이고
  `outcome` 은 `RECORDED` · `ALREADY_REFUNDED` · `UNCONFIRMED` 다. 응답 `channel` 이 원장 정본이다 — 이미 기록된 claimId 면 요청과 다를 수 있어
  호출자는 응답 값으로 확정하고 다르면 경고한다. 404 `PAYMENT_001`, 409 `PAYMENT_019` · `017` · `012`,
  400 `PAYMENT_100`(알 수 없는 통화 · 범위 밖 금액) · `101` · `102` · `110` · `111` · `115` · `123` · `124`(channel) · `198`. 계약 · 판정 표는 `payment-guide.md` §8 "외부 확인 환불 기록 명령".
- 수동 무환불 봉인(단건 명령): payment-service `POST /internal/v1/payments/{paymentId}/cancellations/{claimId}/manual-no-refund` (#1071 · #795). 허용 호출자는
  order-service — 대표의 '환불 없음' 수동 확정(§2-16 "어드민 클레임", #795 PR-B)이 자격 확인 tx1 뒤 동작 1회당 1회 부른다(order `ClaimManualNoRefundProcessor` 하나뿐).
  본문 `{orderId, amount, currency, actorId, source(PG_CONSOLE), memo}` — `actorId` 는 order 가 인증 · 인가한 JWT 관리자, `memo` 는 다듬지 않은 원문(최대 200자, 제어 ·
  서식 문자 없음). 멱등 키 헤더 없음(경로 claimId 가 키, 재호출은 최초 행위자 · 출처 · 메모와 같을 때만 같은 확정, 다르면 409 `PAYMENT_019`). 판정은 void 와 같은
  200 봉투이고 수동 확정은 `NO_REFUND_CONFIRMED` · `sealed=true` · 이유 `MANUAL_CONFIRMATION` 이다. 계약 · 분류 표는 `manual-no-refund-seal.md`.
- 수동 환불 대사 후보 조회 (#910): payment-service `GET /internal/v1/manual-refund-reconciliations/candidates`는 `SERVICE_order-service`만 허용한다(`@Hidden`, `Cache-Control: no-store`).
  `afterClaimId`는 기본 0, `size`는 기본 100(1~100)이다. 첫 요청에서 `upperClaimId`를 생략하면 조회 가능한 가장 큰 claimId를 상한으로 고정한다(빈 원장은 0).
  양수 `afterClaimId`에는 상한이 필수이며 하한은 상한 이하여야 한다. 공통 봉투 데이터는
  `{upperClaimId, items:[{claimId,paymentId,status}], nextAfterClaimId}`다. ID와 커서는 십진 문자열이며 상태는 `EXTERNAL_PG_REFUNDED` 또는 `OFF_PG_REFUNDED` 문자열이다.
  후속 페이지는 응답 상한과 다음 커서를 그대로 보낸다. `nextAfterClaimId=null`이면 해당 순회가 끝난다. 다음 순회는 다시 상한 없이 처음부터 조회한다.
  무토큰·사용자 토큰은 401, 유효한 조회 인자를 보낸 다른 서비스는 403, 잘못된 인자는 400, 원천 조회 실패는 503 `PAYMENT_021`이다. 상세 기준은 `payment-guide.md` §8을 따른다.
- 정상 승인 집계: payment-service `GET /internal/v1/payments/approval-summary?from=&to=` (#550). 허용 호출자는 operations-service다.
  필수 UTC `[from, to)`, 양의 기간 · 최대 31일이며 `Cache-Control: no-store`다. `{from, to, groups:[{method(metadata), approvalCount,
  grossApprovedAmount:{amount, currency}}]}`를 기존 봉투로 반환한다. 그룹은 통화 · 수단 코드순, 빈 범위는 빈 배열이다.
  결제/주문/회원 식별자 · 결제키 없이 정상 승인 원금만 집계하며 취소 뒤에도 승인액을 유지한다. 누락 · 형식 `PAYMENT_118~121`, 기간 `122`는 400,
  합계 overflow는 500 `PAYMENT_020`으로 전체 실패다. 상세 조건과 성능 한계는 `payment-guide.md` "리포트용 정상 승인 집계 internal"을 따른다. FE 직접 영향은 없다.
- PG 정산 수집 · 대사(단건 명령): payment-service `POST /internal/v1/settlements/reconcile` 본문 `{soldDate}` (#219 PR1). 허용 호출자는 operations-service 하나다
  (정기 작업 연결은 PR2). 기능 플래그 `payment.settlement.enabled` 기본 OFF면 409 `SETTLEMENT_001`, 같은 매출일의 다른 실행이 진행 중이면 409 `002`(PG 호출 전),
  PG 수집 실패 503 `003`, 저장 · 대사 시간 초과 503 `004`, 매출일 누락 400 `101` · 오늘(KST) 포함 이후 · 90일 초과 `102` · 형식 오류 `PAYMENT_100`.
  같은 매출일을 다시 불러도 결과가 같다(멱등, 멱등 키 헤더 없음 — 매출일이 키). **409 는 "끝났다"가 아니라 "다른 실행이 진행 중이거나 넘겨받았다"** 이므로 호출자는 성공으로 보지 않는다.
  `Cache-Control: no-store`, 응답 `{soldDate, itemCount, pgAmountTotal(§2-3, 음수 가능), mismatchCount, newMismatchCount, autoClearedCount, graceDeferredCount,
  approvalUncollectedCount, netZeroSkippedCount, staleDeletedCount, status(metadata)}` 에 결제키 · 식별자는 없다. 호출자 read timeout 은 서버 최악 처리 시간(약 13분)
  이상 · 리스(15분) 이하로 둔다(산식은 `payment-guide.md` §10). 규칙은 `payment-guide.md` §10. FE 직접 영향은 없다.
- 결제별 PG 수수료(벌크): payment-service `GET /internal/v1/settlements/payment-fees?ids=` (#362 PR-A). 허용 호출자는 operations-service 하나다(공헌이익 리포트 #362 C2).
  키는 결제 아이디(payment.id)이고 위 표 규칙 그대로다(원문 100개 · 중복은 첫 등장 순서로 한 번 · **없는 아이디는 뺀다** · 요청 순서). `Cache-Control: no-store`.
  검증 코드 `SETTLEMENT_118`(빈 목록) · `119`(100개 초과) · `120`(양수 아님 · 빈 원소) · `PAYMENT_198`(숫자 아님) · `PAYMENT_199`(파라미터 없음).
  응답 `{settlementEnabled, items:[{paymentId(문자열), feeStatus(metadata — CONFIRMED · PROVISIONAL · UNAVAILABLE), feeAmount(§2-3, 음수 가능) | null}]}` —
  정산 기능 플래그 `payment.settlement.enabled` 가 꺼져 있으면 정산 표를 읽지 않고 `settlementEnabled=false` · 빈 `items` 다(수수료 0 이 아니라 모름).
  있는 결제는 정산 거래가 없어도 `UNAVAILABLE` · `feeAmount=null` 로 한 항목이다. 결제키 · PG 주문번호 · 거래키 · 회원 정보 · 정산 금액 원문은 없다.
  순수수료 · 확정 판정 표는 `payment-guide.md` §10 "결제별 수수료 조회". FE 직접 영향은 없다.
- 주문 매출 집계: order-service `GET /internal/v1/orders/sales-summary?from=&to=` (#220). 허용 호출자는 operations-service다.
  결제 승인 시각 UTC `[from, to)`, 양의 기간 · 최대 31일(정확히 31일 허용), `Cache-Control: no-store`다. `{from, to, definitionVersion("v1"),
  groups:[{shippingScope, paidOrderCount, itemsAmount · shippingFeeAmount · grossAmount · refundedAmount · netAmount:{amount, currency},
  cancellationOrderCount, returnOrderCount}], products:[{productId(문자열), productName, quantity, lineAmount:{amount, currency}, orderCount}], productsTruncated}`.
  그룹은 통화 · 배송 범위 코드순, 상품은 통화 코드순으로 잇고 통화마다 줄 금액 내림차순 · 상품 아이디순 최대 1000행이며 빈 범위는 빈 배열이다. 주문 · 회원 식별자는 없다.
  누락 `ORDER_199` · 형식 `ORDER_198` · 기간 `ORDER_058`은 400, 합칠 수 없는 기록(합계 overflow · 환불 통화 불일치 · 그룹 환불액 > gross · 결제 그룹 없는 클레임 묶음 ·
  상품명 조회 누락)은 500 `ORDER_060`, DB · 트랜잭션 실패는 503 `ORDER_059`다.
  정의는 `order-flow-guide.md` §2-6 "리포트용 주문 매출 집계 internal"을 따른다. FE 직접 영향은 없다.
- 공헌이익 주문 원천: order-service `GET /internal/v1/orders/sales-lines` (#362 B). 승인 코호트·주문 라인·확정 환불 원자료와 재입고 근거 상태를 operations-service에 제공한다. [주문 소유 원천의 상세 계약](contribution-margin.md#주문-소유-원천-조회-362-b).
- 상품 대표 카테고리(벌크): product-service `GET /internal/v1/products/categories?ids=` (#220 PR2). 허용 호출자는 operations-service다(리포트의 카테고리 묶음).
  위 표 규칙 그대로이고 `Cache-Control: no-store`, 검증 코드는 SKU 벌크와 같은 `PRODUCT_103` · `104` · `105` · `198` · `199`다.
  항목은 `{productId, categoryId, categoryName, rootCategoryId, rootCategoryName}`(아이디는 문자열)이고 대표 카테고리는 `product.category_id`다(진열 카테고리 아님).
  최상위는 `parent_id`를 따라 올라간 맨 위이고 대표가 최상위면 자기 자신이다. **숨김 · 삭제 상품과 숨긴 카테고리도 돌려준다** — 리포트는 지난 판매 상품도 묶는다.
  쿼리는 상품 in 절 1번 + 카테고리 in 절 층마다 1번(깊이 상한 `CategoryTree.MAX_DEPTH`=3, 이미 물은 조상은 다시 묻지 않는다)이고 상품이 0건이면 카테고리를 묻지 않는다.
  카테고리 행 없음 · 상위 행 없음 · 순환 · 깊이 초과(쓰기 쪽이 막는 데이터 이상)인 상품은 500 대신 **응답에서 빼고** 경고 로그를 남긴다 —
  상품 하나로 리포트 전체를 멈추지 않고, 틀린 최상위를 조용히 집계하지도 않는다. 호출하는 쪽은 응답에 없는 상품을 "미분류"로 묶는다. FE 직접 영향은 없다.
- 시점 원가(벌크): product-service `POST /internal/v1/sku-costs/query` (#361 PR-B). 허용 호출자는 operations-service(공헌이익 집계 #362).
  조회 키가 `ids` 가 아니라 (SKU, 시각) 쌍 목록이라 본문으로 받는 **읽기 전용 POST** 다 — 위 표의 상한(원문 100개) · 중복(첫 등장 순서로 합침) · 없는 아이디(뺌) ·
  순서(요청 순서) · in 절 벌크 규칙은 그대로 따른다. 계약은 §2-12 "서비스 간 시점 원가 조회".
- AI 상품 초안 생성 등록 · 결과(단건 명령 · 단건 조회): operations-service `POST /internal/v1/product-draft-generation-jobs` ·
  `GET /internal/v1/product-draft-generation-jobs/{jobId}/result` (#359 PR-2b-2). 허용 호출자는 product-service 하나다(호출 연결은 PR-3).
  (draftId, generationNo 1~3) 영수증으로 재생하고 hash · 요청자 · 만료가 다르면 409 `PRODUCT_DRAFT_GENERATION_002`. 계약 · 코드 표는 §7-3 "등록 · 결과 조회 internal".
- 상품 본문의 외부 이미지 출처(단건): product-service `GET /internal/v1/products/{productId}/detail-image-sources` (#678). 허용 호출자는 operations-service 하나이고 상세 이미지 취득 작업이 부른다(`migration-guide.md` D5).
  응답 `{productId, version, sources:[{sourceSha256, source}], unresolvedReferences, truncated}`, `Cache-Control: no-store`. 짝이 되는 쓰기와 필드 뜻 · 오류 코드는 아래 internal 쓰기 목록의 "본문 관리 이미지 교체"다.

- 마케팅 동의 상태(벌크): auth-service `POST /internal/v1/marketing-consents/query` (#230). 허용 호출자는 operations-service 하나다.
  ID 목록을 URL 대신 본문 `{memberIds: [...]}`로 받는 **읽기 전용 POST**이며 중복 포함 1~100개 양수 ID를 받는다.
  일반 리소스 벌크의 "없는 ID를 뺌" 규칙과 달리 모든 요청 ID에 상태를 반환한다. 회원 존재/역할/동의 이력 부재를 구분해 노출하지 않고 모두 `false`로 판정하기 위해서다.
  중복은 첫 등장 순서로 합치고 `{memberId: String, marketingAgreed: boolean}`만 반환한다. 고객 계정·비활성화 시각 없음·최신 MARKETING 이력 true를 모두 만족해야 true다.
  검증 코드는 `AUTH_154`(목록 없음/비어 있음), `AUTH_155`(100개 초과), `AUTH_156`(null/0/음수 ID), 깨진 JSON/타입 불일치는 기존 `AUTH_100`이다.
  최신 동의 판정은 `created_at desc, id desc`이고 읽기 스냅숏이다. 발송 직전 재확인과 조회 후 철회 경합·채널별 발송 정책은 [마케팅 동의 계약](marketing-consent-guide.md)을 따른다.
  #230 C2 부터 항목에 `nightAgreed`(야간 광고성 정보 수신)를 **추가**한다 — 마케팅이 false 면 늘 false 이고, 같은 SQL 한 문장에서 읽는다. 모르는 칸을 무시하는 기존 호출자는 그대로 동작한다.
- 수신 동의 재확인 대상: auth-service `POST /internal/v1/marketing-consents/reconfirm-targets` (#230 C2). 허용 호출자는 operations-service 하나다.
  본문 `{afterMemberId?, size?}`(기본 0 · 100, 범위 오류 400 `AUTH_164` · `AUTH_165`), 응답 `{members: [{memberId, agreedAt}], nextAfterMemberId}`.
  최신 MARKETING 이력이 동의인 활성 고객 중 동의 또는 재확인 응답의 최신 시각(`agreedAt`)이 재확인 주기(`auth.marketing-consent.reconfirm-period`, 기본 `P2Y`)보다 오래됐으면
  회원 아이디 오름차순 커서로 준다. **이름 · 이메일 · 전화를 싣지 않는다.**
  꽉 찬 쪽이면 마지막 아이디가 다음 커서이고 덜 찼으면 null 이다. 안내 발송 · 이미 안내한 회원 거르기는 operations C3 가 한다.

**internal 쓰기 API** 도 같은 자리(`/internal/v1/**`, `@Hidden`, 허용 호출자 `@PreAuthorize`)에 둔다. 아래를 더 지킨다.

| 규칙 | 내용 |
|------|------|
| 본문 | `@RequestBody @Valid` record. 목록 필드 상한은 벌크 조회와 같은 **100개**(원문 개수). 필드별 검증 코드는 도메인 `1xx` 대역 |
| 경로 변수 | `@PathVariable @Positive long` — 양수가 아니면 400, 숫자가 아니면 `{DOMAIN}_198` |
| 멱등 | 호출한 쪽이 타임아웃 뒤 같은 요청을 다시 보낸다고 본다. 업무 키(주문 아이디 등)나 대상 행의 상태로 이미 처리됐는지 판단하고, **이미 처리된 요청은 처음 결과와 같은 모양으로 200** 이다 (§6) |
| 상태 전이 | 허용 전이 표 밖은 409 — 어떤 상태라서 거절했는지 코드로 구분한다 (`order-flow-guide.md` §3) |

- 처음 만든 곳: product-service `StockInternalController` (#10) — `POST /internal/v1/stock-reservations` · `.../{reservationId}/confirmation` · `.../{reservationId}/release`.
  검증 코드 `PRODUCT_112`~`PRODUCT_122`(수량 상한 10000 은 `PRODUCT_122`), 도메인 코드 `PRODUCT_003` · `PRODUCT_021`~`PRODUCT_026` (`order-flow-guide.md` §3).
- 결제 후 재고 복원: product-service `StockRestorationInternalController` (#85) — `POST /internal/v1/stock-restorations`. 업무 키는 `claimId`(클레임당 복원 1건),
  검증 코드 `PRODUCT_127`~`PRODUCT_130`(이름 · 뜻이 같은 `reservationId` 양수 · `items` 이하는 선점 코드 재사용), 도메인 코드 `PRODUCT_003` · `PRODUCT_027`~`PRODUCT_031`.
  상태 전이가 없는 쓰기라 `@Version` 대신 대상 행(선점 헤더) 비관적 잠금으로 같은 대상의 동시 쓰기를 줄 세운다. 잠금 대기 상한(2000ms)을 넘으면
  재시도 가능한 409 `PRODUCT_031` 이다 (`order-flow-guide.md` §3-2, `coding-conventions.md` §9-1).
- 본문 관리 이미지 교체: product-service `ProductDetailImageInternalController` (#678, `migration-guide.md` D5) — `POST /internal/v1/products/{productId}/detail-image-replacement`.
  허용 호출자는 operations-service 하나이고 응답은 `Cache-Control: no-store` 다. 등록된 상품의 국문 · 영문 본문에서 승인된 `img[src]` 만 관리 이미지로 바꾼다. FE 직접 영향은 없다.
  요청 `{version, approvals:[{sourceSha256, storageKey}]}` — 1~100건, 해시는 겹치지 않는다. URL 은 받지 않는다. 응답 `{productId, version, replacedReferences, replacedImages, unresolvedReferences, unconfirmedReferences, sanitized}`.
  `…References` 는 고유 주소가 아니라 참조 수다. `replacedImages` 는 이번 요청에서 참조가 하나 이상 바뀐 승인(원본 해시)의 수다. 0 이면 `replacedReferences` 도 0 이다.
  `unresolvedReferences` 는 출처 조회와 같은 규칙(값이 있는 `img[src]` 중 우리 공개 이미지가 아닌 것 — `sources` 에 없는 `//` · `http://` · `data:` 포함)으로
  결과 본문에서 세고, `unconfirmedReferences`(관리 객체가 없거나 승인한 내용과 달라 원문을 둔 참조)를 포함한다. 출처 조회의 `truncated` 는 100건 · 2048자 상한으로 `sources` 에서 빠진 https 주소가 있다는 뜻이다.
  교체 0건이면 저장하지 않고 `version` 도 그대로다. 업무 키를 저장하지 않으므로 저장된 요청의 재전송은 200 이 아니라 409 `PRODUCT_010` 이다.
  **재시도** — 409 `PRODUCT_010` 이나 응답 유실이면 출처 조회로 새 `version` 을 받아 같은 승인을 다시 POST 한다. 이미 바뀐 참조는 `replacedReferences: 0` 으로 끝난다. 해시가 `sources` 에 있는지로 반영 여부를
  추론하지 않는다 — 없음은 본문에 더 이상 없다는 뜻이고, `truncated: true` 면 그것도 알 수 없다.
  요청 하나는 최대 약 94초(확인 예산 60초 + 키 하나의 스토리지 호출 8초 × 3 + DB 트랜잭션 5초 × 2)라 호출자의 읽기 제한은 그보다 길게 잡고, 켜기 전에 겹쳐 부르지 않게(동시 실행 1) 한다.

  | 코드 | HTTP | 뜻 | 재시도 |
  |------|------|----|--------|
  | `PRODUCT_DETAIL_IMAGE_001` | 409 | 기능 꺼짐(`product-detail-image-migration.enabled`, 기본 false) — GET · POST 모두, DB · 스토리지를 읽기 전 | 안 함 |
  | `PRODUCT_DETAIL_IMAGE_002` | 503 | 관리 이미지 판정 불가 — 스토리지 장애 · 꺼짐 · 거절, 읽는 도중 객체 변경, 확인 예산 초과, 공개 주소가 https 아님, 미디어 기준 주소 미설정(GET 도). 저장하지 않는다 | 횟수를 제한해서 — 설정 문제는 풀리지 않는다. 예산 초과가 반복되면 승인을 나눠 보낸다 |
  | `PRODUCT_DETAIL_IMAGE_003` | 409 | 관리 키와 공개 주소가 서로 역산되지 않음, 본문에서 주소의 원문 위치를 찾지 못함, 정제하면 남은 원본 이미지가 지워지거나 주소가 바뀜 | 안 함 — 마지막 경우는 어드민에서 본문을 확인하고 한 번 저장한 뒤 출처부터 다시(`migration-guide.md` D5) |
  | `PRODUCT_DETAIL_IMAGE_004` | 409 | 바꾼 본문이 200,000자 초과 | 안 함 |
  | `PRODUCT_001` · `PRODUCT_010` | 404 · 409 | 없거나 삭제된 상품 · version 불일치 | 안 함 · 출처부터 다시 |
  | `PRODUCT_DETAIL_IMAGE_101~105` | 400 | 승인 0건 · 빈 원소 / 100건 초과 / 해시 형식 / 관리 키 형식 / 해시 중복 | 안 함 |

  version 은 `PRODUCT_EDIT_101`, 상품 아이디는 `PRODUCT_105` · `PRODUCT_198`, 깨진 본문은 `PRODUCT_100` 을 재사용한다.

### 1-4. 시스템 알림 수신자 조회 (auth-service, #477 A1)

`GET /internal/v1/admin-notification-recipients?afterId=0&size=100`은 `SERVICE_operations-service`만 호출한다(`@Hidden`).
사용자 ADMIN/CUSTOMER access 토큰 · 무토큰 · 잘못된 서비스 토큰은 401 `SECURITY_007`, 다른 서비스 토큰은 403 `SECURITY_005`다.
`afterId`는 기본 0 · 0 이상의 long, `size`는 기본 100 · 1~100이다. 각각 범위 오류는 400 `AUTH_157` · `AUTH_158`, 타입/범위 변환 실패는 `AUTH_198`이다.
선택 `authority=CS_READ` (#860)는 대표 관리자 역할에 부여된 기능 권한을 확인한다. 정확한 `AdminPermission` 이름을 받으며,
빈 값 · 공백 · 알 수 없는 이름은 400 `AUTH_198`이다. 생략하면 기존 활성 대표 관리자 전체를 읽는다. 필터는 페이지 제한 전에 적용하고 같은 조건으로 다음 페이지를 요청한다.

응답 `dataBody`는 `{memberIds:["..."]}`뿐이다. `role IN ('ADMIN','OWNER') AND deactivated_at IS NULL AND id>afterId`인 ID만 숫자 오름차순으로 최대 size개 읽고,
(수신자는 대표 관리자 `MemberRole.OWNER_ROLES`뿐이다. 현재 ADMIN과 OWNER 모두 CS_READ를 보유하며, 매니저 · 스태프는 이 조회의 대상에서 제외된다.)
Presenter가 Snowflake 문자열로 바꾼다. 계정명 · 이메일 · OTP 상태 · 총 회원 수는 내리지 않는다. 없으면 200 빈 배열이다.
다음 요청의 afterId는 직전 응답의 마지막 ID다. size 미만이면 종료하고, 정확히 size개면 다음 페이지(마지막 빈 페이지 포함)를 요청한다.
페이지 사이 활성 변경에 대한 전체 snapshot은 보장하지 않는다. 조회 도중 낮은 ID가 활성화되면 다음 이상 알림의 수신자 조회부터 포함될 수 있다.
ID projection + limit 한 번이며 count/잠금/개인정보 로딩이 없다. operations 호출 어댑터와 DLT · 알림 생성은 후속 범위다.

**업무 할 일 알림 수신자 (#224).** `GET /internal/v1/operator-notification-recipients?authority=FULFILLMENT_READ&afterId=0&size=100`은
위 시스템 경보 GET 과 별개인 읽기 전용 internal API다(`OperatorNotificationRecipientInternalController`, `@Hidden`). 허용 호출자와 401 · 403 규칙은 위와 같다(`SERVICE_operations-service`만).
`authority`는 **필수**이며 업무 조회 허용 목록(`FULFILLMENT_READ` · `ORDER_READ` · `CS_READ` · `INVENTORY_READ` · `CATALOG_READ` · `REPORT_READ`)의 정확한 `AdminPermission` 이름이다 —
누락은 400 `AUTH_199`, 빈 값 · 공백 · 대소문자 · 접두사가 다른 이름과 허용 목록 밖의 권한(`SETTLEMENT_*` · `COST_*` · `SECURITY_*` · `SETTINGS_*` · `STAFF_*` · `*_MANAGE` 등)은
400 `AUTH_198`이며 DB 를 읽지 않는다 — 매니저 · 스태프까지 넓히는 이 GET 으로 대표 전용 범위가 새지 않게 한다.
`afterId` · `size`의 기본값과 오류 코드(`AUTH_157` · `AUTH_158` · `AUTH_198`)는 위와 같다.
수신 대상은 운영자 역할(`MemberRole.OPERATOR_ROLES`: ADMIN · OWNER · MANAGER · STAFF) 중 `AdminPermission.grantedTo(role)`에 그 권한이 있는 역할의 활성 계정이다 —
예: `FULFILLMENT_READ` · `ORDER_READ` · `CS_READ` · `CATALOG_READ`는 네 역할 모두, `INVENTORY_READ` · `REPORT_READ`는 스태프 제외다.
허용 목록 권한은 대표 관리자(ADMIN · OWNER)가 늘 가지므로 수신 역할이 비지 않는다. 질의 · 정렬 · keyset 규칙 · 응답 `{memberIds:["..."]}`(Presenter가 문자열로 변환)은 위 GET 과 같고
같은 포트(`AdminNotificationRecipientQueryPort`)를 역할 묶음만 바꿔 재사용한다. 역할 · 계정명 · 이메일은 내리지 않는다.
시스템 경보(DLT · 결제 아웃박스 등)와 대표 전용 알림은 계속 위 대표 전용 GET(대표 관리자만)을 쓰고, 업무 할 일 알림(운영 비서 탐지 요약)만 이 GET 으로 그 조회 권한을 가진 운영자에게 보낸다.
operations 호출 어댑터 연결은 #224 P1-2 범위다.

### 1-4a. 상담 배정 자격 조회 (auth-service, #790)

`GET /internal/v1/support-assignment-eligibility/{memberId}` 는 `SERVICE_support-service` 만 호출한다. 양수 회원 아이디 한 개를 받아 200 `dataBody: { eligible: boolean }` 을 돌려준다.
활성 운영자에게 현재 CS_MANAGE 가 있으면 true 다. 없는 회원, 비활성 운영자, CS_MANAGE 가 없는 회원은 false 다.

### 1-4b. 순매출 질문 실행 권한 조회 (auth-service, #224)

`GET /internal/v1/assistant-sales-question-execution-access/{memberId}`는 `SERVICE_operations-service` 전용 읽기다.
양수 회원 ID 하나를 받아 200 성공 봉투의 `dataBody: { allowed: boolean }`과 `Cache-Control: no-store`를 반환한다.
현재 활성 운영자에게 `REPORT_READ`가 있으면 true다. 미존재, 비활성, 권한 없음은 false다.
다른 서비스는 403이며 서비스 토큰이 없거나 유효하지 않으면 401이다. 조회 장애는 성공 봉투로 바꾸지 않는다.

### 1-4c. 장기 미수락 상담 관측 (support-service, #471)

`GET /internal/v1/support/handoff-observations?minWaitMinutes=&size=&afterHandoffRequestedAt=&afterConversationId=`는 읽기 전용이며
`SERVICE_operations-service`만 허용한다(`@Hidden`, `Cache-Control: no-store`).
`minWaitMinutes`는 필수 1~1440, `size`는 기본 50 · 1~100이다. 범위 · 누락 · 형식 오류는 필드별 400 `SUPPORT_130`(minWaitMinutes) · `SUPPORT_131`(size)이다.
keyset 커서 `afterHandoffRequestedAt`(ISO-8601 시각, 오프셋 포함) · `afterConversationId`(양의 long 문자열)는 둘 다 주거나 둘 다 뺀다.
첫 페이지는 커서 없이, 다음 페이지는 직전 응답 마지막 item 의 `handoffRequestedAt` · `conversationId`를 그대로 넘기고 `hasMore=false`면 끝이다.
한쪽만 · 형식 오류는 400 `SUPPORT_132`(field `cursor`)다.
다른 서비스 토큰은 403 `SECURITY_005`, 무토큰 · 사용자 access 토큰 · 다른 대상의 서비스 토큰은 401 `SECURITY_007`이다.
파라미터 검증(400)이 권한 판정보다 먼저다(metrics 와 같은 순서) — 인자 바인딩 · 메서드 검증 단계라 허용되지 않은 서비스 토큰도 잘못된 파라미터면 400 을 받는다.
성공은 공통 봉투의 `{observedAt, businessHours{code,name,description}, items:[{conversationId(문자열), handoffRequestedAt, waitingSince}], hasMore}`다.
조회 장애는 전역 처리기의 5xx(`COMMON_000`)이고 성공 봉투로 바꾸지 않는다 — 호출자는 다음 주기에 다시 조회한다.
대기 시작점 · 영업시간 밖 처리 · 정렬 규칙은 [상담 가이드](support-conversation-guide.md#장기-미수락-관측-internal-api-471)가 정본이다. 재알림 판정 · 알림 생성은 operations 몫이다([재알림](support-conversation-guide.md#장기-미수락-재알림--operations-471-pr-2b)).

### 1-5. 서비스 outbox 원천 관측 (payment-service · order-service, #477)

`GET /internal/v1/outbox-observations/ready`는 payment-service와 order-service가 각각 자기 outbox를 조회하는 읽기 전용 internal API다. 인자는 없으며 `SERVICE_operations-service`만 허용한다(`@Hidden`). [원천 관측 계약](outbox-observation-guide.md)을 따른다.
성공은 공통 봉투의 `{observedAt, readyUnpublishedCount, oldestReadyAvailableAt}` 세 필드와 `Cache-Control: no-store`다.
관측시각은 Clock을 한 번 읽고 마이크로초 미만을 버린 조회 기준이며, 단일 집계로 미발행 중 `availableAt <= observedAt`인 행만 센다.
빈 결과·미래 예약만 있는 결과는 `0/null`, 정확한 시각 경계는 포함한다. DB·트랜잭션 실패는 503 `OUTBOX_OBSERVATION_001`이며 정상·해소로 바꾸지 않는다.

### 1-5a. 결제 반영 재고 복원 작업 관측 (order-service, #808)

`GET /internal/v1/payment-restorations/observation`은 인자 없는 읽기 전용 internal API이며 `SERVICE_operations-service`만 허용한다(`@Hidden`).
성공은 공통 봉투의 `{observedAt, pendingCount, oldestPendingCreatedAt, heldCount, oldestHeldCreatedAt}` 다섯 필드와 `Cache-Control: no-store`다.
관측시각은 Clock을 한 번 읽고 마이크로초 미만을 버린 조회 기준이며, 단일 집계로 `orders.order_stock_restoration` 중 `created_at <= observedAt`인
`RESTORE_PENDING` · `HELD` 행만 센다. 수가 0이면 시각은 null이다. 주문 · 결제 · 선점 아이디는 내리지 않는다.
DB·트랜잭션 실패는 503 `ORDER_057`이며 0건·해소로 바꾸지 않는다. 지표 · 판정 의미는 `order-flow-guide.md` §3-6 "#582 지표 · 적체 경고".
결제·메시징 게이트와 독립적으로 읽는다. operations 수집기·알림·해소 판정은 후속이며 [원천 관측 계약](outbox-observation-guide.md)을 따른다.

### 1-5b. 환불 기록 연속 실패 관측 (order-service, #727)

`GET /internal/v1/claim-refund-recordings/observation`은 인자 없는 읽기 전용 internal API이며 `SERVICE_operations-service`만 허용한다(`@Hidden`).
성공은 공통 봉투의 `{observedAt, threshold, stuckCount, oldestFirstFailedAt}` 네 필드와 `Cache-Control: no-store`다.
관측시각은 Clock을 한 번 읽고 마이크로초 미만을 버린 조회 기준이며, 단일 집계로 `orders.claim_refund_recording_failure` 중 연속 횟수가 `threshold`
(`order.claim-refund-recording-alert.threshold`, 기본 3) 이상이고 `first_failed_at <= observedAt` 이며 클레임이 아직 재시도 중(`claim.next_attempt_at` 이 있음)인
행만 센다. 수가 0이면 시각은 null이다. 클레임 · 주문 · 결제 아이디는 내리지 않는다. DB·트랜잭션 실패는 503 `ORDER_061`이며 0건·해소로 바꾸지 않는다.
의미는 `order-flow-guide.md` §5 "환불 기록 연속 실패 경보". operations 수집기·알림은 `anomaly-notifications.md` "환불 기록 연속 실패 이상 알림"(#727 PR-B)이다.

`GET /internal/v1/payment-observations/anomalies`는 operations 전용 결제 이상 후보 원천이다(`@Hidden`, 공통 봉투 200, no-store).
`observedAt`과 고정 일곱 `{count, oldestAt}` 버킷을 반환한다(7번째 `autoCancelManualReview`는 자동 취소 게이트 OFF면 버킷 자체가 null).
UNKNOWN 전체에 수동 검토 부분집합을 합산하지 않으며 후보 시각 누락·미래는
전체 503 `PAYMENT_OBSERVATION_001`이다. 상태 체류시간·임계값 판정이 아닌 [결제 관측 계약](payment-observation-guide.md)을 따른다.

### 1-5c. 수동 환불 대사 이상 관측 (order-service, #910 C1)

`GET /internal/v1/manual-refund-reconciliations/observation`은 인자 없는 읽기 전용 API다. `SERVICE_operations-service`만 허용한다(`@Hidden`).
공통 봉투에 `observedAt`, `scanGeneration`, `permanentDivergence`, `restorationFailed`, `orderCleanupFailed`를 반환하며 `Cache-Control: no-store`를 적용한다.
세 버킷은 각각 `{count, oldestAt}`이다. 공개된 기존 관측에서 해당 분류의 행을 세고, `oldestAt`에는 최초 관측 시각의 최솟값을 담는다.
빈 버킷은 `{count: 0, oldestAt: null}`이다. 환불 반영 대기·연결 확인 관측과 개별 주문·클레임·결제 식별자는 응답에서 제외한다.

커서 세대와 집계는 한 DB 조회에서 읽는다. `observedAt`은 마이크로초 단위 UTC 조회 시각이다. `scanGeneration`은 수집기가 페이지를 커밋할 때 증가하며 빈 페이지에도 증가한다.
미초기화 커서, 조회·트랜잭션 실패, 집계 계약 위반은 503 `ORDER_064`로 응답한다. 초기화 이후의 0건은 그 시점에 해당 분류의 저장 관측이 비어 있다는 뜻이다.
C2는 조회 시각의 신선도와 성공 표본 사이의 세대 진전을 함께 검증한다. 시작 또는 장기 중단 이후 첫 표본은 기준선으로 삼고, 실패·정체·역행 동안 기존 경보 상태를 보존한다.
세대는 전체 순회 완료 시각이나 결제 원장의 수렴을 증명하지 않는다.

수집 기본값은 OFF이며 켜면 기본 1분마다 최대 100건을 순회한다. 알림 지연은 전체 순회 시간과 C2 폴링에 좌우된다.
집계의 응답 크기는 세 버킷으로 고정하고, 조회 트랜잭션은 2초로 제한한다. 조회에 필요한 행 수는 운영 중 보관된 관측의 규모에 따라 달라진다.
C2를 활성화하기 전에 대표 규모의 PostgreSQL 실행 계획·최대 순회 시간·경보 신선도 기준을 함께 확인한다.

### 1-5d. 지연 출고 판단용 주문 후보 조회 (order-service, #224)

`GET /internal/v1/orders/overdue-fulfillment-candidates?fromInclusive=&cutoffExclusive=&limit=`은 읽기 전용이며
`SERVICE_operations-service`만 허용한다(`@Hidden`, `Cache-Control: no-store`). 세 인자는 필수다.
승인 시각은 ISO-8601로 전달하며, 1970-01-01T00:00:00Z 이후의 마이크로초 정밀도로 시작 포함·컷오프 제외 구간을 지정한다.
시작은 컷오프보다 앞서야 하고 기간은 최대 31일, 컷오프는 서버 현재 시각 이하, 반환 상한은 1~50이다.

성공은 공통 봉투의 `{candidates: [{orderId(문자열), approvedAt}], truncated, missingApprovalEvidence}`다.
현재 `PREPARING`이고 출고·배송 완료 시각과 출고 보류 취소가 없는 주문 중, 지정 범위에 확정 결제 원승인 시각이 있는 후보를 반환한다.
승인 시각 오름차순과 동률 주문 ID 오름차순을 적용한다. `truncated`는 반환 상한 초과 여부다.
`missingApprovalEvidence`는 현재 출고 대기 조건을 충족하는 주문 중 승인 시각을 확인할 수 없는 주문의 존재 여부다. 승인 시각을 알 수 없으므로 이 플래그에는 날짜 범위를 적용하지 않는다.
송장 등록이나 택배사 인계 여부는 별도 근거로 확인한다.

바인딩 오류 400 `ORDER_198`(형식)·`ORDER_199`(누락)과 입력 범위 오류 400 `ORDER_069`를 구분한다.
DB 조회·트랜잭션 실패는 503 `ORDER_070`이며 정상 빈 결과는 200의 `candidates: []`다.

호출자는 operations 운영 비서 미출고 탐지(#224 P1-3, `operations-assistant.md` "업무 할 일 탐지 실행")다. 기본 OFF 게이트를 켜면 인스턴스마다 10분 간격으로 창
`[지금 − 48시간 − 31일, 지금 − 48시간)` 을 `limit=50` 으로 최대 10번 부른다(`fulfillmentOrderSourceClient`, 연결 2초 · 응답 3초, 서킷 `fulfillment-evidence-order`).
ShedLock 은 겹침만 막고(lockAtLeast 0) 주기는 인스턴스별이라, operations 인스턴스가 N개면 10분 동안 최대 N번 스캔한다.
다음 쪽은 직전 쪽의 마지막 `approvedAt` 부터 다시 읽고(겹친 주문은 아이디로 거른다), 잘린 쪽 전체가 한 승인 시각이면 `[t, t + 1µs)` 로 그 시각의 묶음만 확인한 뒤
`t + 1µs` 부터 잇는다. 배송 원천은 부르지 않는다. 실패 · 계약 위반이면 그 스캔은 탐지 결과를 바꾸지 않고, `missingApprovalEvidence=true` 는 알림 · 해소 판정을 막지 않고 경고 로그로만 남긴다.

### 1-5e. 회원 범위 주문·클레임 상태 관측 (order-service, #884 BE-2)

`GET /internal/v1/members/{memberId}/order-observation`은 읽기 전용이며 `SERVICE_auth-service`만 허용한다(`@Hidden`, `Cache-Control: no-store`).
`memberId`는 양수(`ORDER_142`), 숫자가 아니면 `ORDER_198`이다. 회원 존재 · 역할 · 탈퇴 여부는 order가 판단하지 않는다 — 주문이 없는 회원과 없는 회원은 같은 응답이다.
성공은 공통 봉투의 `{observedAt, orderStatusCounts: [{status, count}], claimStatusCounts: [{type, status, refundFailure, count}]}`다.

- `observedAt`은 Clock을 한 번 읽고 마이크로초 미만을 버린 시각이다. 두 집계는 그 뒤에 시작한 한 REPEATABLE READ 읽기 트랜잭션(2초)의 같은 스냅숏이다.
- `orderStatusCounts`는 `orders.member_id`가 그 회원인 주문의 저장 상태별 수다. **모든 주문 상태를 enum 순서로 0건까지 싣는다** — 빠진 상태를 0으로 추측하지 않게 하는 완결 목록이다.
- `claimStatusCounts`는 그 회원 주문의 클레임을 유형 · 상태별로 센다. 같은 주문의 여러 부분 클레임은 각각 세고 주문 수에는 한 번만 반영된다.
  0건 조합은 싣지 않으며(클레임이 없으면 빈 배열) 유형 · 상태 · 분류의 enum 순서다.
  `refundFailure`는 `REFUND_FAILED`일 때만 `UNCONFIRMED`(결과 미확인, `REFUND_UNCONFIRMED`) · `WAITING`(다른 환불에 막힘, `PAYMENT_016`) · `OTHER`이고 그 밖은 null이다.
  실패 코드 원문은 내리지 않는다.
- 주문 · 클레임 · 결제 아이디, 금액, 고객 정보는 없다. 결제 원장(payment-service)의 환불 상태는 이 응답에 없고 아직 연결하지 않았다.
- DB 조회 · 트랜잭션 실패는 503 `ORDER_071`이며 0건으로 바꾸지 않는다. 받는 쪽은 관측 실패 · 누락을 0건 · 탈퇴 허가로 바꾸지 않는다. 집계로 하는 판정은 auth BE-3a(§2-4 · [설계 §BE-3a](member-withdrawal-evidence.md#be-3a-구현-탈퇴-가능-여부-미리보기))만 한다.

### 1-5f. 미처리 반품 검토 후보 조회 (order-service, #224)

`GET /internal/v1/claims/unresolved-return-review-candidates?fromInclusive=&cutoffExclusive=&limit=`은 읽기 전용이며
`SERVICE_operations-service`만 허용한다(`@Hidden`, `Cache-Control: no-store`). 세 인자는 필수다.
범위는 반품 **접수 시각**(`claim.created_at`)이며 §1-5d와 같은 규칙을 따른다 — ISO-8601, 1970-01-01T00:00:00Z 이후의 마이크로초 정밀도,
시작 포함·컷오프 제외, 최대 31일, 컷오프는 서버 현재 시각 이하, 반환 상한 1~50.

성공은 공통 봉투의 `{candidates: [{claimId(문자열), orderId(문자열), status, requestedAt, approvedAt, attemptCount, nextAttemptAt}], truncated}`다.
원천은 `UnresolvedReturnReviewUseCase`이며(`order-flow-guide.md` "반품 미처리 검토 원천"), 반품 중 `REQUESTED` · `APPROVED` · `REFUNDED` · `REFUND_FAILED` · `RESTORATION_FAILED`만
접수 시각·클레임 ID 오름차순으로 반환한다. `approvedAt` · `nextAttemptAt`은 없으면 null이다. `truncated`는 반환 상한 초과 여부다.
고객 정보 · 금액 · 실패 코드 원문은 싣지 않는다. 몇 시간 지나야 "미처리"인지, 누구에게 알릴지는 호출자가 정한다(이 API는 판정하지 않는다).

바인딩 오류 400 `ORDER_198`(형식)·`ORDER_199`(누락)과 입력 범위 오류 400 `ORDER_072`를 구분한다.
DB 조회·트랜잭션 실패는 503 `ORDER_073`이며 정상 빈 결과는 200의 `candidates: []`다.

호출자는 operations 운영 비서 미처리 반품 탐지(#224 P2, `operations-assistant.md` "미처리 반품 탐지")다. 기본 OFF 게이트를 켜면 10분마다 접수 시각 창
`[지금 − 1분 − 31일, 지금 − 1분)` 을 `limit=50` 으로 최대 10번 부른다(`unresolvedReturnSourceClient`, 연결 2초 · 응답 3초, 서킷 `order-unresolved-returns`).
창 끝을 1분 앞당겨 인스턴스 간 시계 차로 컷오프가 서버 현재 시각을 넘지 않게 한다(`ORDER_072` 방지). 쪽 이음은 §1-5d 와 같다 — 직전 쪽의 마지막 `requestedAt` 부터 다시 읽고
겹친 클레임은 아이디로 거르며, 잘린 쪽 전체가 한 접수 시각이면 `[t, t + 1µs)` 확인 조회 뒤 `t + 1µs` 부터 잇는다. 상태별 "미처리" 기준(접수 48시간 · 승인 뒤 24시간 · 종결 실패 즉시)과
수신자(`ORDER_READ` 운영자)는 호출자가 정한다. `orderId` · `attemptCount` · `nextAttemptAt` 은 형식만 검증하고 쓰지 않는다. 실패 · 계약 위반이면 그 스캔은 반품 탐지 결과를 바꾸지 않는다.

### 1-5g. 반복 취소 회원 조회 (order-service, #224)

`GET /internal/v1/claims/repeated-cancellation-members?fromInclusive=&cutoffExclusive=&minOrders=&afterMemberId=&limit=`은 읽기 전용이며
`SERVICE_operations-service`만 허용한다(`@Hidden`, `Cache-Control: no-store`). `afterMemberId`(기본 0)를 뺀 네 인자는 필수다.
범위는 취소 클레임 **접수 시각**(`claim.created_at`)이며 §1-5d와 같은 규칙을 따른다 — ISO-8601, 1970-01-01T00:00:00Z 이후의 마이크로초 정밀도,
시작 포함·컷오프 제외, 최대 31일, 컷오프는 서버 현재 시각 이하. `minOrders`는 2~100, `afterMemberId`는 0 이상, `limit`는 1~50이다.

성공은 공통 봉투의 `{members: [{memberId(문자열), canceledOrderCount, lastRequestedAt}], truncated}`다.
원천은 `RepeatedCancellationMemberUseCase`이며(`order-flow-guide.md` "반복 취소 회원 원천"), 범위 안 `CANCELLATION` 클레임을 주문의 회원(`orders.member_id`)으로 묶어
**서로 다른 주문 수**가 `minOrders` 이상인 회원만 회원 아이디 오름차순으로 반환한다. 한 주문의 부분 취소 클레임이 여럿이어도 주문 하나로 센다.

- 결제 후 취소만 센다. 결제 전 취소(`PENDING_PAYMENT` → `CANCELED`)는 클레임을 만들지 않으므로 들어가지 않고, 반품(`RETURN`)도 세지 않는다.
- 클레임 상태는 거르지 않는다 — 거절(`REJECTED`) · 진행 중 · 종결 실패도 접수 한 번으로 센다. `canceledOrderCount`는 "취소 완료 주문 수"가 아니라 "취소를 접수한 주문 수"다.
- `lastRequestedAt`은 그 회원의 범위 안 취소 클레임 접수 시각의 최댓값이다. `truncated`는 반환 상한 초과 여부다.
- keyset 페이지다. 호출자는 `truncated=false`까지 직전 쪽 마지막 `memberId`를 `afterMemberId`로 넘겨 이어 읽는다. 쪽마다 별도 읽기 트랜잭션이라 쪽 사이 스냅숏은 묶지 않는다.
- 고객 이름 · 연락처, 주문 · 클레임 아이디, 금액, 취소 사유 원문은 싣지 않는다. 몇 번부터 "반복"인지, 누구에게 알릴지는 호출자가 정한다(이 API는 판정하지 않는다).

바인딩 오류 400 `ORDER_198`(형식)·`ORDER_199`(누락)과 입력 범위 오류 400 `ORDER_082`를 구분한다.
DB 조회·트랜잭션 실패는 503 `ORDER_083`이며(읽기 트랜잭션 5초) 정상 빈 결과는 200의 `members: []`다. 오류 응답 · 로그에는 입력값 · 원인 메시지 · 회원 아이디를 싣지 않는다.

한계: `claim.created_at` 인덱스가 없다. 플래너는 `type` 선두 인덱스(`idx_claim_type_next_attempt_at_id`) · 순차 읽기 뒤 접수 시각을 거르거나,
`orders` 회원 인덱스(`idx_orders_member_id_id`) → 클레임 주문 키(`uk_claim_order_id_request_key`) 중첩 반복을 고른다(로컬 PostgreSQL 16 · 소규모에서 앞 계획 확인).
어느 쪽이든 비용은 창 크기가 아니라 전체 취소 클레임 수(또는 커서 뒤 회원의 주문 수)에 비례하고, keyset **쪽마다 같은 집계를 처음부터 반복한다** —
P쪽을 읽으면 대략 P × 전체 취소 클레임 수다. 호출을 연결하기 전에 대표 규모 `EXPLAIN (ANALYZE, BUFFERS)` 로 확인하고, 5초 읽기 제한에 다가가면
`idx_claim_type_created_at_order_id (type, created_at, order_id)` 를 운영 DDL(`coding-conventions.md` §9-8)로 따로 더한다(창 범위만 읽게 된다).
operations 쪽 Feign · 기준 · 알림 연결은 후속이다.

### 1-5h. 결과 미확정 결제 후보 조회 (payment-service, #224)

`GET /internal/v1/payment-observations/unknown-candidates?fromInclusive=&cutoffExclusive=&limit=`은 읽기 전용이며
`SERVICE_operations-service`만 허용한다(`@Hidden`, `Cache-Control: no-store`). 세 인자는 필수다.
범위는 결제의 마지막 **승인 요청 시작 시각**(`approval_started_at`)이다 — ISO-8601, 마이크로초 정밀도, 시작 포함·컷오프 제외,
1970-01-01Z ≤ 시작 < 컷오프 ≤ 서버 현재 시각, 기간 최대 **366일**(§1-5d · §1-5f의 31일과 다르다), 반환 상한 1~50.
이어 읽으려면 창을 유지하고 마지막 반환 후보의 `afterApprovalStartedAt`(창 안의 마이크로초 시각)과 `afterPaymentId`(양의 long)를 함께 보낸다.
승인 요청 시작 시각과 결제 ID가 이 쌍보다 뒤인 후보를 반환한다. 둘 다 생략하면 창의 첫 쪽을 반환한다.

성공은 공통 봉투의 `{candidates: [{paymentId(문자열), approvalStartedAt, unknownReason}], truncated}`다.
`UNKNOWN` 결제 전부(수동 검토 `MANUAL_REVIEW` 포함, PG 구분 없음)를 승인 요청 시작 시각·결제 ID 오름차순으로 반환하고, `truncated`는 반환 상한 초과 여부다.
`unknownReason`은 고정 코드 일곱 개(`TIMEOUT` · `SERVER_ERROR` · `ALREADY_PROCESSED` · `CONTRACT` · `APPROVAL_MISMATCH` · `STALE_IN_PROGRESS` · `MANUAL_REVIEW`)다.
결제키 · 금액 · 주문/회원 아이디 · 사유 원문 · PG 응답은 싣지 않는다. 정체 판정 · 알림은 호출자가 정한다.

바인딩 오류 400 `PAYMENT_198`(형식)·`PAYMENT_199`(누락)과 입력 범위 오류 400 `PAYMENT_OBSERVATION_101`을 구분한다.
DB 조회·트랜잭션 실패와 사유 없는 UNKNOWN 행(DB 제약 위반)은 503 `PAYMENT_OBSERVATION_001`이며 정상 빈 결과는 200의 `candidates: []`다.
정본은 [결제 관측 계약](payment-observation-guide.md#결과-미확정-결제-후보-224-p3-1)이다.

### 1-5i. 고액 주문 검토 후보 조회 (order-service, #224)

`GET /internal/v1/orders/high-value-review-candidates?fromInclusive=&cutoffExclusive=&minKrwAmount=&minUsdAmount=&afterOrderId=&limit=`은 읽기 전용이며
`SERVICE_operations-service`만 허용한다(`@Hidden`, `Cache-Control: no-store`). `afterOrderId`(기본 0)를 뺀 다섯 인자는 필수다.
범위는 **주문 생성 시각**(`orders.created_at`)이며 §1-5d와 같은 규칙을 따른다 — ISO-8601, 1970-01-01T00:00:00Z 이후의 마이크로초 정밀도,
시작 포함·컷오프 제외, 최대 31일, 컷오프는 서버 현재 시각 이하. 금액 하한은 최소 화폐 단위의 long(KRW 원, USD **센트**)으로 1 이상, `afterOrderId`는 0 이상, `limit`는 1~50이다.

성공은 공통 봉투의 `{candidates: [{orderId(문자열), orderedAt}], truncated}`다.

- 대상은 결제가 끝났고 아직 출고 전인 주문(`PAID` · `MAKING` · `PREPARING`)이다. 결제 금액(`orders.total_amount`, 배송비 포함)을 **그 주문 통화의 하한**과 비교한다 — 통화가 다른 금액끼리 비교하지 않는다.
- 결제 금액은 주문 시점 값이다. 부분 취소로 환불된 금액을 빼지 않는다.
- 주문 아이디 오름차순 keyset 이다. 호출자는 `truncated=false`까지 직전 쪽 마지막 `orderId`를 `afterOrderId`로 넘겨 이어 읽는다. 쪽 사이 스냅숏은 묶지 않는다.
- 금액 · 통화 · 회원 · 고객 정보는 싣지 않는다. 얼마부터 "고액"인지, 누구에게 알릴지는 호출자가 정한다.

바인딩 오류 400 `ORDER_198`(형식)·`ORDER_199`(누락)과 입력 범위 오류 400 `ORDER_084`를 구분한다.
DB 조회·트랜잭션 실패는 503 `ORDER_085`이며(읽기 트랜잭션 5초) 정상 빈 결과는 200의 `candidates: []`다. 오류 응답에는 입력값 · 원인 메시지를 싣지 않는다.
새 DDL 은 없다. 상태 · 생성 시각 범위는 기존 인덱스 `idx_orders_status_created_at_id`로 좁힐 수 있다 — PostgreSQL 17 · 합성 주문 100만 건에서
기본 기준 금액이면 이 인덱스를 탔고(약 4~7ms), 하한을 10만원 · 100달러로 낮추고 미출고 주문이 많으면 PK 순 스캔으로 바뀌었다(약 256ms).
하한을 크게 낮추거나 주문이 수백만 건이 되면 실행 계획을 다시 확인한다. 원천은 `HighValueOrderReviewUseCase`다(`order-flow-guide.md` "고액 주문 원천").

### 1-5j. 같은 배송지 묶음 조회 (order-service, #224)

`GET /internal/v1/orders/shared-shipping-address-groups?fromInclusive=&cutoffExclusive=&minMembers=&afterOrderId=&limit=`은 읽기 전용이며
`SERVICE_operations-service`만 허용한다(`@Hidden`, `Cache-Control: no-store`). `afterOrderId`(기본 0)를 뺀 네 인자는 필수다.
범위는 **주문 생성 시각**(`orders.created_at`)이며 §1-5d와 같은 규칙을 따른다 — ISO-8601, 1970-01-01T00:00:00Z 이후의 마이크로초 정밀도,
시작 포함·컷오프 제외, 최대 31일, 컷오프는 서버 현재 시각 이하. `minMembers`는 3~100, `afterOrderId`는 0 이상, `limit`는 1~500이다.

성공은 공통 봉투의 `{groups: [{representativeOrderId(문자열), memberCount, lastOrderedAt}], truncated}`다.

- **개인정보** — 배송지 비교는 order-service 의 DB 질의 안에서만 한다. 배송지 · 우편번호 · 받는 분 이름 · 연락처와 그 해시 · 파생값, 회원 아이디는 응답 · 로그 · 오류에 싣지 않고
  애플리케이션 메모리로도 올리지 않는다(집계 결과 셋만 select).
- 대상은 결제가 확인된 적 있는 주문(`PAID` · `MAKING` · `PREPARING` · `SHIPPING` · `DELIVERED` · `PURCHASE_CONFIRMED` · `CANCEL_REQUESTED` · `RETURN_REQUESTED` · `RETURNED`)이다.
  결제 대기 · 만료 · 취소 완료는 넣지 않는다.
- 국가 코드 · 우편번호 · 기본 주소 · 상세 주소 · 도시 · 주/도가 모두 같은 주문을 한 묶음으로 본다. 없는 값(null)은 빈 문자열로 보고 대소문자와 공백은 무시한다.
  받는 분 이름 · 연락처 · 배송 메모는 비교하지 않는다.
- `minMembers`는 3부터다 — 어드민 주문 상세는 상세 주소를 가리는데, 2 를 받으면 운영자가 본인 계정 하나로 다른 고객의 상세 주소를 맞혀 볼 수 있다.
- `memberCount`는 묶음의 서로 다른 회원 수(같은 회원의 주문 여러 건은 한 명), `representativeOrderId`는 범위 안 그 묶음의 가장 작은 주문 아이디, `lastOrderedAt`은 가장 늦은 주문 생성 시각이다.
- 대표 주문 아이디 오름차순 keyset 이다. 호출자는 `truncated=false`까지 직전 쪽 마지막 `representativeOrderId`를 `afterOrderId`로 넘겨 이어 읽는다. 커서는 묶은 뒤에(having) 걸어
  묶음이 쪼개지지 않는다. 쪽 사이 스냅숏은 묶지 않는다.
  부를 때마다 범위 전체를 묶으므로 작은 `limit`로 나눠 읽지 않는다(그래서 상한이 다른 후보 조회보다 큰 500이다).
- 부정 거래 판정이 아니다. 몇 명부터 살펴볼지, 누구에게 알릴지는 호출자가 정한다.

바인딩 오류 400 `ORDER_198`(형식)·`ORDER_199`(누락)과 입력 범위 오류 400 `ORDER_086`을 구분한다.
DB 조회·트랜잭션 실패는 503 `ORDER_087`이며(읽기 트랜잭션 5초) 정상 빈 결과는 200의 `groups: []`다. 오류 응답에는 입력값 · 원인 메시지를 싣지 않는다.

한계:

- 표기가 다른 주소(도로명/지번, 약어, 상세 주소를 기본 주소 칸에 쓴 경우)는 같은 곳으로 보지 못한다. 무시하는 공백은 일반 공백 한 가지다.
- 묶음 기준에 상세 주소가 들어가므로 결과는 "여러 회원의 상세 주소까지 같다"는 사실을 알려 준다(값은 싣지 않는다).
- 커서를 묶은 뒤에 걸므로 **쪽마다 창 안 주문 전체를 다시 묶는다** — 비용은 쪽 수 × 창 안 주문 수이고 `limit`의 영향은 거의 없다(51 과 501 의 시간이 같았다).
  PostgreSQL 17 · 합성 주문 100만 건 실측: 창 안 약 8.5만 건이면 약 0.25초, 창 안이 100만 건이면 2.1~2.9초(병렬 워커가 없으면 4.2~4.9초)로 읽기 제한 5초에 가깝다.
  실행 계획은 창이 좁으면 `idx_orders_created_at_id`를 쓰고, 넓으면 전체를 읽었다. `work_mem`을 올려도 빨라지지 않았다. 새 DDL 은 없다. 창 안 주문이 수십만 건이면 창을 줄인다.

원천은 `SharedShippingAddressGroupUseCase`다(`order-flow-guide.md` "같은 배송지 묶음 원천").

### 1-5k. 결제 승인 결과 집계 조회 (payment-service, #224)

`GET /internal/v1/payment-observations/approval-outcomes?fromInclusive=&cutoffExclusive=`은 읽기 전용이며
`SERVICE_operations-service`만 허용한다(`@Hidden`, `Cache-Control: no-store`). 두 인자는 필수다.
범위는 결제의 마지막 **승인 요청 시작 시각**(`approval_started_at`)이다 — ISO-8601, 마이크로초 정밀도, 시작 포함·컷오프 제외,
1970-01-01Z ≤ 시작 < 컷오프 ≤ 서버 현재 시각, 기간 최대 **24시간**이다.

성공은 공통 봉투의 `{currencies: [{currency, failedOrderCount, approvedOrderCount, lastFailedAttemptAt}]}`다.
통화 코드 오름차순이고 실패나 승인이 하나라도 있는 통화만 싣는다. 건수는 서로 다른 주문 수이고, `lastFailedAttemptAt`은 실패가 0이면 null이다.
실패한 뒤 성공한 주문은 양쪽에 센다. 결제키 · 결제/주문/회원 아이디 · 금액 · 실패 코드 · PG 메시지는 싣지 않는다. 급증 판정 · 알림은 호출자가 정한다.

바인딩 오류 400 `PAYMENT_198`(형식)·`PAYMENT_199`(누락)과 입력 범위 오류 400 `PAYMENT_OBSERVATION_102`를 구분한다.
DB 조회·트랜잭션 실패는 503 `PAYMENT_OBSERVATION_001`이며 정상 빈 결과는 200의 `currencies: []`다.
정본은 [결제 관측 계약](payment-observation-guide.md#결제-승인-결과-집계-224)이다.

## 2. 응답 구조

- 공통 래퍼 `Response<T>` 를 쓰고, Controller 반환은 `ResponseEntity<Response<T>>` 로 통일한다.
- 내부 `Info` 를 응답 타입으로 직접 노출하지 않는다. 응답 모양은 Presenter 가 마무리한다.
- HTML 을 담는 응답 필드(상품 상세 설명 `descriptionHtml`)는 **쓰기 시점에 서버가 허용 목록으로 정제해 저장한다**(어드민 등록 #9 E1 부터, 이관 #19 도 같은 정제기).
  그 전에 들어간 데이터는 원문일 수 있으므로 클라이언트도 렌더 전에 같은 허용 목록으로 sanitize 한다(이중 방어).
- 시각 필드는 `Instant` 그대로 내린다 — **UTC ISO-8601 문자열**(`"2026-10-18T09:30:00Z"`)이다. 화면 시간대 변환은 클라이언트(또는 고객 응답의 Presenter)가 한다.

```java
ProductDetailResponse response = productWebUseCase.getProduct(productId);
return ResponseEntity.ok().body(Response.success(response));
```

### 2-1. 오류 봉투 계약

`dataHeader` 의 칸마다 타입이 하나씩만 있다. 오류 종류에 따라 타입이 갈리지 않는다.

| 필드 | 타입 | 값 |
|------|------|-----|
| `success` | `boolean` | 성공 여부 |
| `resultCode` | `string \| null` | 대표 오류 코드. 성공이면 `null` |
| `resultMessage` | `string \| null` | 사용자에게 보여줄 대표 메시지. 성공이면 `null` |
| `fieldErrors` | `ValidationErrorItem[] \| null` | 필드 단위 검증 오류. 검증 실패가 아니면 `null` |

```json
{"dataHeader":{"success":false,"resultCode":"ORDER_001",
  "resultMessage":"존재하지 않는 주문입니다.","fieldErrors":null},"dataBody":null}

{"dataHeader":{"success":false,"resultCode":"MEMBER_103",
  "resultMessage":"휴대폰 번호 형식이 올바르지 않습니다.",
  "fieldErrors":[{"code":"MEMBER_103","field":"phone","message":"휴대폰 번호 형식이 올바르지 않습니다."}]},"dataBody":null}
```

- 검증 오류가 여럿이면 `fieldErrors` 를 필드 선언 순서 → 필수 → 길이 → 범위 → 형식으로 정렬하고, 첫 항목이 `resultCode` · `resultMessage` 가 된다.
  서비스가 만든 제약은 `@ConstraintPriority` 로 이 자리를 밝힌다 — 정본은 [coding-conventions.md](coding-conventions.md) §8-2 (#261).

- **게이트웨이가 끊은 응답(JWT 거부, ADMIN 아님)도 같은 봉투로 나간다.** 클라이언트는 어디서 끊겼는지 모른다.
- 인증·인가 오류 코드는 `SECURITY_00x` 하나로 통일한다. **게이트웨이도 JWT 거부는 `SECURITY_*` 를 쓴다.**
  코드 표와 `WWW-Authenticate` 값의 정본은 [security-guide.md](security-guide.md) §4 다.

| 코드 | HTTP | 뜻 |
|------|------|----|
| `SECURITY_001` | 401 | 토큰 없이 인증 필요 API · 어드민 경로에 왔다 (access 쿠키가 만료로 사라져 Authorization 없이 온 요청도 여기다) |
| `SECURITY_002` | 401 | 보낸 access 토큰이 만료됐다 |
| `SECURITY_003` · `SECURITY_004` | 401 | 위조 · 형식 오류 · 다른 발급자 / 로그아웃됐거나 폐기된 로그인의 토큰 |
| `SECURITY_005` | 403 | 역할 부족 (CUSTOMER 가 어드민 API) |
| `SECURITY_006` | 503 | 토큰 검증 저장소 장애 · 검증 중 시스템 오류 |
| `SECURITY_007` | 401 | 서비스 간 인증 실패 — internal API 전용이라 프론트는 받지 않는다 |

| HTTP | 프론트(BFF) 처리 — 정본 [frontend/docs/architecture.md](../../frontend/docs/architecture.md) §2 · §3 |
|------|------------------------------------------------------|
| 401 (001 · 002 · 003 · 004) | refresh 쿠키가 있으면 **코드와 무관하게** 한 번 재발급하고 원 요청을 한 번 재시도한다. 재발급이 명시적으로 거절되면(4xx · `success=false`) 쿠키를 지우고 로그인 화면, 재발급 일시 장애는 쿠키를 둔 채 `BFF_002` 503 |
| 403 (005) | 권한 없음 안내 |
| 503 (006) | 잠시 후 재시도. 로그아웃시키지 않는다 |

- 재발급 여부를 코드로 가르지 않는다. access 쿠키가 만료로 사라지면 Authorization 없이 보내 001 이 나오므로, "002 만 재발급" 이면 access 수명마다 로그아웃된다.
  코드는 원인을 알리는 용도다(로그 · 모니터링 · 화면 문구). 서버 컴포넌트의 `serverFetch` 는 재발급하지 않고 401 이면 로그인으로 보낸다(같은 문서 §2).

- 토큰을 보냈는데 틀리면 **비로그인으로 되는 공개 API 여도 401** 이다. 틀린 토큰을 익명으로 취급하지 않는다.
- **401 은 토큰(access · refresh) 거절에만 쓴다.** 로그인 실패(이메일 없음 · 비밀번호 틀림 · 관리자 계정)는 400 `AUTH_001` 이다 (#4 결정 5) —
  BFF 가 401 을 "재발급 후 재시도" 신호로 쓰므로 자격 증명 오류가 그 경로에 섞이지 않게 한다. refresh 거절은 401 `AUTH_010~012`, 토큰 저장소 장애는 503 `AUTH_013` (§2-4).
- **429 는 요청 수 제한에만 쓴다** — 게이트웨이 `GATEWAY_006`, 로그인 · 가입 시도 제한 `AUTH_040` · `AUTH_041`(#66), 가입 이메일 인증의 재발송 대기 · 시도 한도(#1957). 모두 `Retry-After`(초)를 싣고,
  재발급 · 로그아웃 신호가 아니다. 클라이언트는 그 초만큼 버튼을 막고 안내한다.

#### 공통 오류 코드 (서비스)

서비스까지 왔지만 도메인 advice · 보안 advice 가 받지 않은 오류의 코드다 — 매핑 없는 경로, 지원하지 않는 메서드 · 미디어 타입,
도메인 핸들러가 없는 바인딩 오류, 처리되지 않은 예외(DB 장애 등). 정본은 common-core 의 `CommonErrorCode` 다.
게이트웨이 코드와 같은 짜임이라 클라이언트는 접두어(`GATEWAY_` · `COMMON_` · 도메인)로 어디서 끊겼는지만 구분한다.

| 코드 | HTTP | 언제 | 클라이언트 처리 |
|------|------|------|-----------------|
| `COMMON_000` | 500 · 그 밖의 5xx | 처리되지 않은 예외 | 일시 오류 안내 |
| `COMMON_001` | 404 | 서비스에 매핑이 없는 경로 | 경로 오류 |
| `COMMON_002` | 405 + `Allow` | 경로는 있으나 메서드를 지원하지 않는다 | 요청 수정 |
| `COMMON_003` | 415 | 지원하지 않는 `Content-Type` | 요청 수정 |
| `COMMON_004` | 400 · 406 · 그 밖의 4xx | 도메인 핸들러가 받지 않은 바인딩 · 협상 오류 (필수 헤더 누락 등) | 요청 수정 |

- **도메인 오류가 먼저다.** 폴백은 MVC 예외 처리 사슬에서 모든 `@RestControllerAdvice` 뒤에 선다 — 도메인 `*ExceptionHandler` 가 받는 예외는
  `@Order` 없이도 도메인 코드로 나간다. 검증 오류(`{DOMAIN}_1xx`)도 도메인 핸들러가 그대로 받는다.
- 응답 본문에 예외 메시지 · 스택을 싣지 않는다. 500 의 원인은 서비스 로그에만 남는다(경로는 앞 3구간만, 그 구간의 `;` 매트릭스 파라미터도 `;…` 로 가린다 — `/api/v1/admin;jsessionid=x/y` → `/api/v1/admin;…/…`).
  예외 메시지에 입력값이 섞이는 오류(제약 위반 등)는 폴백에 맡기지 말고 도메인에서 먼저 받아 도메인 코드로 바꾼다 — 폴백 로그는 예외를 그대로 남긴다.
- 인증 · 인가 실패를 `ResponseStatusException(401/403)` 으로 던지지 않는다. 폴백으로 오면 `SECURITY_00x` 가 아니라 `COMMON_004` 로 나간다(경고 로그가 남는다).
- internal 경로(`/internal/**`)의 매핑 없는 요청은 인증 전 단계에서 401 `SECURITY_007` 이 먼저다. 단 방화벽이 거부한 비정규 internal 경로는
  보안 체인보다 앞에서 끊겨 400 `COMMON_004` 다(`security-guide.md` §5-1).
- 폴백은 두 곳에 있다. MVC(`DispatcherServlet`) 안의 오류는 `FallbackErrorResolver` 가, **MVC 밖의 오류**(서블릿 필터 예외 · Spring Security 방화벽의
  비정규 경로 거부 · 그 밖의 `sendError`)는 `/error` 를 맡는 `FallbackErrorController`(Boot `BasicErrorController` 대체, #81)가 같은 표로 `COMMON_00x` 봉투를 쓴다.
  보안 필터의 인증 · 인가 거부는 여전히 `SECURITY_00x` 진입점이 직접 쓴다(`/error` 로 가지 않는다).
  - `/error` 응답은 `Accept` 와 무관하게 언제나 JSON 봉투다(HTML 화이트라벨을 내지 않는다). 직접 `GET /error` 는 404 `COMMON_001` 이다.
  - 오류 경로를 바꾸려면 Boot 4 키 `spring.web.error.path` 를 쓴다(컨테이너 오류 페이지와 컨트롤러가 함께 옮겨진다). Boot 3 의 `server.error.path` 는 쓰지 않는다.
  - 응답 헤더(`Allow` · `Retry-After` 등)는 `sendError` 를 부른 쪽이 넣는다. 컨트롤러는 상태와 봉투만 쓴다.
  - 방화벽 거부는 400 `COMMON_004` 다 (`;` · `%2e` · `//` 등 — 정상 클라이언트는 게이트웨이 `GATEWAY_004` 에서 먼저 끊긴다).
  - 예외: 인코딩된 슬래시(`%2f`)는 Tomcat 이 애플리케이션 전에 400 HTML 로 끊는다 — 봉투가 아니고 서버 이름 · 버전은 싣지 않는다. 게이트웨이가 먼저 거절한다.
- `@WebMvcTest` 슬라이스에는 이 자동 구성이 들어가지 않는다 — 슬라이스의 404 · 500 모양은 운영과 다르다. 폴백 모양은 `*FallbackErrorSmokeTest`(전체 컨텍스트)가,
  `/error` 경로는 `*ErrorPageEnvelopeSmokeTest`(실제 서블릿 컨테이너 — MockMvc 는 `/error` 재전송을 재현하지 않는다)가 본다.

#### 게이트웨이 오류 코드

서비스까지 가지 못하고 게이트웨이에서 끊긴 요청의 코드다. 서비스가 돌려준 오류는 바꾸지 않고 그대로 중계한다.
정본은 `cloud/api-gateway` 의 `GatewayErrorCode` 다.

| 코드 | HTTP | 언제 | 클라이언트 처리 |
|------|------|------|-----------------|
| `GATEWAY_000` | 500 | 그 밖의 예상하지 못한 게이트웨이 오류 | 일시 오류 안내 |
| `GATEWAY_001` | 404 | 어느 라우트에도 없는 경로. `/internal` 과 그 아래는 라우팅 · 토큰 검증 전에 명시적으로 이 코드다 (대소문자 · 인코딩 변형 포함) | 경로 오류 |
| `GATEWAY_002` | 503 | 대상 서비스의 살아 있는 인스턴스가 없거나 연결에 실패했다 (요청이 서비스에 닿지 않았다). 상담 필수 요청 제한(`support-guest-session` · `support-write`)을 셀 수 없을 때(설정 꺼짐 · 주체 불명 · Redis 장애)도 이 코드다 | 잠시 후 재시도 |
| `GATEWAY_003` | 504 | 서비스가 응답 타임아웃(10초) 안에 답하지 않았다 | 처리 여부 불명 (아래) |
| `GATEWAY_004` | 400 · 405 · 그 밖의 4xx | 라우팅 전에 거절한 요청 — 정규화되지 않은 경로(400), `Authorization` 헤더가 둘 이상(400), 허용하지 않는 메서드(405 + `Allow`), chunked 본문(방문 국가 판정을 켠 방문 이벤트는 모든 본문) 수신 시간 초과(408) · 동시 수신 총량 초과(411, `Content-Length` 를 붙여 다시 보낸다) | 요청 수정 |
| `GATEWAY_005` | 502 | 요청을 보낸 뒤 서비스가 응답 전에 연결을 끊었다 | 처리 여부 불명 (아래) |
| `GATEWAY_006` | 429 + `Retry-After` | 회원 · 클라이언트 IP 단위 쓰기 요청 한도를 넘었다 — 장바구니 · 주문 · 결제 쓰기(웹훅 제외), 상담 POST · 비회원 상담 자격 발급, 어드민 페이지 초안 생성·편집. 비로그인 IP 계수(`gateway.client-ip.enabled`, 기본 끔)를 켜면 토큰 없는 요청은 클라이언트 IP 단위로 센다 (`security-guide.md` §7-3) | `Retry-After` 초 뒤 재시도. 요청은 서비스에 닿지 않았다. 재발급 · 로그아웃하지 않는다 (#91) |
| `GATEWAY_007` | 413 | 요청 본문이 상한(2MB)을 넘었다 (`security-guide.md` §7-4) | 요청은 서비스에 닿지 않았다. 본문을 줄여 다시 보낸다 |

- **502 · 504 는 처리 여부를 알 수 없다** — 쓰기 요청은 같은 `Idempotency-Key` 로 재시도하거나 조회로 확인한다 (§6).
- 경로 거절(400): 원문 경로에 `.` · `..` 세그먼트, `//`, `;`, 인코딩된 `.` · `/` · `\`(`%2e` · `%2f` · `%5c`), 이중 인코딩(`%25`),
  역슬래시, 제어문자가 있으면 라우팅 전에 끊는다. 쿼리 문자열은 보지 않는다. 정상 클라이언트는 이런 경로를 만들지 않는다.
- 허용 메서드는 `GET` · `HEAD` · `POST` · `PUT` · `PATCH` · `DELETE` · `OPTIONS` 다. `TRACE` · `CONNECT` 등은 405 다.
- 응답 본문에 예외 메시지·스택을 싣지 않는다. 경로·라우트·예외 타입은 게이트웨이 로그에만 남는다 — 경로는 서비스와 같이 앞 3구간만(`;` 매트릭스 파라미터도 `;…`),
  500 · 응답 커밋 뒤 오류는 원인 사슬의 예외 타입 · 스택 프레임만 남기고 예외 메시지는 남기지 않는다(`RedactedThrowable` · `LogPathMask`, `coding-conventions.md` §8 "5xx 의 원인을 로그에 남기는 기준", #285 · #291).
  커밋 뒤에도 원래 예외를 다시 던지지 않는다 — reactor-netty 가 그 예외의 체크포인트(원문 경로 · 쿼리)를 ERROR 로 남긴다.
  원래 예외 · 원문 경로 · 쿼리를 찍는 프레임워크 로거(`HttpWebHandlerAdapter`)는 끈다. 예외 — 요청 가드의 경로 규칙 위반 · internal 경로 거절은 공격 문자열이 판단 근거라 원문(200자까지, DEBUG)을 남긴다.
- 허용되지 않은 origin 은 preflight 뿐 아니라 **실제 요청도** 라우팅 전에 봉투 없이 `403` 으로 거부된다(브라우저가 막는 응답이다).
  허용 목록에 없는 요청 헤더를 쓴 preflight 도 `403` 이다.
- 클라이언트가 보낸 `X-Client-Subject` · `X-Visit-Country` 는 게이트웨이가 늘 지운다. 하류 서비스에는 게이트웨이가 만든 값(클라이언트 IP 의 HMAC, 방문 국가 코드)만 닿는다 — 계약은 `security-guide.md` §7-3.

### 2-2. 부재는 언제 200 + null 이고 언제 404 인가

- **id 로 지정한 리소스가 없거나 타인 소유면 404** — 남의 주문은 403 이 아니라 404 로 답해 존재를 숨긴다.
- **부모당 0~1개인 선택적 하위 리소스의 부재는 200 + `dataBody: null`** — 예: 아직 송장이 없는 주문의 배송 정보.
- **예외 — 부모를 다른 서비스가 가진 고객 조회** — 고객 배송 조회 `GET /api/v1/deliveries?orderId=`(delivery, #18 PR-B2)는 송장이 없거나 남의 주문 · 출고 반영 전이어도 404 가 아니라 200 + null 이다.
  delivery 는 주문의 존재를 모르고(원격 호출 없음), 주문 존재 · 소유 404 는 주문 상세(order-service)가 낸다 — 같은 화면이 두 API 를 함께 부른다.

### 2-3. 금액 표현

```json
{ "salePrice": { "amount": 129000, "currency": "KRW" } }
{ "salePrice": { "amount": 8950,   "currency": "USD" } }
```

- `amount` 는 **최소 화폐 단위 정수**다 (KRW 원, USD 센트 — 위 USD 는 89.50 달러).
- 표시 포맷(천 단위 구분, 소수점)은 프론트가 `currency` 로 정한다. 서버가 포맷된 문자열을 내리지 않는다.
- 이 계약은 FE 와 합의한 것이므로 바꿀 때는 `seonghoho` 에게 먼저 알린다.

### 2-4. 회원 · 인증 (auth-service)

| API | 인가 | 성공 | 주요 오류 |
|-----|------|------|-----------|
| `POST /api/v1/auth/sign-up` | `permitAll()` | 201 `{memberId}` — 로그인 토큰은 별도 로그인으로 받는다. 이메일 인증 활성화 시 기존 본문에 `emailVerificationToken` 필수 | 400 `AUTH_1xx` · `AUTH_080` · 증표 확인 뒤 409 `AUTH_002` · 429 `AUTH_041` + `Retry-After` · 503 `AUTH_013` |
| `POST /api/v1/auth/sign-up/email-verification-requests` (#1957) | `permitAll()` | 202 `dataBody: null` · `Cache-Control: no-store` — 본문 `{email}`; 계정 존재와 발송 결과에 무관한 접수 응답 | 400 `AUTH_100~103` · 429 `AUTH_041` + `Retry-After` · 503 `AUTH_013` · `AUTH_081` |
| `POST /api/v1/auth/sign-up/email-verifications` (#1957) | `permitAll()` | 200 `{emailVerificationToken, expiresIn}` · `Cache-Control: no-store` — 본문 `{email, code}`. 코드는 6자리 문자열, `expiresIn`은 초다 | 400 `AUTH_100~103` · `AUTH_167` · `AUTH_079` · 429 `AUTH_041` + `Retry-After` · 503 `AUTH_013` · `AUTH_081` |
| `GET /api/v1/members/me` | `isAuthenticated()` | 200 `{memberId, email, name, phone, marketingAgreed}` | 401 `SECURITY_001` · 404 `AUTH_003` |
| `PATCH /api/v1/members/me` | `isAuthenticated()` | 200 바뀐 내 정보 — `{name?, phone?, marketingAgreed?}` 중 보낸 칸만 바꾼다. `marketingAgreed:false` 면 야간 수신 동의도 철회된다(#230 C2) | 400 `AUTH_1xx` · 404 `AUTH_003` · 409 `AUTH_004` |
| `PUT /api/v1/members/me/marketing-consent` (#230 C2) | `isAuthenticated()` | 200 `{marketingAgreed, nightAgreed, changed, processedAt}` — 본문 `{marketing, night}`(둘 다 필수). 바뀐 항목만 동의 이력을 남기고 같은 값이면 `changed:false` · `processedAt:null`. 야간은 마케팅 동의가 있어야 한다 | 400 `AUTH_113` · `AUTH_162` · `AUTH_163` · 404 `AUTH_003` · 409 `AUTH_004` |
| `POST /api/v1/members/me/marketing-consent/reconfirmations` (#867) | `hasRole('CUSTOMER')` | 본문 없이 200 성공 봉투. 주기가 지난 유효한 마케팅 동의에 재확인 응답을 추가한다. 동의가 없거나 아직 주기 안이면 200으로 끝낸다 | 401 `SECURITY_001` · 403 `SECURITY_005` · 404 `AUTH_003` · 409 `AUTH_004` |
| `GET /api/v1/members/me/withdrawal` (#884 BE-3a) | `hasRole('CUSTOMER')` | 200 `{enabled, withdrawable, blockers: [{reason: {code, name, description}, count}], socialProviders: [string]}` · `Cache-Control: no-store` — 탈퇴 가능 여부 미리보기(아래 "탈퇴 가능 여부 미리보기"). 아무것도 바꾸지 않는다. 회원은 토큰의 memberId 뿐이다 | 401 `SECURITY_001` · 403 `SECURITY_005`(운영자 토큰) · 404 `AUTH_003`(없음 · 탈퇴 · 활성 고객 아님) · 503 `AUTH_065` |
| `POST /api/v1/members/me/withdrawal` (#884 BE-3b, **기본 꺼짐**) | `hasRole('CUSTOMER')` | 200 `{withdrawnAt}` · `Cache-Control: no-store` — 본문 `{currentPassword?, refreshToken?}`(본문 생략 가능). 되돌릴 수 없다. **200 이면 BFF 가 쿠키를 지운다**(아래 "회원 탈퇴 실행") | 400 `AUTH_058` · `AUTH_073` · `AUTH_105` · 401 `SECURITY_001` · `AUTH_011` · 403 `SECURITY_005` · 404 `AUTH_003` · 409 `AUTH_004` · `AUTH_072` · `AUTH_074` · 429 `AUTH_059` · 500 `AUTH_075` · 503 `AUTH_013` · `AUTH_060` · `AUTH_065` · `AUTH_071` |
| `POST /api/v1/auth/login` | `permitAll()` | 200 토큰 쌍(아래) · `Cache-Control: no-store` — 본문 `{email, password}` | 400 `AUTH_001` · `AUTH_101` · `AUTH_102` · `AUTH_104` · 429 `AUTH_040` + `Retry-After` · 503 `AUTH_013` |
| `POST /api/v1/auth/token/reissue` | `permitAll()` | 200 토큰 쌍 · `Cache-Control: no-store` — 본문 `{refreshToken}`. 보낸 refresh 는 회전돼 더 쓰지 않는다 | 401 `AUTH_010`(없음 · 빈 값 포함) · `AUTH_011` · `AUTH_012` · 503 `AUTH_013` |
| `POST /api/v1/auth/logout` | `isAuthenticated()` | 200 `dataBody: null` — 본문 `{refreshToken?}`(본문 생략 가능). 모르는 · 남의 refresh 여도 access 는 막고 200(멱등) | 401 `SECURITY_001` · 503 `AUTH_013` |
| `POST /api/v1/auth/admin/login` (#6 · #238) | `permitAll()` | 200 `{accessToken, accessTokenExpiresIn, otpRequired, challengeToken, challengeExpiresIn}` · `Cache-Control: no-store` — 본문 `{email, password}`. OTP 미등록 관리자는 토큰 두 칸 + `otpRequired=false`(챌린지 두 칸 null), **OTP 등록 관리자는 토큰 없이 `otpRequired=true` + 챌린지 두 칸**(토큰 두 칸 null, 아래 "관리자 로그인 2단계"). refresh 없음. 비활성 관리자도 `AUTH_030` | 400 `AUTH_030` · `AUTH_130` · `AUTH_131` · `AUTH_132` · 429 `AUTH_040` + `Retry-After` · 503 `AUTH_013` |
| `POST /api/v1/auth/admin/login/otp` (#238 PR-B) | `permitAll()` | 200 1단계와 같은 모양(토큰 두 칸 + `otpRequired=false`) · `no-store` — 본문 `{challengeToken, code}`(code 는 6자리 또는 복구 코드) | 400 `AUTH_034` · `AUTH_035` · `AUTH_147` · `AUTH_149` · `AUTH_153` · 409 `AUTH_044` · 429 `AUTH_043` + `Retry-After` · 503 `AUTH_013` · `AUTH_039` |
| `GET /api/v1/admin/admins` (#236 PR-B1) | `AdminAuthority.STAFF_READ` | 200 `PageResponse<{memberId, email, name, role, active, deactivatedAt, otpEnrolled, createdAt}>` — 운영자 역할 전체(ADMIN · OWNER · MANAGER · STAFF), 최신순(아이디 내림차순), 이메일 · 이름은 마스킹(아래). `?active=&page=0&size=20` — `active` 없으면 전체. 조회는 감사(`ADMIN_SEARCH`) | 400 `AUTH_133` · `AUTH_134` · `AUTH_198` · 401 `SECURITY_001` · 403 `SECURITY_005` |
| `POST /api/v1/admin/admins` (#193 · #236) | `AdminAuthority.STAFF_MANAGE` | 201 `{memberId}` — 본문 `{email, password, name, role?}`. `role` 은 `OWNER` · `MANAGER` · `STAFF` 중 하나이고 없으면 `OWNER`(발급 플래그를 끈 되돌리기 상태에서는 이행 전과 같은 `ADMIN`, #236 PR-2). 행위자는 DB 로 다시 판정한다 — 역할이 없으면 활성 대표 관리자만, 역할이 있으면 그 역할을 줄 수 있는 행위자만(403 `AUTH_046`). 비밀번호는 응답에 없다. 고객 이메일은 승격하지 않는다 | 400 `AUTH_130` · `AUTH_131` · `AUTH_132` · `AUTH_140`~`144` · `AUTH_159` · 403 `AUTH_046` · 409 `AUTH_002` · `AUTH_049` · 401 `SECURITY_001` · 403 `SECURITY_005` |
| `PATCH /api/v1/admin/admins/{memberId}/role` (#236 PR-B1) | `AdminAuthority.STAFF_MANAGE` | 200 `dataBody: null` — 본문 `{role}`(`OWNER` · `MANAGER` · `STAFF`). 활성 운영자만. 같은 역할이어도 200 이고 컷오프를 다시 쓴다(대상 재로그인 필요). 옛 access 토큰은 게이트웨이 컷오프 — 다시 로그인하면 새 역할 | 400 `AUTH_047` · `AUTH_146` · `AUTH_159` · 403 `AUTH_046` · `SECURITY_005` · 404 `AUTH_033` · 409 `AUTH_048` · `AUTH_049` · 503 `AUTH_013` |
| `PATCH /api/v1/admin/admins/{memberId}/status` (#236 PR-B1) | `AdminAuthority.STAFF_MANAGE` | 200 `dataBody: null` — 본문 `{active}`. `false` 면 끄고(옛 access 토큰 컷오프), `true` 면 다시 켠다(컷오프 없음, 끄기 전 비밀번호 · OTP 그대로). 같은 상태여도 200 | 400 `AUTH_047` · `AUTH_146` · `AUTH_160` · 403 `AUTH_046` · `SECURITY_005` · 404 `AUTH_033` · 409 `AUTH_031` · 503 `AUTH_013` |
| `PATCH /api/v1/admin/admins/{memberId}` (#193, **deprecated** — `/status` 로 옮긴다, #237 뒤 제거) | `AdminAuthority.STAFF_MANAGE` | 200 `dataBody: null` — 본문 없음. 활성 운영자 계정(ADMIN · OWNER · MANAGER · STAFF)을 끈다. 본인도 끈다(그때는 지금 토큰도 막는다). 대표 관리자(ADMIN · OWNER) 중 마지막 한 명은 거절. 대표 관리자 계정은 대표 관리자만 끈다. 옛 access 토큰은 게이트웨이 컷오프 | 404 `AUTH_033` · 409 `AUTH_031` · 403 `AUTH_046` · `SECURITY_005` · 400 `AUTH_146` · 503 `AUTH_013` |
| `PATCH /api/v1/admin/me/password` (#193) | `AdminAuthority.OPERATOR` | 200 `dataBody: null` — 본문 `{currentPassword, newPassword}`. 본인만. 바꾼 뒤 다시 로그인 | 400 `AUTH_032` · `AUTH_141` · `AUTH_142` · `AUTH_145` · 503 `AUTH_013` |
| `GET /api/v1/admin/me/otp` (#238) | `AdminAuthority.OPERATOR` | 200 `{enrolled, confirmedAt, remainingRecoveryCodes}` — `confirmedAt` 은 미등록이면 null. 확인 전 진행 중 등록은 `enrolled=false` | 401 `SECURITY_001` · 403 `SECURITY_005` |
| `POST /api/v1/admin/me/otp/enrollment` (#238) | `AdminAuthority.OPERATOR` | 200 `{secret, otpauthUri, expiresAt}` · `Cache-Control: no-store` — 본문 없음. 비밀은 이번 한 번만. 다시 부르면 이전 진행 중 등록은 버려진다 | 409 `AUTH_037` · 404 `AUTH_033` · 503 `AUTH_013` · `AUTH_039` |
| `POST /api/v1/admin/me/otp` (#238) | `AdminAuthority.OPERATOR` | 201 `{recoveryCodes: [8개 xxxxx-xxxxx]}` · `no-store` — 본문 `{currentPassword, code}`(code 는 6자리). 복구 코드 원문은 이번 한 번만 | 400 `AUTH_038` · `AUTH_032` · `AUTH_035` · `AUTH_145` · `AUTH_147` · `AUTH_148` · 404 `AUTH_033` · 409 `AUTH_037` · `AUTH_044` · 429 `AUTH_043` + `Retry-After` · 503 `AUTH_013` · `AUTH_039` |
| `POST /api/v1/admin/me/otp/deactivation` (#238) | `AdminAuthority.OPERATOR` | 200 `dataBody: null` — 본문 `{currentPassword, code}`(code 는 6자리 또는 복구 코드). 자격 · 복구 코드를 모두 지운다 | 404 `AUTH_036` · `AUTH_033` · 400 `AUTH_032` · `AUTH_035` · `AUTH_145` · `AUTH_147` · `AUTH_149` · 409 `AUTH_044` · 429 `AUTH_043` + `Retry-After` · 503 `AUTH_013` · `AUTH_039` |
| `POST /api/v1/admin/me/otp/recovery-codes` (#238) | `AdminAuthority.OPERATOR` | 200 `{recoveryCodes}` · `no-store` — 본문은 해제와 같다. 이전 코드는 모두 무효 | 해제와 같다 |
| `POST /api/v1/admin/admins/{memberId}/otp/recovery` (#238 PR-C) | `AdminAuthority.SECURITY_MANAGE` | 200 `{recoveryCodes: [8개 xxxxx-xxxxx]}` · `no-store` — 본문 `{currentPassword, code}`는 **행위자 본인**의 재인증. 다른 활성 운영자의 OTP 비밀·자격 ID·복구 코드를 교체하고 새 코드 원문은 이 응답에서만 준다 | 403 `SECURITY_005` · 400 `AUTH_032` · `AUTH_035` · `AUTH_045` · `AUTH_145` · `AUTH_146` · `AUTH_147` · `AUTH_149` · 404 `AUTH_033` · `AUTH_036` · 409 `AUTH_044` · 429 `AUTH_043` + `Retry-After` · 503 `AUTH_013` · `AUTH_039` |
| `GET /api/v1/admin/members` (#6) | `AdminAuthority.CS_READ` | 200 `PageResponse<{memberId, email, name, phone, role, createdAt, withdrawnAt}>` — 개인정보는 마스킹(아래). `?page=0&size=20&role=` | 400 `AUTH_133` · `AUTH_134` · `AUTH_198` · 401 `SECURITY_001` · 403 `SECURITY_005` |
| `GET /api/v1/admin/audit-logs` (#192 · #286 · #322) | `AdminAuthority.SECURITY_READ` | 200 `PageResponse<{auditLogId, action, actorMemberId, actorDisplayName, target, targetDisplayName, result, createdAt}>` — 최신순(아래). `?action=&actorMemberId=&target=&result=&page=0&size=20` | 400 `AUTH_133` · `AUTH_134` · `AUTH_135` · `AUTH_136` · `AUTH_198` · 401 `SECURITY_001` · 403 `SECURITY_005` |

토큰 쌍 (로그인 · 재발급 공통, #4 결정 1 — 전달은 응답 본문이고 쿠키는 BFF 가 만든다)

| 필드 | 타입 | 값 |
|------|------|-----|
| `accessToken` | `string` | access 토큰(JWT, `security-guide.md` §2) |
| `accessTokenExpiresIn` | `number` | access 토큰의 남은 수명(초) — 기본 1800 |
| `refreshToken` | `string` | 불투명 base64url 43자. 재발급할 때마다 새 값이다 |
| `refreshTokenExpiresIn` | `number` | refresh 토큰의 남은 수명(초) — 기본 1209600(14일). 재발급마다 다시 꽉 찬다 |

- 같은 refresh 를 30초 안에 다시 보내면(동시 요청 · 재시도) 새 쌍을 더 준다(토큰당 3개까지). 그 뒤 · 넷째의 재사용은 그 로그인의 토큰을 모두 폐기하고 401 `AUTH_012` 다 (`security-guide.md` §2-3).
- BFF 는 재발급이 4xx(`success=false`)면 쿠키를 지우고 로그인으로, 503 이면 쿠키를 둔다(§2-1 표).

오류 코드의 정본은 `MemberErrorCode` · `MemberValidationMessage` 다. 접두어는 서비스 단위 `AUTH_` 이고, 001~009 는 회원 · 로그인, 010~ 은 토큰,
030~ 은 관리자(#6), 040~049 는 시도 제한(#66)이다. 필드 검증은 101~ 이 고객, 130~ 이 관리자다 — 진입 DTO 를 공유하지 않으므로 같은 뜻이어도 코드를 따로 둔다.

| 코드 | HTTP | 뜻 |
|------|------|----|
| `AUTH_001` | 400 | 로그인 실패 — 이메일 없음 · 비밀번호 틀림 · 관리자 계정을 구분하지 않는다. 401 은 토큰 거절에만 쓴다 (#4 결정 5, 로그인은 A3) |
| `AUTH_002` | 409 | 이미 가입된 이메일. 사전 조회를 함께 지난 동시 가입은 유니크 키(`uk_member_email`) 위반을 같은 코드로 바꾼다. 계정 존재를 드러내는 것은 감수한 위험이다 (`security-guide.md` §10) |
| `AUTH_003` | 404 | 토큰은 유효하지만 회원이 없다 |
| `AUTH_004` | 409 | 같은 회원을 다른 요청이 먼저 고쳤다(낙관적 락 — 마케팅 동의만 바꿔도 회원 버전이 오른다). 다시 조회한 뒤 보낸다 |
| `AUTH_010` | 401 | refresh 토큰이 없거나 발급 모양(base64url 43자)이 아니다 — 저장소를 보기 전에 거절한다. 필드 검증(400)을 따로 두지 않는다 |
| `AUTH_011` | 401 | refresh 토큰 무효 — 만료 · 로그아웃 · 폐기 · 회원 없음 · 로그인 절대 수명(최초 로그인부터, 기본 30일 `auth.token.refresh-family-max-lifetime`) 초과 · 저장값 손상을 구분하지 않는다 (손상은 서버 warn 로그로만 나눈다) |
| `AUTH_012` | 401 | refresh 토큰 재사용 감지 — 이미 회전한 토큰이 유예(30초) 밖에서 다시 왔거나 유예 안 형제가 3개를 넘었거나, 저장된 회전 시각이 손상(정수 아님 · 지금 + 60초보다 미래)이다. 그 로그인(family)의 토큰을 모두 폐기했다 |
| `AUTH_013` | 503 | 토큰 · 시도 계수 저장소(Redis) 장애 — 로그인 · 관리자 로그인 · 재발급 · 로그아웃. 로그인 상태(쿠키)는 그대로 두고 다시 시도한다. 회원가입은 계수기 장애에도 이 코드를 내지 않는다(fail-open) |
| `AUTH_020` | 404 | 배송지가 없거나 다른 회원의 것이다 — 둘을 구분하지 않는다(§2-2, 존재를 숨긴다) |
| `AUTH_021` | 409 | 배송지 회원당 상한(`auth.shipping-address.max-per-member`, 기본 20)에 닿았다. 요청 값은 맞고 주소록 상태가 막으므로 400 이 아니라 409 다 |
| `AUTH_022` | 409 | 같은 배송지를 다른 요청이 먼저 고쳤거나 지웠다(낙관적 락), 또는 기본 배송지 유니크 키 위반. 다시 조회한 뒤 보낸다 |
| `AUTH_023` | 409 | 같은 회원의 다른 배송지 쓰기가 회원 잠금을 쥐고 있어 5초(트랜잭션 시간 상한) 안에 끝나지 않았다. 그 회원 요청끼리 겹친 것이라 503 이 아니다 |
| `AUTH_030` | 400 | 관리자 로그인 실패 (#6) — 이메일 없음 · 비밀번호 틀림 · 고객 계정을 구분하지 않는다. 문구는 `AUTH_001` 과 같다 (`security-guide.md` §11-1) |
| `AUTH_034~039` | 400 · 404 · 409 · 503 | 관리자 OTP (#238) — 034 로그인 2단계 챌린지 없음(만료 · 이미 씀 · 모양 오류 · 그 사이 관리자 비활성화 · OTP 해제 · 비밀번호 변경, 400 — 1단계부터 다시) · 035 OTP · 복구 코드 틀림 또는 이미 씀(400) · 036 OTP 미등록(404) · 037 이미 등록(409) · 038 진행 중인 등록 없음(400) · 039 OTP 비밀을 읽을 수 없음(암호화 키 없음 · 손상, 503). 본인 OTP API 는 PR-A2, 로그인 2단계(`POST /api/v1/auth/admin/login/otp`)는 PR-B 다. 응답은 비밀번호(`AUTH_032`)와 코드(`AUTH_035`) 중 어느 쪽이 틀렸는지만 나누고, 코드가 틀렸는지 · 이미 썼는지 · 형식이 다른지는 나누지 않는다 |
| `AUTH_040` | 429 + `Retry-After` | 로그인 시도 초과 (#66) — 고객 · 관리자 로그인. 같은 이메일(정규화)의 시도가 창(기본 15분)의 허용 횟수(기본 5회)를 넘었다. 비밀번호가 맞아도 거절하고, 계정이 있든 없든 같은 본문 · 헤더다. 관리자 로그인은 성공한 시도도 창에서 지우지 않는다. `Retry-After` 초 뒤 다시 허용한다 (`security-guide.md` §12) |
| `AUTH_041` | 429 + `Retry-After` | 회원가입 시도 초과 (#66) — 같은 이메일의 가입 시도가 창(기본 10분)의 허용 횟수(기본 5회)를 넘었다. 가입된 이메일이든 아니든 같다 |
| `AUTH_043` | 429 + `Retry-After` | 관리자 OTP 코드 시도 초과 (#238) — 본인 등록 확인 · 해제 · 복구 코드 재발급(PR-A2), 로그인 2단계(PR-B), 동료 OTP 복구(PR-C)가 각각 창(기본 15분, 5회)을 센다. 동료 복구는 행위자 memberId 기준으로 별도 창을 쓰고 성공해도 지우지 않는다. 재인증은 비밀번호가 틀린 시도도 센다. 코드가 맞아도 초과하면 거절하며 `auth.login-guard.enabled=false` 여도 켜져 있다 |
| `AUTH_044` | 409 | 관리자 OTP 쓰기 잠금 대기 초과 (#238) — 등록 확인 · 복구 코드 재발급 · 해제 · 로그인 2단계 · 동료 OTP 복구가 겹쳐 자격 행 잠금을 대기 상한(2초) 안에 얻지 못했다. 트랜잭션이 롤백돼 코드는 소비되지 않는다. 등록 확인 · 재발급 · 해제 · 동료 복구는 잠시 뒤 같은 요청을 다시 보낼 수 있다. **로그인 2단계는 챌린지가 이미 소비됐으므로 1단계부터 다시 시작한다** |
| `AUTH_045` | 400 | 동료 OTP 복구 API 에 자기 memberId 를 대상으로 넣었다. 본인 해제·재발급은 `/api/v1/admin/me/otp/**` 를 쓴다 |
| `AUTH_046` | 403 | 운영자 계정 관리 권한 밖 (#236) — 대표 관리자(ADMIN · OWNER) 계정의 역할 · 상태를 대표 관리자가 아닌 행위자가 바꾸려 했거나, 줄 수 없는 역할(대표 관리자가 아닌 행위자의 OWNER 부여 · 자기보다 높은 역할)이다. 문구 "이 계정을 관리할 권한이 없습니다."(PR-B1 에서 "…비활성화할 권한이…" 에서 넓혔다) |
| `AUTH_047` | 400 | 역할 · 상태 변경의 대상이 본인이다 (#236 PR-B1). 문구 "본인 계정의 역할·상태는 다른 대표 관리자에게 요청해 주세요." |
| `AUTH_048` | 409 | 마지막 활성 대표 관리자(ADMIN · OWNER)를 매니저 · 스태프로 내리려 했다 (#236 PR-B1). 비활성화의 `AUTH_031` 과 같은 가드다 |
| `AUTH_049` | 409 | 역할 나누기(새 역할 발급 · 역할 변경)가 꺼져 있다 — `auth.operator-roles.issuance-enabled=false`(되돌리기 상태 — 기본은 `true`, #236 PR-2). 문구 "역할 나누기는 아직 준비 중입니다." |
| `AUTH_065` | 503 | 탈퇴 가능 여부를 확인할 수 없다 (#884, 미리보기와 실행) — order-service 주문 · 클레임 관측의 타임아웃 · 연결 실패 · 서킷 오픈 · 5xx · 모든 4xx(401 · 403 · 400 · 404 포함) · 실패 봉투 · 응답 계약 위반을 구분하지 않는다(서버 warn 로그로만 나눈다). 관측 불가를 0 건 · `withdrawable=true` 로 바꾸지 않는다. 문구 "지금은 탈퇴 가능 여부를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요." |
| `AUTH_066~069` | 400 · 429 + `Retry-After` · 503 · 409 | 고객 비밀번호 재설정 (#1879) — 066 링크를 쓸 수 없음(만료 · 위조 · 재사용 · 운영자 링크 · 회원 상태나 비밀번호 변경을 구분하지 않는다) · 067 요청 또는 사용 횟수 초과 · 068 기능 꺼짐 · 069 같은 회원의 다른 변경을 5초 넘게 기다림(링크는 소진됐으므로 새 링크를 요청한다). 소셜 전용 계정(#1894)의 링크도 066 이다 |
| `AUTH_070` | 409 | 간편 로그인 전용 계정에서는 쓸 수 없는 기능이다 (#1894) — 지금은 소셜 연결의 시작 · 완료 · 해제다. 로그인한 본인에게만 답하고, 재설정 · 비밀번호 로그인은 이 코드로 계정 종류를 드러내지 않는다. 문구 "간편 로그인 전용 계정에서는 사용할 수 없습니다." |
| `AUTH_071` | 503 | 회원 탈퇴가 꺼져 있다 (#884 BE-3b). 인가와 요청 형식 검증만 거친 뒤, DB · Redis · 주문을 보지 않고 답한다. 문구 "지금은 회원 탈퇴를 사용할 수 없습니다. 고객센터로 문의해 주세요." |
| `AUTH_072` | 409 | 끝나지 않은 주문 · 취소 · 반품 · 환불이 있어 탈퇴할 수 없다. 사유는 싣지 않는다 — 미리보기를 다시 불러 보여 준다 |
| `AUTH_073` | 400 | 간편 로그인 전용 회원이 최근 로그인을 증명하지 못했다 — refresh 가 없음 · 모양 오류 · 남의 것 · 이미 회전함 · 최초 로그인이 10분을 넘음을 구분하지 않는다. 다시 로그인한 뒤 바로 시도한다 |
| `AUTH_074` | 409 | 같은 회원의 다른 변경과 겹쳐 잠금 대기 · 교착 · 5초 상한에 걸렸다. 되돌려졌으므로 다시 보내도 된다. 결과를 알 수 없는 커밋 실패는 `AUTH_075` 다 |
| `AUTH_075` | 500 | 커밋하는 중에 실패해 탈퇴했는지 알 수 없다 (#884). 다시 로그인해 확인하게 안내한다 |
| `AUTH_079` | 400 | 가입 코드가 틀렸거나, 만료·교체·소비됐거나, 아직 발송 확인이 끝나지 않았다. 코드 상태를 응답에서 구분하지 않는다 |
| `AUTH_080` | 400 | 가입 증표가 없거나 형식·주소가 맞지 않거나, 만료·소비됐다. 가입 폼의 인증 완료를 지우고 다시 인증한다 |
| `AUTH_081` | 503 | 가입 이메일 인증이 준비되지 않았다. 기능이 꺼져 있거나, 게이트웨이 주체 식별자를 확인할 수 없다 |
| `AUTH_100` | 400 | 깨진 JSON · 본문 없음 · 타입 불일치 (필드는 `fieldErrors` 로 밝힌다) |
| `AUTH_101~115` | 400 | 필드별 검증 — 이메일 101~103 · 비밀번호 104~106 · 이름 107 · 108 · 114 · 전화 109 · 동의 110~113 · 수정 칸 없음 115. 로그인은 같은 뜻의 101 · 102 · 104 만 본다(비밀번호 형식은 보지 않는다 — 틀리면 `AUTH_001`) |
| `AUTH_116~119` | — | 예약 없음 (비워 둔다) |
| `AUTH_120~129` | 400 | 배송지 검증 — 별칭 120 · 받는 사람 121 · 연락처 122 · 123(형식) · 국가 124 · 우편번호 125(KR 필수) · 126(형식) · 주소 127 · 길이 128 · 해외 도시 129 |
| `AUTH_130~153` | 400 | 관리자 · 표시 이름 · 운영자 계정 · OTP 필드 검증 (#6 · #286 · #322 · #193 · #238) — 관리자 로그인 이메일 필수 130 · 254자 131 · 비밀번호 필수 132, 어드민 목록 `page` 133 · `size` 134, 감사 로그 `actorMemberId` 135 · `target` 136, 표시 이름 `ids` 137 · 100개 138 · 양수 139, 운영자 추가 이메일 형식 140 · 비밀번호 10~64자 141 · 비밀번호 형식 142 · 이름 필수 143 · 이름 길이 144 · 현재 비밀번호 필수 145 · 관리자 아이디 양수 146, OTP 코드 필수 147 · 등록 확인 6자리 148 · 해제 · 재발급 · 로그인 2단계 6자리 또는 복구 코드(32자 이하) 149. 로그인 2단계 `challengeToken` 필수는 소셜(150~152) 다음의 153 이다 |
| `AUTH_159` · `AUTH_160` | 400 | 운영자 계정 (#236 PR-B1) — 159 역할이 없거나 `OWNER` · `MANAGER` · `STAFF` 가 아니다(운영자 추가의 선택 `role` 도 같다, `ADMIN` · `CUSTOMER` · 소문자 거절) · 160 사용 여부(`active`) 없음. 154~158 은 마케팅 동의 · 알림 수신자 internal 조회가 쓴다 |
| `AUTH_162~165` | 400 | 광고성 정보 수신 동의 (#230 C2) — 162 야간 수신 동의 여부 없음 · 163 마케팅 동의 없이 야간 수신 선택, 재확인 대상 internal 조회의 164 `afterMemberId` 음수 · 165 `size` 1~100 밖 |
| `AUTH_166` | 400 | 고객 비밀번호 재설정(#1879)의 `token` 없음 |
| `AUTH_167` | 400 | 가입 코드 누락 또는 6자리 숫자 문자열 형식 오류 |
| `AUTH_198` · `AUTH_199` | 400 | 파라미터 타입 불일치(`page=x` · 없는 `role`) · 필수 파라미터 누락 |

코드 대역 — 회원 `001~009` · 토큰 `010~019` · 배송지 `020~029` · 관리자(#6) `030~033` · 관리자 OTP(#238) `034~039` · 시도 제한(#66) `040~049`(OTP 시도 `043` · OTP 잠금 대기 `044` — `045` 동료 OTP 본인 대상 · `046~049` 운영자 계정 관리(#236)는 관리자 대역이 차서 이 대역 끝을 빌려 쓴다), 검증은 회원 `101~115` · 배송지 `120~129` · 관리자(#6) `130~` 이다.
`050~057` 은 소셜 로그인, `058~060` 은 소셜 계정 연결 · 해제(#355 · #1895)와 탈퇴의 비밀번호 재확인, `061~064` 는 운영자 비밀번호 재설정, `065` · `071~075` 는 회원 탈퇴(#884 — 정본은 `MemberErrorCode` 가 아니라 `WithdrawalErrorCode`), `066~069` 는 고객 비밀번호 재설정(#1879), `070` 은 소셜 전용 계정(#1894)이다.
`AUTH_042` 는 BCrypt 동시 실행 상한(bulkhead, 503)용으로 남겨 둔다(아직 없다).
시도 제한 429 는 `Retry-After`(초, `max(1, ceil(남은 ms / 1000))`)를 싣는다 — 게이트웨이 `GATEWAY_006` 과 같은 모양이다. BFF 는 이 헤더를 클라이언트로 중계한다.
요청 검증 예외(본문 · 파라미터 · 타입)는 컨텍스트와 무관하게 `MemberExceptionHandler` 하나가 서비스 공용으로 봉투를 만든다 — 메시지가 코드를 싣고 오므로 컨텍스트를 몰라도 된다.
다른 컨텍스트의 advice(`ShippingAddressExceptionHandler` · `WithdrawalExceptionHandler`)는 자기 도메인 예외만 잡고 `@Order` 로 앞에 선다. 같은 예외를 두 advice 가 다투지 않는다.

탈퇴 가능 여부 미리보기 (#884 BE-3a, 판정 정본은 [회원 탈퇴 관측 설계](member-withdrawal-evidence.md#be-3a-구현-탈퇴-가능-여부-미리보기))

- 원격 호출 전에 DB 로 회원을 읽어 활성 고객(`isActiveCustomer()`)이어야 한다. 없거나 · 탈퇴했거나 · 운영자면 404 `AUTH_003` 이고 order-service 를 부르지 않는다.
- order-service 회원 범위 관측(§1-5e)으로 판정한다. `blockers[].reason` 은 enum metadata(`coding-conventions.md` §11)이고, `blockers` 는 0 건이 아닌 사유만 이 순서다 — `ORDER_IN_PROGRESS`(종결 · 배송 완료 밖의 주문 수, 모르는 상태 포함) · `ORDER_AWAITING_PURCHASE_CONFIRMATION`(배송 완료 주문 수, `auth.withdrawal.block-delivered-orders` 기본 켬일 때만) · `CLAIM_IN_PROGRESS`(접수 · 승인과 모르는 상태 · 유형의 클레임 수) · `REFUND_UNRESOLVED`(환불 실패 클레임 수, 실패 분류 무관). `withdrawable` 은 `blockers` 가 비었을 때만 `true` 다. `count` 는 숫자다(아이디가 아니다).
  `reason.name` · `reason.description` 은 고객 화면 문구(한국어, 정본 `WithdrawalBlocker`)다 — 화면 분기는 `reason.code` 로 한다. 다른 마이페이지 API(주문 · 배송)처럼 언어별 번역은 없다.
- `enabled` 는 이 환경에서 탈퇴 실행이 켜져 있는지다(`AUTH_WITHDRAWAL_ENABLED`, #1934). `withdrawable` 과 별개다 — 꺼져 있어도 `withdrawable` · `blockers` 는 똑같이 판정하고, `withdrawable=true` 여도 `enabled=false` 면 실행은 503 `AUTH_071` 이다. 화면은 둘 다 `true` 일 때만 탈퇴를 받는다.
- `socialProviders` 는 연결된 간편 로그인 제공자 이름을 제공자 순서로 낸다. 소셜 계정 목록 API(`/social-accounts`)의 `providers` 와 같은 소문자 표기(`kakao` · `naver`)다.
- 결제 원장(payment-service)은 아직 보지 않는다. 탈퇴 실행(BE-3b)은 이 판정을 다시 한다 — 미리보기 결과를 실행 허가로 쓰지 않는다.

회원 탈퇴 실행 (#884 BE-3b, 처리 순서 · 익명화 값 · 남는 위험은 [회원 탈퇴 관측 설계](member-withdrawal-evidence.md#be-3b-구현-탈퇴-실행))

| 요청 필드 | 필요한 계정 | 규칙 |
|---|---|---|
| `currentPassword` | 비밀번호를 쓰는 계정 | 64자를 넘으면 400 `AUTH_105`(필드 오류). 비었거나 틀리면 400 `AUTH_058` 이고, 빈 값은 시도로 세지 않는다. 로그인과 같은 시도 창을 쓴다 |
| `refreshToken` | 간편 로그인 전용 계정 | 최초 로그인이 10분(`auth.withdrawal.recent-login-window`, 상한 1시간)을 넘었거나 확인할 수 없으면 400 `AUTH_073`. 비밀번호 계정은 보내지 않아도 된다. 보내면 지금 기기의 로그인도 바로 지운다 |

- 계정 종류는 소셜 계정 목록 API 의 `passwordEnabled` 로 가린다. `refreshToken` 은 브라우저가 모르므로 BFF 가 쿠키에서 꺼내 넣는다. 재발급으로 받은 새 refresh 여도 **최초 로그인 시각**으로 판정한다.
- `withdrawnAt` 은 ISO-8601 UTC 다. 응답에 개인정보나 새 토큰은 없다.
- "이미 탈퇴함" 을 200 으로 답하지 않는다. 제출한 뒤 응답을 받지 못했거나 401(게이트웨이 `SECURITY_004` · `AUTH_011`) · `AUTH_003` · 500(`AUTH_075`)을 받으면 이미 탈퇴했을 수 있다. `AUTH_011` 은 탈퇴의 증거가 아니다 — 로그인 폐기가 커밋보다 먼저라, 커밋에 실패해 탈퇴하지 않은 회원도 받는다. 화면은 실패로도 성공으로도 단정하지 않는다. 간편 로그인 회원은 이미 탈퇴했다면 다시 로그인할 때 새 가입으로 이어진다.
- `AUTH_013` 은 저장소 장애다. 회원은 그대로지만 로그인은 끊겼을 수 있다. `AUTH_004` 는 확인하는 사이 계정 종류가 바뀐 것이다.
- `AUTH_060` 의 서버 문구는 계정 연결 기준이라 화면이 코드로 문구를 따로 둔다.
- 켜기 전 조건은 `deploy-guide.md` §4-1 "회원 탈퇴 스위치", 점검 SQL 은 아래 "#884 회원 탈퇴 켜기 전 점검" 이 정본이다.

입력 규칙

- **이메일** — 254자 이하, 도메인에 점이 있는 형식. 앞뒤를 포함해 공백이 있으면 거절한다(103 — 프론트가 trim 해서 보낸다).
  소문자로 바꿔 저장 · 조회하므로(`Member.normalizeEmail`) 대소문자만 다른 이메일은 같은 회원이다. DB 도 `ck_member_email_normalized`(`email = lower(email)`)로 강제한다.
  가입에서 길이는 원문과 정규화(앞뒤 공백 제거 · 소문자 — `Member.canonicalEmail`) 뒤 모두 254자 이하다. `İ`(U+0130)처럼 소문자로 바꾸면 길어지는 글자 때문에
  정규화 뒤에만 넘는 값도 102 다(`@ValidNormalizedEmailLength`, #233 — 이전에는 500 이었다). 로그인은 같은 값을 "없는 회원"(`AUTH_001` · `AUTH_030`)으로 끝낸다(#66).
- **비밀번호** — 8~64자, 영문 · 숫자를 1자 이상씩 포함하고 공백 없는 ASCII 출력 문자(영문 · 숫자 · 특수문자)만. ASCII 로 묶는 이유는 BCrypt 가
  72바이트까지만 쓰기 때문이다(64자 ASCII = 64바이트). 저장은 `BCryptPasswordEncoder`(강도 10) 해시뿐이고 원문 · 해시를 로그 · 응답에 싣지 않는다.
- **이름** — 1~50자, 앞뒤 공백을 지우고 저장한다. 공백만인 값은 가입에서는 필수 누락(107), 내 정보 수정에서는 114 다 —
  가입은 필수 칸이라 `@NotBlank` 로, 수정은 선택 칸이라 "보냈다면 공백만은 안 된다" 로 검사한다.
  "공백" 은 도메인이 지우는 `String#strip()` 과 같은 `Character.isWhitespace` 다 — 전각 공백(U+3000)만인 값도 400 이다(#155, 수정 쪽 정규식이 ASCII 공백만 봐 500 이었다).
- **전화번호** — 선택. 국내 휴대폰(`01012345678` · `010-1234-5678`)을 받고 숫자만 저장한다. 가입에서 빈 문자열은 109 다.
  내 정보 수정에서는 빈 문자열(`""`)만 "지우기" 이고, 공백만 있는 값은 109 다. 해외 번호는 영문 스토어 회원가입에서 넓힌다.
- 저장된 값은 검증 없이 읽는다(`Member.restore`) — 이관(#19) 데이터가 지금 규칙 밖이어도 조회 · 로그인은 된다. 규칙은 가입 · 수정 때 바꾸는 칸에만 건다.
- **동의** — 가입 때 `agreements.{termsOfService, privacyPolicy, marketing}` 세 칸을 모두 보낸다. 앞의 둘은 `true` 여야 한다.
  세 칸 모두 동의 이력(`member_agreement`, 추가만 한다)에 한 줄씩 남고 약관 버전은 서버 설정 `auth.agreement.versions.*` 다 — 클라이언트가 보내지 않는다.
  마케팅 현재 상태는 그 회원의 가장 최근 마케팅 행이고, 내 정보 수정에서 값이 바뀔 때만 한 줄 더한다.
- 역할은 요청으로 받지 않는다. 가입은 언제나 `CUSTOMER` 다. 관리자 계정은 같은 `member` 테이블에 `role=ADMIN` 으로 따로 만든다(#6).
  관리자 로그인은 운영자 역할 전체(`ADMIN` · `OWNER` · `MANAGER` · `STAFF`)를 받지만, 역할 없는 운영자 추가 · 시드는 대표(`OWNER`)로 만든다 — 발급 플래그를 끄면 이행 전과 같은 `ADMIN` 이다(#236 PR-2). 기존 `ADMIN` 은 `OWNER` 와 같은 권한이다.

관리자 본인 OTP (#238 PR-A2) — `/api/v1/admin/me/otp/**`

- 행위자는 access 토큰의 memberId 뿐이다. 다른 관리자의 OTP 는 다루지 않는다(동료 초기화는 PR-C). 등록 여부는 관리자별 선택이다(강제는 #236).
- 흐름: 등록 시작(`…/enrollment`) → 인증 앱에 `otpauthUri`(QR 은 FE 가 그린다) 또는 `secret` 입력 → `expiresAt`(기본 15분) 안에 등록 확인(`POST …/otp`) → 복구 코드 8개를 받아 보관.
  `otpauthUri` 는 `otpauth://totp/{issuer}:{관리자 이메일}?secret=..&issuer=..&algorithm=SHA1&digits=6&period=30` 이고 라벨 · issuer 는 퍼센트 인코딩한다.
  이메일은 이 응답에만 있고 저장 · 로그 · 감사에 남지 않는다. 비밀 · 복구 코드를 싣는 응답은 `Cache-Control: no-store` 다 — BFF 도 저장 · 로그하지 않는다.
  등록 시작을 다시 부르면 이전 진행 중 등록이 버려진다 — access 토큰 보유자가 진행 중 등록을 방해할 수는 있으나, 확인에 비밀번호가 필요해 탈취로 이어지지 않는다.
- 확인 · 해제 · 재발급은 **현재 비밀번호 + 코드** 재인증이다 — access 토큰만 훔친 사람이 OTP 를 걸어 진짜 관리자를 잠그거나 해제하지 못하게.
  확인의 `code` 는 6자리 숫자만(148), 해제 · 재발급의 `code` 는 6자리 또는 복구 코드(`xxxxx-xxxxx`, 소문자 · 하이픈 생략 · 앞뒤 공백 허용, 149)다.
  같은 TOTP(같은 30초 step)와 쓴 복구 코드는 다시 쓸 수 없다(`AUTH_035`). 코드 소비와 해제 · 교체는 한 트랜잭션이라 한쪽만 반영되지 않는다.
- 요청마다 먼저 시도 1회를 센다(`AUTH_043`, `security-guide.md` §14-1 `ADMIN_OTP`). 성공하면 창을 비운다. 로그인 2단계와는 창이 따로다.
- 해제는 `DELETE` 가 아니라 `POST …/otp/deactivation` 이다 — 재인증 본문이 필요한데 `DELETE` 본문은 HTTP 의미가 정해져 있지 않아 프록시 · 클라이언트가 버릴 수 있다.
  동사 대신 명사 리소스로 둔다(§1-1 `cancellation` 과 같다).
- 감사: 등록 확인 `ADMIN_OTP_ENROLL` · 해제 `ADMIN_OTP_DISABLE` · 재발급 `ADMIN_OTP_RECOVERY_REGENERATE`(성공 · 실패. 판정 전 실패 — 시도 제한 429 · 계수기 장애 503 — 는 남기지 않는다). 등록 시작은 남기지 않는다.

관리자 로그인 2단계 (#238 PR-B) — `POST /api/v1/auth/admin/login` → `POST /api/v1/auth/admin/login/otp`

- OTP 를 등록한 관리자는 **비밀번호만으로 토큰을 받지 못한다.** 1단계가 비밀번호를 확인하면 200 으로 `otpRequired=true` · `challengeToken`(base64url 43자) ·
  `challengeExpiresIn`(초, 기본 300)만 주고 `accessToken` · `accessTokenExpiresIn` 은 null 이다. 2단계가 `{challengeToken, code}` 를 받아 토큰을 준다(응답 모양은 1단계 미등록과 같다).
  OTP 미등록 관리자의 1단계는 지금과 같다(토큰 + `otpRequired=false`, 챌린지 두 칸 null) — 하위 호환. 등록 여부 판정은 비밀번호 확인 뒤라 틀린 비밀번호의 응답은 그대로 `AUTH_030` 하나다.
- `code` 는 인증 앱의 6자리 또는 복구 코드(`xxxxx-xxxxx`, 소문자 · 하이픈 생략 · 앞뒤 공백 허용)다(149). 같은 TOTP(같은 30초 step)와 쓴 복구 코드는 다시 쓸 수 없다(`AUTH_035`).
  복구 코드로 로그인하면 그 코드는 소비된다 — 남은 수는 `GET /api/v1/admin/me/otp` 의 `remainingRecoveryCodes` 다.
- 챌린지는 관리자 한 명에 묶인 1회용이다. 코드가 틀려도(`AUTH_035`) **TTL 안에서는 같은 챌린지로 다시 시도한다** — 오타마다 비밀번호를 다시 받지 않는다.
  2단계 access 의 `iat` 는 1단계 회원 조회 전 챌린지 발급 시각이고 `exp` 는 실제 발급 시각 기준이다. 비밀번호 변경·비활성화가 두 단계 사이 또는 토큰 서명 중에 완료돼도 이전 자격에서 시작한 토큰은 컷오프로 끊긴다.
  성공하면 소비돼 다시 쓰면 `AUTH_034` 다. 없음 · 만료 · 이미 씀 · 모양 오류 · 그 사이 계정 비활성화 · OTP 해제 · 비밀번호 변경 후 옛 챌린지는 모두 `AUTH_034` 이고 1단계부터 다시 한다.
- 시도 제한은 관리자 memberId 단위로 재인증과 **다른 창**이다(`AUTH_043` + `Retry-After`, 5회/15분, `security-guide.md` §14-1 `ADMIN_OTP_LOGIN`). 성공해도 창을 지우지 않는다.
- 같은 챌린지를 동시에 보내면 한쪽만 토큰을 받는다(진 쪽은 `AUTH_034`). 코드 확인 뒤 챌린지 GETDEL 이 성공한 요청만 코드를 소비한다. 같은 관리자의 다른 OTP 쓰기와 겹치면 `AUTH_044` 이며 1단계부터 다시 시작한다.
- 감사: 1단계 비밀번호 통과는 `ADMIN_LOGIN_PASSWORD_VERIFIED` 성공, 2단계 성공은 `ADMIN_LOGIN` 성공이다. 대상 관리자를 안 뒤의 실패는 `ADMIN_LOGIN` 실패(`target=member:<id>`)이고,
  판정 전 실패(챌린지로 대상을 모름 · 429 · 503)는 남기지 않는다. TOTP 였는지 복구 코드였는지는 감사 · 응답에 싣지 않는다.
- **FE(BFF) 계약** — 지금 BFF 는 토큰 없는 200 을 503 으로 본다. 이 PR 뒤에는 1단계 200 의 `otpRequired=true` 를 "OTP 입력 화면으로" 로 읽어야 한다
  (토큰이 없어도 오류가 아니다). `challengeToken` 은 2단계 요청 본문에만 싣는다 — 쿠키 · `localStorage` · URL · 로그 · 분석 이벤트에 남기지 않는다(BFF 메모리 또는
  짧은 서버 세션). `challengeExpiresIn` 이 지나거나 `AUTH_034` 면 로그인 화면으로 돌아간다. `AUTH_035` 는 같은 화면에서 다시 입력, `AUTH_043` 은 `Retry-After` 만큼 막는다.
  2단계 성공 응답은 1단계 미등록 응답과 같아 기존 토큰 처리를 그대로 쓴다. **BFF 가 `otpRequired` 를 처리하기 전에는 OTP 를 등록하지 않는다** — 등록하면 콘솔 로그인은 `BFF_002` 로 실패한다. 그 사이 해제가 필요하면 PR-C 의 동료 초기화 API 또는 `security-guide.md` §14-4 운영 절차를 쓴다.

동료 관리자 OTP 복구 (#238 PR-C) — `POST /api/v1/admin/admins/{memberId}/otp/recovery`

- 보안 관리 권한(`AdminAuthority.SECURITY_MANAGE` — ADMIN · OWNER)이 있는 행위자만 부르고, 대상은 다른 활성 운영자(ADMIN · OWNER · MANAGER · STAFF)다(#236, 본인 대상은 `AUTH_045`, 고객·없는·비활성 운영자는 `AUTH_033`). 행위자는 JWT 의 memberId 이며 요청 본문의 아이디를 믿지 않는다. 행위자 자신의 **현재 비밀번호와 OTP 또는 복구 코드**를 재확인한다. 행위자 또는 대상 중 어느 쪽이든 OTP 미등록이면 `AUTH_036` 이다.
- 행위자의 코드 시도는 전용 `ADMIN_OTP_PEER_RECOVERY` 창에서 5회/15분으로 제한한다(`AUTH_043`, 저장소 장애는 `AUTH_013`). 성공해도 창을 지우지 않는다. 비밀번호·코드 비교와 새 복구 코드 8개의 BCrypt 해시는 DB 트랜잭션 밖에서 한다.
- 한 DB 트랜잭션에서 행위자의 코드를 소비하고, 대상의 **기존 자격 ID와 복구 코드를 폐기**한 뒤 새 자격 ID·알 수 없는 무작위 TOTP 비밀·새 복구 코드를 넣는다. 이전에 확인된 대상 TOTP 증명은 자격 ID가 달라 실패하고, 이전 복구 코드는 삭제돼 실패한다. 새 TOTP 비밀은 어디에도 응답하지 않는다. 대상은 여전히 `enrolled=true`라 비밀번호만으로 로그인할 수 없다.
- 동료는 새 코드 중 하나를 대상에게 안전하게 전달한다. 대상은 비밀번호 + 새 코드로 로그인하고, 다른 코드로 본인 OTP를 해제한 뒤 새 기기에 재등록한다. 첫 로그인에 쓴 코드는 재사용할 수 없으므로 **최소 두 코드**를 전달한다. 원문을 로그·URL·감사·이슈에 남기지 않는다.
- DB 교체 뒤 대상 access 컷오프를 쓴다. Redis 실패면 503이지만 DB 교체와 행위자 코드 소비는 이미 끝났을 수 있다. 동료는 **새 TOTP step 또는 미사용 복구 코드**로 API를 다시 호출해 다시 교체·컷오프하고 **마지막 성공 응답의 코드만** 전달한다. 감사에는 행위자·대상·성공/실패를 남기고 비밀 값은 넣지 않는다.

#### 운영자 비밀번호 재설정 (#589)

두 경로 모두 `Cache-Control: no-store`, 기존 `Response` 봉투와 성공 `dataBody: null`을 사용한다.

| API | 권한·입력 | 성공·오류 계약 |
|---|---|---|
| `POST /api/v1/admin/admins/{memberId}/password-reset-link` | `AdminAuthority.STAFF_MANAGE`, 본문 없음. DB에서도 활성 대표(ADMIN·OWNER) 확인 | 200은 대상 없음·고객·비활성·SMTP/대상별 토큰 저장·폐기 실패에도 같음. 403 `AUTH_046`, 429 `AUTH_062`, 대상 조회 전 Redis 장애만 503 `AUTH_013`; 기능 비활성 503 `AUTH_063` |
| `POST /api/v1/auth/admin/password-reset` | `permitAll()`, `{token, newPassword}`. 토큰은 메일 fragment의 base64url 43자, 비밀번호는 영문·숫자를 포함한 공백 없는 ASCII 10~64자 | 200 후 다시 로그인. 400 `AUTH_061`(만료·위조·재사용·상태·버전 변경 동일), 검증 오류, 409 `AUTH_064`(잠금 경합·새 링크 필요), 429 `AUTH_062`, 503 `AUTH_013`·`AUTH_063` |

FE는 메일 링크 `#token=...`을 읽은 뒤 URL에서 제거하고 JSON 본문으로만 전송한다. 토큰을 query·로그·분석 도구에 전달하지 않는다.
발송 응답으로 계정 존재·메일 도착을 단정하지 않는다. 발송은 전체 100회/15분·행위자 10회/15분·대상 3회/15분 제한이다.
대상 조회 뒤 Redis 저장·폐기 실패는 실패 감사와 중립 200을 남긴다. 폐기 실패 grant는 TTL까지 남을 수 있고 즉시 무효라고 답하지 않는다.
사용은 게이트웨이가 주입한 유효 `X-Client-Subject` 주체당 10회/분이며 FE는 헤더를 만들지 않는다. 누락·형식 오류면 해당 제한을 건너뛴다.

링크 GETDEL·BCrypt 이후 회원 행 잠금에서 활성·버전을 검사하고, 비밀번호 저장·flush와 필수 컷오프가 완료돼야 DB를 커밋한다.
컷오프 쓰기 실패 `AUTH_013`이면 비밀번호는 롤백되지만 소비한 링크는 복구하지 않는다. 새 링크가 필요하다.
회원 행 NOWAIT 잠금 경합·조회 2초 또는 Processor 트랜잭션 5초 상한 초과는 409 `AUTH_064`다. 링크는 이미 소진됐으므로 새 링크를 요청한다.
관리자 로그인 재검사의 경합·시간 초과는 계정 존재 여부를 드러내지 않도록 일반 로그인 실패 `AUTH_030`으로 답한다.
컷오프 성공 후 DB 커밋 실패·결과 불명이어도 컷오프는 보상 삭제하지 않는다. 오류 응답만으로 DB 반영 여부를 단정하지 않는다.
관리자 access의 `iat`는 로그인 조회 전 시작 시각, `exp = iat + accessTokenTtl`이다. OTP 대기·서명 지연만큼 `accessTokenExpiresIn`이 줄어든다.
설정·장애 표는 [재설정 문서](../service/auth-service/docs/admin-password-reset.md), 보안 경계는 `security-guide.md` §11을 따른다.

#### 회원가입 이메일 인증 (#1957 · #1958)

- 같은 정규화 주소로 발송·확인·가입한다. 주소 또는 증표 유효기간이 바뀌면 BFF와 국문·영문 폼은 인증 완료 상태와 증표를 지운다. 증표는 현재 가입 요청에만 사용한다. 익명으로 두 API를 호출하고 실패한 발송·확인 요청을 자동 재시도하지 않는다.
- `429 AUTH_041`의 `Retry-After`는 다시 시도할 수 있을 때까지의 양의 정수 초다. BFF에서 전달한다. 발송과 확인은 독립 한도이므로 코드 오입력 한도에 걸려도 발송 대기가 끝난 뒤 새 코드를 요청할 수 있다.
- 증표는 회원 저장 전에 한 번 소비한다. 이후 저장이 실패하거나 결과를 확인할 수 없으면 인증을 다시 진행한다. 가입된 계정은 증표 확인 뒤에만 기존 `409 AUTH_002`를 받는다. 동시 제출로 같은 증표에서 두 가입이 진행되지 않는다.
- 같은 릴리스에서 #1958 BFF·화면과 auth 인스턴스 전체를 교체하고 발송·확인과 주체 전달 준비를 확인한다. 이메일 가입 공개를 잠시 중단한 상태에서 `AUTH_SIGNUP_EMAIL_VERIFICATION_ENABLED=true`를 전체 auth 인스턴스에 적용하고, 합성 주소로 증표 없는 가입 거절과 정상 가입을 확인한 뒤 공개한다. 상세 순서는 [보안 가이드](security-guide.md#10-1-회원가입-이메일-인증-1957)를 따른다.

#### 고객 비밀번호 재설정 (#1879)

두 경로 모두 `permitAll()` · `Cache-Control: no-store` 와 기존 `Response` 봉투를 사용한다. 성공 `dataBody` 는 링크 요청이 `null`, 재설정이 `{"socialAccountsUnlinked": boolean}` 이다 (#1894). 기본 꺼짐이고 꺼져 있으면 둘 다 503 `AUTH_068` 이다.

| API | 입력 | 성공 · 오류 계약 |
|---|---|---|
| `POST /api/v1/auth/password-reset-requests` | `{email}` | 200 은 가입됨 · 소셜 전용 · 미가입 · 운영자 · 탈퇴 · 메일 실패에 모두 같다. 소셜 전용 계정에는 링크 대신 간편 로그인 안내 메일이 간다. 429 `AUTH_067`, 회원 조회 전 Redis 장애 503 `AUTH_013` |
| `POST /api/v1/auth/password-reset` | `{token, newPassword}`. 비밀번호 규칙은 회원가입과 같다 | 200 후 다시 로그인. `socialAccountsUnlinked` 는 이번 재설정으로 해제한 소셜 연결이 있었는지다. 400 `AUTH_066` · `AUTH_166` · 비밀번호 검증 오류, 409 `AUTH_069`, 429 `AUTH_067`, 503 `AUTH_013` |

FE 는 메일 링크 `#token=...` 을 읽은 뒤 URL 에서 지우고 JSON 본문으로만 보낸다. 요청 성공을 "메일을 보냈다" 로 단정하지 않는다.
성공하면 그 회원의 소셜 연결이 모두 해제되고 refresh 가 모두 끊겨 다음 재발급이 401 `AUTH_011` 이다. `socialAccountsUnlinked` 가 `true` 면 로그인한 뒤 소셜을 다시 연결할 수 있다고 안내한다. 이미 발급된 access 는 만료까지 유효하지만 소셜 연결의 시작 · 완료 · 해제에는 401 `AUTH_011` 로 쓸 수 없다. 게이트웨이 고객 접속 차단(#1939, 기본 꺼짐)을 켜면 모든 API 에서 바로 401 `SECURITY_004` 다.
횟수 한도와 근거 · 설정 · 켜는 순서는 [고객 재설정 문서](../service/auth-service/docs/customer-password-reset.md)를 따른다.

#### 배송지 주소록 (#7)

모두 `isAuthenticated()` 이고 회원은 JWT 의 memberId 로만 정한다. 주소는 언제나 (`addressId`, memberId) 로 찾는다 — 없거나 남의 주소는 같은 404 `AUTH_020` 이다.
경로는 `/api/v1/members/me/shipping-addresses` (아래 `…`).

| API | 성공 | 주요 오류 |
|-----|------|-----------|
| `GET …` | 200 `{addresses: [항목], maxCount}` — 기본 먼저, 그다음 최신순(아이디 내림차순). 페이지 없이 전체 | 401 |
| `GET …/{addressId}` | 200 위 항목 하나 | 404 `AUTH_020` |
| `POST …` | 201 `{addressId}`. 본문에 `isDefault`(선택, 기본 false) — 회원의 첫 주소는 값과 무관하게 기본이 된다 | 400 `AUTH_120~129` · 404 `AUTH_003` · 409 `AUTH_021` · `AUTH_023` |
| `PUT …/{addressId}` | 200 바뀐 주소. 전체 교체 — 보내지 않은 선택 칸은 지운다. 기본 여부는 바꾸지 않는다(`isDefault` 를 보내도 무시) | 400 · 404 `AUTH_020` · 409 `AUTH_022` |
| `DELETE …/{addressId}` | 200, `dataBody: null`. 기본을 지우고 주소가 남으면 가장 최근(아이디 최대) 주소가 기본이 된다 | 404 `AUTH_020` · `AUTH_003` · 409 `AUTH_023` |
| `PUT …/{addressId}/default` | 200, `dataBody: null`. 기존 기본은 풀린다. 이미 기본이어도 200(멱등) | 404 `AUTH_020` · `AUTH_003` · 409 `AUTH_023` |

- **항목** — `{addressId, label, recipientName, recipientPhone, countryCode, postalCode, addressLine1, addressLine2, city, stateProvince, isDefault}`.
  `addressId` 는 문자열, 없는 선택 칸은 null 이다. 한 검증 코드가 여러 칸에 걸치면(121 · 124 · 126 · 128) `fieldErrors[].field` 로 가린다.
- **불변식** — 주소가 있으면 기본 배송지는 정확히 하나다. DB 는 `default_member_id`(기본이면 `member_id` 와 같은 값, 아니면 null)의 유니크 키
  `uk_shipping_address_default_member_id` 로 "최대 하나" 를 강제한다(PostgreSQL 부분 인덱스는 JPA 로 선언할 수 없어 이 방식을 쓴다).
- **동시성** — 추가 · 기본 지정 · 삭제는 같은 트랜잭션 맨 앞에서 회원 행을 잠가(`MemberLockProcessor`, `PESSIMISTIC_WRITE`) 회원 단위로 줄을 세운다.
  개수 상한 검사와 기본 교체가 경합하지 않는다. 기본 교체는 기존 기본 해제 UPDATE 를 새 기본 지정보다 **먼저** 내보낸다 —
  PostgreSQL 은 이 유니크 키를 즉시(행 단위) 검사한다(deferrable 이 아님).
  해제 · 지정 UPDATE 는 행 버전을 올려 옛 버전으로 읽은 전체 교체가 기본 여부를 되돌려 쓰지 못하게 한다(409 `AUTH_022`).
- **잠금 대기 상한** — 잠그는 세 메서드는 `@Transactional(timeout = 5)` 다. JPA 트랜잭션 관리자가 남은 시간을 쿼리 타임아웃으로 넣어
  잠금을 기다리는 `select ... for update` 도 5초 안에 드라이버가 취소한다(Spring `QueryTimeoutException`). 상한이 지난 뒤의 쿼리는 `TransactionTimedOutException` 이다.
  Facade 가 둘(과 `PessimisticLockingFailureException`)을 409 `AUTH_023` 으로 바꾼다. 회원이 없으면 잠금에서 404 `AUTH_003` 이 그대로 나간다.
- **도메인 규칙 위반** — 요청 검증을 비켜 온 값이 도메인 규칙에 걸리면 Processor 가 400 `AUTH_100`(칸은 밝히지 않는다)으로 바꾼다 — 500 이 되지 않게.
  필수 칸(받는 사람 · 연락처 · 주소)의 전각 공백(U+3000)처럼 `@NotBlank`(trim 기준)를 지나는 유니코드 공백은 클래스 검증기가 도메인과 같은 `strip()` 기준으로 121 · 122 · 127 로 거절한다.
- **국가 코드** — ISO 3166-1 alpha-2 대문자 형식만 본다(지원 국가 목록은 보지 않는다). DB 도 `ck_shipping_address_country_code` 로 강제한다.
- **우편번호** — KR 이면 숫자 5자리 필수, 그 밖은 선택(영문 · 숫자 · 공백 · 하이픈 20자 이하). delivery-service 견적(#92)과 같은 규칙이다.
- **연락처** — 필수. 하이픈 · 공백을 빼고 저장한다. KR 이면 0 으로 시작하는 숫자 9~11자리 — 휴대폰(01x 10~11자리)과 지역번호 유선(02 · 031 …)을 한 규칙으로 받는다.
  대표번호(1588 · 8자리)와 `+82` 표기는 받지 않는다. 그 밖의 국가는 `+` 로 시작할 수 있는 숫자 7~15자리(E.164)이고 `+` 는 그대로 둔다.
- **도시** — KR 이 아니면 필수(129). 국내 주소는 도로명 주소에 시 · 도가 들어 있어 선택이다.
- **길이** — 별칭 30 · 받는 사람 50 · 주소 · 상세 주소 200 · 도시 · 주(도) 100자. 선택 칸은 앞뒤 공백을 지우고 비면 null 로 저장한다.
- **상한** — 회원당 `auth.shipping-address.max-per-member`(기본 20, 1~100). 목록 응답의 `maxCount` 로 내린다.
- 받는 사람 · 연락처 · 주소는 개인정보라 요청 · 커맨드 · 도메인 · 응답의 `toString` 에 싣지 않고 로그 · 예외 메시지에도 남기지 않는다.
- 주문 배송지는 이 API 를 거치지 않는 스냅숏이다 (`order-flow-guide.md` §4).

관리자 로그인 응답 (#6) — `{accessToken, accessTokenExpiresIn}` 두 칸이다. refresh 토큰이 없어 재발급할 수 없고, 만료(기본 1800초)되면 다시 로그인한다.
로그아웃은 고객과 같은 `POST /api/v1/auth/logout` 을 본문 없이 부른다(access 차단만). 정책은 `security-guide.md` §11.

어드민 회원 조회 (#6) — `GET /api/v1/admin/members`

- `page`(기본 0, 0 이상 — 133) · `size`(기본 20, 1~100 — 134) · `role`(선택, `CUSTOMER` · `ADMIN` · `OWNER` · `MANAGER` · `STAFF`, 없으면 전체 · 틀리면 198). 새 역할 필터 값은 수락하지만 계정 발급(#237 화면 전환과 함께)이 아직 없어 결과가 비어 있다. 고객 응대 조회 권한(`AdminAuthority.CS_READ`)이라 대표 관리자 · 매니저 · 스태프 모두 쓴다(#236).
  **운영자 계정 행은 직원 조회 권한(`ADMIN_STAFF_READ` — ADMIN · OWNER)이 있어야 보인다.** 없으면(매니저 · 스태프) 역할을 주지 않아도 고객 행만 내리고,
  운영자 역할로 거르면 400 이 아니라 빈 페이지(`totalElements=0`)다 — 운영자 계정이 있는지 드러나지 않게. 감사 로그에는 요청한 역할 조건 그대로 남는다. 정렬은 최신순 하나(회원 아이디 내림차순 —
  Snowflake 라 생성 순서다)라 `sortType` 이 없다. 마지막 페이지 너머는 빈 `contents` 다. 조회는 관리자 감사 로그에 남는다(`security-guide.md` §11-4).
- 항목 `{memberId(string), email, name, phone, role, createdAt, withdrawnAt}` — **이메일 · 이름 · 전화는 마스킹한 값만 내린다**(원문 조회 API 는 없다). 규칙(`MemberMasking`):

| 칸 | 규칙 | 예 |
|----|------|-----|
| `email` | 아이디 앞 2자(2자면 1자, 1자면 0자) + `***` + `@` + 도메인 첫 글자 + `***` + 마지막 점부터(최상위 도메인). `@` 가 없는 이관 값은 앞 1자 + `***` | `customer@example.com` → `cu***@e***.com` |
| `name` | 3자 이상은 첫 글자 + `*` + 마지막 글자(별은 하나 — 길이를 드러내지 않는다), 2자는 첫 글자 + `*`, 1자는 `*`. 코드 포인트로 센다 | `홍길동` → `홍*동`, `남궁민수` → `남*수` |
| `phone` | 앞 3자리 + `-****-` + 끝 4자리. 7자 미만 이관 값은 `****`, 없으면 `null` | `01012345678` → `010-****-5678` |
| `withdrawnAt` (#884) | 고객 탈퇴 시각(ISO-8601 UTC). 탈퇴하지 않은 고객과 운영자는 `null` | `"2026-12-01T04:00:00Z"` 또는 `null` |

어드민 감사 로그 조회 (#192) — `GET /api/v1/admin/audit-logs`

- `action`(선택, `AdminAuditAction` 값 — `ADMIN_LOGIN` · `MEMBER_SEARCH` · `ADMIN_CREATE` · `ADMIN_DEACTIVATE` · `ADMIN_PASSWORD_CHANGE` · `ADMIN_OTP_ENROLL` · `ADMIN_OTP_DISABLE` · `ADMIN_OTP_RECOVERY_REGENERATE` · `ADMIN_OTP_PEER_RECOVERY`, 틀리면 198) · `actorMemberId`(선택, 양수 — 135) · `target`(선택, 완전 일치, 공백 없이 1~200자 ASCII — 136) ·
  `result`(선택, `SUCCESS` · `FAILURE`, 틀리면 198) · `page` · `size`(회원 조회와 같은 133 · 134).
  정렬은 최신순 하나(감사 로그 아이디 내림차순)라 `sortType` 이 없다. 조건은 각각 켜지고 꺼지므로 QueryDSL 이고, `(action, id)` · `(actor_member_id, id)` · `(target, id)` 인덱스를 탄다.
  로그인 실패는 행위자가 없어 `actorMemberId` 만으로는 한 계정을 못 고른다. `target=member:<id>&result=FAILURE` 로 고른다 (#286).
- 항목 `{auditLogId(string), action, actorMemberId(string | null), actorDisplayName(string | null), target(string | null), targetDisplayName(string | null), result, createdAt}`.
  저장된 칸은 `admin.audit` 로그 한 줄과 같다. `actorDisplayName` 은 행위한 관리자의 마스킹 이름, `targetDisplayName` 은 `target` 이 `member:<id>` 일 때만 그 회원의 마스킹 이름이다 (#322).
  회원이 없거나 이름이 없으면 null 이다(`maskName(null)` 의 `*` 를 쓰지 않는다). 그 외 target(`members?role=...` 등)은 `targetDisplayName` 이 null 이다.
  이름은 그 페이지의 아이디를 모아 회원 테이블을 한 번만 읽고 Presenter 에서 마스킹한다. 어드민 회원 목록으로 이름을 붙이지 않는다 — 그 조회는 감사 대상이고 size 상한이 100이다.
  감사 로그를 거를 관리자 선택용 경량 목록 API 도 두지 않는다. 로그인 실패는 행위자를 모르므로 `actorMemberId` · `actorDisplayName` 이 null 이고 노린 관리자 계정이 `target` 에 남는다.
- 이 조회 자체는 감사하지 않는다 — 저장된 행에 개인정보 원문이 없고, 남기면 조회마다 행이 늘어난다. 표시 이름을 읽는 것도 회원 목록 조회가 아니라서 `MEMBER_SEARCH` 행이 생기지 않는다.
  기록 방식은 `security-guide.md` §11-4. 화면(#320)은 `actorDisplayName` · `targetDisplayName` 이 있으면 그 이름을, null 이면 관리자로 보인다. FE 코드는 이 변경에 포함하지 않는다.

### 공개 카테고리 시장별 판매 가능 여부 (#998)

`GET /api/v1/categories/availability?market=KR`는 비로그인 고객도 호출할 수 있다. `KR`은 현재 구매 경로가 지원하는
국내 시장이며 KRW의 상품 기본 판매가와 동일 SKU의 추가금을 사용한다. 표시 로케일은 판정과 무관하다.

성공 응답의 `dataBody`는 공개 트리 순서로 정렬한 `{ "categoryId": "101", "hasSellableProducts": true }` 항목 배열이다.
공개·미삭제·판매 중인 상품에 해당 시장의 유효한 가격과 가용 재고를 함께 갖춘 판매 중 SKU가 있으면 `true`다.
현행 SHOP 검색처럼 숨김 자손에 진열된 상품도 공개 부모에 반영한다. 숨김 카테고리와 그 하위 ID는 응답에서 제외한다.

입력 누락은 400 `PRODUCT_199`, 지원하지 않는 값은 400 `PRODUCT_007`이다. 판매·재고 조건을 충족한 KRW 상품 SKU의 가격
통화 불일치나 합산 불가 상태는 500 `PRODUCT_008`이다. 조회 장애도 오류로 전달한다. #893의 SHOP 및 내비는 성공 응답에서
같은 시장의 ID에 `false`가 명시된 경우에만 카테고리를 숨기고, 오류나 ID 누락 시 기존 공개 트리 규칙을 적용한다.
`GET /api/v1/categories` 및 SHOP 상품 조회 계약은 기존과 같다. #20에서 활성 구매 시장이나 가격 원천을 변경할 때 이 조회의
판정 범위도 함께 검토한다.

### 2-5. 어드민 카테고리 관리 (product-service, #9)

조회(GET)는 `AdminAuthority.CATALOG_READ`, 생성 · 수정 · 삭제는 `CATALOG_MANAGE` 다(`security-guide.md` §3-1). 고객 트리(`GET /api/v1/categories` — 숨긴 카테고리는 하위까지 빠진다)와 DTO 를 공유하지 않는다. 경로는 `/api/v1/admin/categories` (아래 `…`).

| API | 성공 | 주요 오류 |
|-----|------|-----------|
| `GET …` | 200 `{categories: [노드]}` — 숨김 포함 전체 트리. 같은 상위 안에서 노출 순서 → 아이디 오름차순 | — |
| `POST …` | 201 `{categoryId, parentId, name, displayOrder, visible}` | 400 `PRODUCT_040` · `PRODUCT_044` · `PRODUCT_131~136` · `138` · 409 `PRODUCT_045` |
| `PUT …/{categoryId}` | 200 위와 같은 모양. 본문은 생성과 같고 **전체 교체**다 — `parentId` 를 바꾸면 하위까지 함께 옮긴다 | 404 `PRODUCT_004` · 400 `PRODUCT_040` · `041` · `044` · `131~138` · 409 `PRODUCT_045` |
| `DELETE …/{categoryId}` | 200, `dataBody: null` | 404 `PRODUCT_004` · 409 `PRODUCT_042` · `PRODUCT_043` · `PRODUCT_045` · 400 `PRODUCT_137` |

- **본문** — `{parentId?, name, displayOrder, visible}`. `parentId` 는 문자열로 보내도 되고 없거나 null 이면 최상위다.
  `displayOrder` 는 0 이상이다. 같은 상위 안의 이름 · 순서에 유니크 키가 없어 순서를 맞바꿔도 된다.
- **이름** — 앞뒤 공백을 `strip()`(유니코드 공백 — 전각 공백 U+3000 포함)으로 빼고 저장하며, 뺀 뒤 코드 포인트 1~50자다(133).
  공백 · 서식 문자(제로폭 공백 U+200B 등)만이면 필수 누락 132 다 — `@NotBlank`(trim 기준)가 통과시키는 값을 막는다(배송지 #7 과 같은 기준, §2-4).
  제어 문자(`\p{Cc}` — 개행 · 탭 · NUL)와 서식 문자(`\p{Cf}`)는 어디에 있든 138 이다. 판정은 요청 DTO 전용 검증기 `CategoryNameValidator` 이고 한 값에 위반 하나만 낸다.
- **노드** — `{categoryId, parentId, name, displayOrder, visible, children[]}`. 아이디는 문자열, 최상위 `parentId` 는 null 이다.
- **깊이 · 순환** — 깊이는 3단계(대 · 중 · 소)까지다. 하위를 거느린 카테고리를 옮기면 하위 높이까지 센다(옮긴 뒤 넘으면 `PRODUCT_040`).
  자기 자신이나 자기 하위를 상위로 지정하면 `PRODUCT_041` 이다. 상위를 그대로 두는 수정(이름 · 순서 · 노출)은 깊이 · 순환을 다시 보지 않는다.
- **없는 상위** — 본문의 `parentId` 가 없는 카테고리면 404 가 아니라 400 `PRODUCT_044` 다. 경로 리소스가 아니라 본문 참조라서다(§2-2).
- **삭제** — 하위 카테고리가 있으면 409 `PRODUCT_042`, 상품의 대표(`product.category_id`) · 진열(`product_category`) 카테고리로 쓰이면 숨김 · 판매 종료 상품까지 세어
  409 `PRODUCT_043` 이다. 삭제(soft delete, §2-13)된 상품은 세지 않는다 — 삭제 상품만 연결된 카테고리는 지울 수 있고, 그 뒤 삭제 상품의 대표 · 진열 카테고리는
  없는 카테고리를 가리킬 수 있다(삭제 상품은 어느 목록에도 나오지 않고 v1 에 복구가 없어 받아들인다). 진열 연결을 자동으로 풀지 않는다. 메뉴에서만 감추려면 삭제 대신 `visible=false` 로 수정한다 — 하위까지 메뉴에서 빠지고 상품 노출은 막지 않는다.
  삭제는 행을 지운다(soft delete 아님). 성공 뒤 같은 요청을 다시 보내면 404 다.
- **숨김과 상품 상세 breadcrumb (#164)** — 고객 상품 상세의 `categoryPath` 는 메뉴(`GET /api/v1/categories`)와 **같은 규칙**이다. 최상위부터 따라가다 처음 숨긴
  카테고리에서 끊고, 그 아래는 보이는 카테고리여도 내지 않는다 — 메뉴로 갈 수 없는 카테고리 이름을 드러내지 않는다. 대표 카테고리 자체나 그 위가 숨김이면 그 위까지만,
  최상위가 숨김이면 빈 목록이다. 그래서 마지막 항목이 대표 카테고리가 아니라 그 상위일 수 있다. 상품 상세는 그대로 열린다(숨김은 상품 노출을 막지 않는다).
  판정은 `CategoryTree` 의 한 함수를 메뉴와 같이 쓴다.
- **동시성** — 생성 · 수정 · 삭제는 트랜잭션 맨 앞에서 모든 카테고리 행을 아이디 순으로 잠그고(`PESSIMISTIC_WRITE`) 다시 읽어 판정한다. 어드민 쓰기끼리 줄을 서므로
  두 카테고리를 동시에 서로의 아래로 옮겨 순환이 생기거나, 삭제 판정 뒤 그 아래에 하위가 생기지 않는다. 카테고리는 수가 적어 표 전체 잠금의 비용이 작다.
  잠그는 세 메서드는 `@Transactional(timeout = 5)` 다 — 잠금 대기 문장은 5초 안에 드라이버가 취소한다(`QueryTimeoutException`). 상한 뒤 쿼리의
  `TransactionTimedOutException`, `PessimisticLockingFailureException` 과 함께 Facade 가 409 `PRODUCT_045` 로 바꾼다(배송지 `AUTH_023` 과 같은 모양, §2-4).
  잠금 · 쓰기 Processor 메서드(`CategoryProcessor.getTreeForUpdate` · `create` · `update` · `delete`)는 `Propagation.MANDATORY` 라 트랜잭션 밖에서 부르면 바로 실패한다.
  상품 쓰기(#9 PR-E)는 이 잠금 밖이다 — 카테고리를 참조할 때 같은 잠금(또는 `FOR SHARE`)으로 존재를 확인해야 한다(DB FK 없음).
- **감사 (#163)** — 생성 · 수정 · 삭제의 성공 · 실패를 `admin.audit` 한 줄로 남긴다(`security-guide.md` §11-4 — `CATEGORY_CREATE` · `CATEGORY_UPDATE` · `CATEGORY_DELETE`, 대상 `category:<id>`,
  만들지 못한 생성은 `-`). 행위자는 access 토큰의 memberId 다. 본문 검증 400 · 401 · 403 은 남기지 않는다. 이름 · 순서 · 노출 값은 싣지 않는다.
- 카테고리 표에 작성자 · 수정자 칸이 없어 어드민 memberId 는 감사 줄에만 쓴다(위). `version` · `Idempotency-Key` 도 두지 않는다 — 동시 편집은 마지막 쓰기가 이긴다.
- 계층 — 컨트롤러 · Facade · 판정 Processor 는 상품 컨텍스트에 둔다(`CategoryAdminFacade` · `CategoryAdminProcessor`). "연결된 상품" 을 상품 컨텍스트가 알기 때문이다.
  트리 판정(`CategoryTree.placementViolationOf` · `hasChildren`)과 쓰기는 카테고리 컨텍스트 `CategoryProcessor` 가 하고, 상품 컨텍스트는 그 Processor 와
  domain model 만 쓴다(`architecture-guide.md` §3 컨텍스트 간 의존 규칙, 의존 방향 product → category).

### 2-6. 어드민 상품 목록 (product-service, #9)

`GET /api/v1/admin/products` — `AdminAuthority.CATALOG_READ`. 고객 목록(`GET /api/v1/products` — 숨김 제외 `SliceResponse`)과 DTO 를 공유하지 않는다.
삭제(soft delete, §2-13)된 상품은 **늘 뺀다** — 어떤 파라미터로도 볼 수 없다(필터 없음).

| 파라미터 | 값 | 오류 |
|----------|----|------|
| `keyword` | 상품명 부분 일치 · 대소문자 무시. 원문 100자 이하, 앞뒤 공백을 빼고 비면 조건 없음. `%` · `_` 는 글자로 찾는다 | 400 `PRODUCT_139` |
| `categoryId` | 진열 카테고리 — **하위 포함**(숨긴 카테고리 포함, 고객 목록과 같다). 없는 카테고리면 빈 페이지(`totalElements` 0) | 400 `PRODUCT_137` · `198` |
| `saleStatus` | 저장된 판매 상태 `ON_SALE` · `STOP_SELLING` | 400 `PRODUCT_198` |
| `visible` | `true` · `false`. **없으면 숨김 포함 전체**(삭제 상품은 빼고) | 400 `PRODUCT_198` |
| `availability` | 재고를 반영한 판매 가능 상태 `ON_SALE` · `SOLD_OUT` · `STOP_SELLING` — 아래 규칙 | 400 `PRODUCT_198` |
| `sortType` | `NEWEST`(기본, 아이디 내림차순) · `NAME_ASC`(상품명 오름차순, DB collation). 동률은 아이디 내림차순 | 400 `PRODUCT_198` |
| `page` · `size` | 기본 0 · 20, size 1~100 (§4) | 400 `PRODUCT_101` · `102` |

- **응답** — `PageResponse<{productId, name, thumbnailUrl, salePrice, listPrice, saleStatus, visible, availability, skuCount, updatedAt}>`.
  아이디는 문자열, 금액은 `{amount, currency}`, `saleStatus` · `availability` 는 `{code, name, description}`, `updatedAt` 은 UTC ISO 다.
- **가격은 저장된 값 그대로다** — `salePrice` 는 기본 판매가(옵션 추가금 · 판매중 옵션 최저가를 반영하지 않는다), `listPrice` 는 정가(없으면 null)다.
  고객 목록처럼 할인이 아닌 정가를 숨기지 않는다. `thumbnailUrl` 은 대표 이미지 주소(없으면 null), `skuCount` 는 판매 상태와 무관한 SKU 수다.
  `updatedAt` 은 상품 행의 수정 시각이라 SKU · 재고만 바뀐 것은 반영하지 않는다. 아래 정지 이미지 전체 편집은 상품 버전 CAS와 함께 `updatedAt`도 갱신한다.
- **판매 가능 상태** — 고객 뱃지와 같은 규칙(`SaleAvailability.ofProduct`)이고 노출 여부는 보지 않는다. 상품이 판매 종료이거나 판매중 SKU 가 없으면(SKU 0개 포함) `STOP_SELLING`,
  판매중 SKU 중 재고가 무제한이거나 수량 > 0 인 것이 있으면 `ON_SALE`, 그 밖이면 `SOLD_OUT` 이다. **재고 행이 없는 SKU 는 품절**이다.
  항목의 값은 SKU 집계로, 필터는 같은 판정을 SQL EXISTS 로 건다 — 둘은 `SkuCustomRepositoryImpl` 의 `onSale` · `inStock` 식을 함께 쓴다.
- **쿼리** — 목록 1 + count 1 + SKU 집계 1(재고 left join) + 대표 이미지 1, 집계 · 이미지는 그 페이지 상품 아이디 in 절이다. 결과가 비면 집계 · 이미지를 읽지 않고,
  첫 페이지가 다 차지 않으면 count 를 건너뛴다(`PageableExecutionUtils`). 조건은 product 행 기준 EXISTS(카테고리 · SKU · 재고)라 JOIN 으로 행이 겹치지 않는다.
  인덱스는 추가하지 않았다 — 카테고리 EXISTS 는 `idx_product_category_category_id_product_id`, SKU EXISTS 는 `uk_sku_product_id_option_value_key` 선두, 재고는 PK 를 탄다.
  상품명 부분 일치(`lower(name) like '%…%'`)와 이름순은 product 스캔 · 정렬이다(어드민 전용, 상품 수 규모에서 수용).
- **삭제 제외** — `deleted_at is null` 을 `ProductCustomRepositoryImpl#searchForAdmin` 의 조건 배열(목록 · count 공용)에 건다. 전체 건수에도 들지 않는다.
- 계층 — `ProductAdminController` → `ProductAdminUseCase` → `ProductAdminFacade`(읽기 전용 트랜잭션, 카테고리 하위 펼치기는 `CategoryProcessor.subtreeIdsOf`)
  → `ProductAdminQueryProcessor` → `ProductRepositoryPort#searchForAdmin`. 컨트롤러는 domain enum 을 쓰지 않으므로(H1) 판매 상태 · 판매 가능 상태 · 정렬은
  `application/model` 의 입력 enum(`ProductSaleStatusFilter` · `ProductAvailabilityFilter` · `ProductAdminSortType`)으로 받고 Processor 가 domain 으로 바꾼다.
  정렬은 고객 `ProductSortType` 과 나눈다 — 이름순을 고객 목록에 열지 않는다.

#### 어드민 상품 상세

`GET /api/v1/admin/products/{productId}` — `AdminAuthority.CATALOG_READ`. 편집 화면이 저장된 설정을 읽는 API 다. 고객 상세 DTO 와 나눈다.

- 숨김 상품은 포함하고, 없거나 삭제된 상품은 404 `PRODUCT_001` 이다. 경로 아이디는 양수여야 한다(400 `PRODUCT_105`), 숫자 변환 실패는 `PRODUCT_198` 이다.
- 상품 필드: `productId`, `categoryId`, `categoryIds`, `name`, `summary`, `descriptionHtml`, `saleStatus`, `visible`, `salePrice`, `listPrice`,
  `maxQuantityPerOrder`, `customOrder`, `customOrderNotice`, `customOrderLeadTimeDays`, `preorder`, `expectedShipDate`, `version`, `createdByMemberId`.
  `categoryId` 는 대표 카테고리, `categoryIds` 는 대표와 진열 연결의 중복 없는 아이디 오름차순 합집합이다(대표 연결이 빠진 과거 데이터도 보존).
  `descriptionHtml` 은 등록(#9 E1) 이후 저장 시점에 정제된 값이지만 그 전 데이터는 원문일 수 있어 FE 가 렌더 전에 sanitize 한다(§2). 버전은 수정 충돌 확인용이고 조회는 버전을 올리지 않는다.
- `optionGroups[]` 는 그룹 아이디 · 이름 · 진열 순서 · `retiredAt` 과 `values[]`(값 아이디 · 이름 · 진열 순서 · `retiredAt`)다.
  은퇴 그룹 · 값도 포함한다. 그룹과 값은 각각 진열 순서 → 아이디 오름차순이다.
- `skus[]` 는 아이디 오름차순으로 `skuId`, `optionValueIds`, `additionalPrice`, `saleStatus`, `weightGrams`, `hsCode` 를 낸다.
  판매 종료 SKU 도 포함하고, 추가금은 저장된 값이다. 무게 · HS 코드 미입력은 null 이다. 재고 · 원가는 합치지 않는다 — 화면은 SKU 아이디로 기존 어드민 재고 API(`order-flow-guide.md` §3-1)를 부르고 원가는 별도 SKU 원가 API(§2-12)를 쓴다.
- `images[]` 는 `imageId`, `imageType`, `url`, `width`, `height`, `altText`, `displayOrder`, `posterUrl`,
  `customOrderFields[]` 는 `fieldKey`, `label`, `inputType`, `unit`, `required`, `minValue`, `maxValue`, `stepValue`, `helpText`, `displayOrder` 다.
  둘 다 진열 순서 → 아이디 오름차순이다. 고객 기능 플래그와 무관하게 저장된 프리오더 · 영상 · 맞춤 제작 설정을 그대로 보인다.
- 모든 리소스 아이디는 문자열이고(버전 · 순서는 숫자), 금액은 `{amount, currency}`, enum 은 `{code, name, description}`, 은퇴 시각은 UTC ISO 다.
  없는 목록은 `[]`, 선택적 값은 null 이다. 고객용 노출 · 가격 · 옵션 필터를 재사용하지 않는다.
- `ProductAdminFacade` 의 읽기 전용 `REPEATABLE_READ` 트랜잭션에서 상품 → 카테고리 연결 → 옵션 그룹 · 값 → SKU → 미디어 → 맞춤 필드를 읽는다.
  상품이 없거나 삭제되었으면 후속 조회를 하지 않는다. 최대 7번의 조회이며 행 개수에 따라 늘지 않는다. 외부 서비스 호출 · 쓰기 · 스키마 변경은 없다.

#### 어드민 상품 등록 (#9 E1)

`POST /api/v1/admin/products` — `AdminAuthority.CATALOG_MANAGE`. 201 `{product: 위 어드민 상세와 같은 모양, descriptionHtmlSanitized}`. 등록한 어드민은 토큰의 memberId 로
`product.created_by_member_id` 에 남는다(본문으로 받지 않는다, 운영자 온보딩 #357 이 읽는다).

- **이 단계의 범위** — 이미지 첨부(#9 F2)는 아래 계약으로 받는다. 맞춤 제작 설정 `customOrder` 는 선택이고 규칙은 아래 `/custom-order` 와 같다(생략하면 꺼짐).
  수정은 하나의 전체 PUT 이 아니라 섹션별 PUT(기본 정보 · 판매 상태 · 노출 `/header`, `/pricing`, `/categories`, `/images`, `/options`, `/skus`)으로 나눠 구현했다
  (#525 · #553 · #535 · #560 · #576 · #573 — 판매 중지는 `/header` 의 `saleStatus`). 삭제는 §2-13에 구현됐다. 옵션 · 조합 추가 · 은퇴는 #9 후속이다.
  감사는 `PRODUCT_CREATE`(`security-guide.md` §11-4)다. Idempotency-Key 는 없다 — 같은 본문을 두 번 보내면 상품이 두 개 생긴다(지우면 된다, #9 결정).
- **본문**: `{name, summary?, descriptionHtml?, categoryId, categoryIds?[], saleStatus, visible, salePrice{amount,currency}, listPrice?, maxQuantityPerOrder?,
  preorder?, expectedShipDate?, optionGroups?[{name, values[]}], skus[{optionValues[], additionalPrice, saleStatus, weightGrams?, hsCode?, initialStock?{stockManaged, quantity}}], customOrder?{enabled, notice?, leadTimeDays?, fields[]}}`.
  - 문구는 앞뒤 공백을 빼고, 빈 요약은 null 이다. 상품명 · 요약 · 옵션 이름은 제어 · 서식 문자를 받지 않는다.
  - 진열 카테고리는 중복을 빼고 대표 카테고리가 없으면 더한다(카테고리 안 진열 순서 `display_order` 는 0 으로 넣는다 — 편집 API 없음, 상세는 아이디 오름차순). 대표 · 진열 카테고리 존재는 **카테고리 행을 잠근 트리**로 확인한다
    (DB FK 가 없어 카테고리 삭제와 엇갈리지 않게) — 없으면 400 `PRODUCT_012`(없는 아이디 모두), 잠금을 시간 안에 얻지 못하면 409 `PRODUCT_045`.
  - SKU 는 그룹 순서대로 고른 **옵션 값 이름**으로 조합을 가리킨다(값 아이디는 저장할 때 생긴다). 옵션 없는 상품은 `optionGroups` 를 비우고 SKU 한 개(`optionValues: []`).
    그룹 이름 · 그룹 안 값 이름 중복, 값 수가 그룹 수와 다름, 없는 값 이름은 400 `PRODUCT_013`, 같은 조합 두 번은 400 `PRODUCT_014`.
  - 금액은 0 이상 100000000 이하(최소 화폐 단위, 넘으면 400 `PRODUCT_037`) — 가격 합 · 주문 금액 곱셈이 넘치지 않게 한다. 발송 예정일은 오늘 이후(400 `PRODUCT_038`).
  - **가격 규칙**(400 `PRODUCT_016`): 정가 · 추가금 통화는 판매가와 같고, 정가는 판매가보다 높다. 판매중 SKU 가 있으면 그중 하나는 추가금 0 이다 — 기본 판매가 = 판매중 SKU 최저가
    (`ProductPricing#displaySalePrice` 불변식, 목록 · 상세 표시가와 주문 금액이 같은 규칙으로 나온다).
  - `hsCode` 는 점 · 하이픈 · 공백을 뺀 뒤 숫자 6~10자리여야 한다(전각 숫자는 고치지 않고 400 `PRODUCT_099`).
  - `initialStock` 을 준 SKU 는 재고 행과 조정 이력 1건(사유 `RESTOCK`, 메모 "상품 등록 초기 재고", 등록한 어드민)을 같은 트랜잭션에서 만든다(D6).
    주지 않은 SKU 는 재고 행이 없어 **품절**로 생긴다 — 재고 화면(`order-flow-guide.md` §3-1)에서 등록한다.
- **상세 HTML 정제(D7)**: jsoup 허용 목록(FE `packages/sanitize/src/sanitize-html.ts` 와 같은 태그 · 속성 · 스킴)으로 정제한 값을 저장한다. 막지 않는다 —
  허용 목록 밖의 태그 · 속성 · 주소가 있어 뺐거나 HTML 구조(닫히지 않은 태그 · 주석)를 정리했으면 `descriptionHtmlSanitized: true` 이고 화면이 저장된 `descriptionHtml` 을
  다시 보여 준다. 링크는 `target="_blank"` · `rel="noopener noreferrer"`, 이미지는 `loading="lazy"` · `decoding="async"` 로 고정한다(FE 가 붙인 속성은 "정제됨" 으로 세지 않는다).
  FE 와 다른 점: 상대 주소(`/x` · `#a`)는 서버가 지운다 — 절대 https · http · mailto 만 남는다. 입력 상한 200000자.
- **트랜잭션**: 정제 · 구성 · 가격 판정과 이미지 복사를 잠금 전에 끝내고, Facade 의 좁은 `TransactionTemplate`(5초 상한)에서 카테고리 잠금 →
  `ProductRegistrationProcessor`(`MANDATORY`)로 상품 · 진열 카테고리 · 옵션 · SKU · 처음 재고 · 이미지를 INSERT 한 뒤 같은 트랜잭션에서 상세를 읽는다.
  카테고리 Processor 는 Facade 만 호출하고 잠근 `CategoryTree` 만 등록 Processor 에 전달한다. Facade 등록은 `NOT_SUPPORTED` 로 호출자 트랜잭션도 중단한다.
- **오류 코드**: 업무 `PRODUCT_012` · `013` · `014` · `016` · `045`, 필드 검증 `PRODUCT_074~099` · `169`(`initialStock` 칸 누락) · `037`(금액 상한) · `038`(지난 발송 예정일), 금액 · 판매 상태는 칸이 여럿이라 한 코드를
  쓰고 `fieldErrors.field` 경로(`skus[1].additionalPrice.amount`)로 구분한다. 대표 · 진열 카테고리 아이디 양수는 `PRODUCT_137`, 처음 재고 수량 0 이상은 `PRODUCT_106` 이다.
  깨진 JSON · 모르는 enum(`saleStatus: SOLD_OUT` 등)은 `PRODUCT_100` 이다.
- **`PRODUCT_` 번호 공간** — 상품 · 메인 전시(§2-9) · 사이즈표(§2-10)와 검증 메시지 클래스가 나눠 쓴다. 번호 하나는 뜻 하나다(`ProductErrorCodeUniquenessTest` 가 막는다.
  예전에 온보딩 memberId 검증과 메인 전시 sectionType 이 함께 쓰던 `PRODUCT_140` 은 #448 에서 온보딩 쪽을 `PRODUCT_039` 로 옮겼다).

  | 대역 | 용도 |
  |------|------|
  | `001~004` | 없는 리소스(404) |
  | `010~019` | 어드민 상품 쓰기 — 삭제 동시 변경 `010`, E1 `012~014` · `016`, F2 이미지 구성 `018` · 필드 검증 `019`, 맞춤 제작 설정 `011`(#9 PR-B), AI 초안 적용(#359 C2) 초안 이미지 변경 `015` · 본문 검증 `017` |
  | `020~031` | 재고(조정 · 선점 · 복원) |
  | `032~036` | 상품 이미지 업로드 · 스토리지(#9 F) |
  | `037` · `038` | 어드민 상품 등록 필드 검증(금액 상한 · 지난 발송 예정일) |
  | `039` | 운영자 온보딩 internal memberId 검증(#448 — 140 에서 옮김) |
  | `040~045` | 어드민 카테고리 |
  | `046~073` | 메인 전시 · 사이즈표 |
  | `074~099` · `169` | 어드민 상품 등록 필드 검증 |
  | `100` · `198` · `199` | 서비스 공용(본문 · 타입 · 필수 파라미터) |
  | `101~197` | 필드 검증(상품 · 카테고리 · 재고 · 전시 · 사이즈표, 169 는 위 등록 검증) |

  2026-10-20 에 승인한 업로드 `050~054` · 검증 `131~` 은 그 사이 메인 전시 · 카테고리 · 사이즈표가 먼저 써서 2026-11-01 에 `032~036` · `074~099` 로 옮겼다. 그 뒤 모자란 검증 두 개는 비어 있던 `037` · `038` 을 쓴다.

  이 번호 공간 밖의 상품 접두어는 편집 검증 `PRODUCT_EDIT_`(§2-13) 과 추가 통화 가격 `PRODUCT_PRICE_`(#20 B2 — `001~005` 도메인 · `101~105` 검증, §2-13 "상품 추가 통화 가격"), 본문 관리 이미지 교체 `PRODUCT_DETAIL_IMAGE_`(#678 — `001~004` 도메인 · `101~105` 검증, §1-3)다.
  `PRODUCT_0xx` 의 빈 번호 `009` 는 #20 C 몫으로 남긴다. `ProductErrorCodeUniquenessTest` 는 `PRODUCT_PRICE_` · `PRODUCT_DETAIL_IMAGE_` 까지 함께 본다.
  가격 이행 사전 점검의 Finding 이름(`PRODUCT_PRICE_BASE_MISSING` 등, 숫자 없음, API 응답 코드 아님 — [usd-pricing-guide.md](usd-pricing-guide.md) B1c-B)과는 번호 유무로 갈린다.

#### 어드민 상품 이미지 업로드 발급 (#9 F1)

`POST /api/v1/admin/products/image-uploads` — `AdminAuthority.CATALOG_MANAGE`. 본문 `{contentType, contentLength}` → 201 `{uploadKey, uploadUrl, method, headers, expiresAt}`.
D1(presigned PUT) — 브라우저가 `uploadUrl` 에 `method`(PUT) · `headers`(서명에 든 Content-Type 등) 그대로 파일을 **스토리지에 직접** 올린다. 게이트웨이(2MB 상한) ·
BFF 를 지나지 않아 라우트 예외가 필요 없다(버킷 CORS 가 대신한다 — #9 MinIO 체크리스트).

- **형식 · 크기**: `contentType` 은 `image/jpeg` · `image/png` · `image/webp`(대소문자 · 앞뒤 공백만 허용, 매개변수 불가) — 아니면 400 `PRODUCT_033`.
  `contentLength` 는 1 ~ 10485760(10MB) — 아니거나 없으면 400 `PRODUCT_034`. 서명에 크기가 들어가 다른 크기는 스토리지가 거절한다. 선언은 믿지 않는다 —
  첨부(F2) 때 실제 크기 · 앞부분 바이트(magic bytes)를 다시 본다.
- **키**: `uploads/{memberId}/{uuid}.{jpg|png|webp}` — 발급한 어드민 아이디가 키에 묶여 다른 어드민은 첨부하지 못한다(F2 가 400 `PRODUCT_032` 로 거절, 어느 이유인지 알리지 않는다).
  `uploads/` 는 공개 읽기가 닫힌 임시 접두어이고 버킷 수명 규칙이 1일 뒤 지운다. 서명 유효 시간은 `storage.presign-ttl`(기본 5분).
- **스토리지 설정** — `storage.*`(storage-core, Vault `STORAGE_*`). **기본 꺼짐**이고, 꺼져 있으면 업로드 발급 · 첨부만 503 `PRODUCT_036` 이고 이미지 없는 등록 · 조회는 그대로다.
  스토리지 장애(연결 · 권한 · 거절)는 503 `PRODUCT_035` — 원인은 로그(이유 · 동작만)에 남기고 응답에 싣지 않는다. 서명 주소는 로그에 남기지 않는다.
- 첨부는 아래 F2 계약을 따른다. 업로드 발급 응답은 바뀌지 않는다.

#### 정지 이미지 전체 편집 (#9 F3)

`AdminAuthority.CATALOG_MANAGE` `PUT /api/v1/admin/products/{productId}/images`는 `{version, images:[{imageId?, uploadKey?, imageType, altText?}]}`로 정지 이미지를 전체 교체한다.
version은 필수 0 이상(`PRODUCT_EDIT_101`), images는 필수·최대 8장·빈 배열 허용이다. 기존 행은 imageId, 신규 업로드는 uploadKey 중 정확히 하나를 보낸다.
유형은 THUMBNAIL/GALLERY이고 대표는 한 장까지다. 중복 ID/키·다른 상품 ID·VIDEO ID·XOR 위반은 400 `PRODUCT_018`, 필드 형식/대체 텍스트는 `PRODUCT_019`다.
모든 구성과 업로드 소유권(`PRODUCT_032`)을 외부 복사 전에 검사한다. URL·storageKey·치수 입력은 받지 않는다.
배열 위치 + 1이 갤러리 순서이고 대표 순서는 0이다. 기존 VIDEO는 입력 없이 보존하고 기존 ID·URL·관리 키·치수·생성 시각을 유지한다.
동일 요청도 상품 버전/수정 시각이 증가한다. 숨김 상품은 수정 가능하며 없는/삭제 상품은 404 `PRODUCT_001`, 버전 경합은 409 `PRODUCT_010`이다.
다른 요청이 상품 행을 오래 잡는 등으로 DB 트랜잭션이 시간 초과·교착으로 롤백된 때도 409 `PRODUCT_010`이다. 다시 조회한 뒤 시도한다(#1888).
신규 복사만 DB 트랜잭션 밖에서 끝내고 5초 DB 트랜잭션의 상품 CAS와 이미지 변경을 원자적으로 처리한다. 확정 롤백에만 이번 요청의 신규 복사본을 보상한다.
연결에서 빠진 기존 공개 객체는 공유 이관 키·HTML 참조 때문에 삭제하지 않는다(전시 공용 정책과 동일). GC/참조 추적은 후속 범위다.
스토리지 꺼짐에서도 기존 이미지의 순서/유형/대체 텍스트 편집과 삭제는 가능하다. 성공 응답은 기존 편집 상세이며 FE는 새 version과 images[].imageId를 사용한다.
`PRODUCT_IMAGES_REPLACE` 감사를 남기고 API 리뷰어는 seonghoho다. 업로드 오류 `032~036`과 파일 검증은 등록 계약을 그대로 따른다.

#### 등록 시 이미지 첨부 (#9 F2)

- 기존 등록 본문에 선택 `images[{uploadKey, imageType, altText?}]` 를 더한다. 없거나 null · 빈 배열이면 이미지 없는 기존 등록과 같다.
  최대 8장, `imageType` 은 `THUMBNAIL` · `GALLERY` 만 받는다. 대표는 최대 한 장, 같은 업로드 키는 두 번 붙이지 않는다(구성 오류 400 `PRODUCT_018`).
  배열 순서로 갤러리 `displayOrder` 는 위치 + 1, 대표는 항상 0 이다. 대표가 배열 뒤에 있어도 응답에서는 먼저 나온다.
  `altText` 는 선택, 앞뒤 공백을 뺀 200자 이하 한 줄 평문이다. 비면 null 이고 화면 낭독기가 건너뛴다. 필드 검증은 `PRODUCT_019` 다.
- 업로드 키 소유자는 본문이 아닌 인증 토큰의 memberId 로 확인한다. 다른 운영자의 키 · 잘못된 키 · 없는 객체는 모두 400 `PRODUCT_032` 다.
  URL · storageKey · 가로/세로 · 영상 · 포스터는 입력받지 않는다. 가로/세로는 모르는 값(null)이고 URL 은 서버가 공개 저장소 주소에서 만든다.
- HEAD 의 실제 크기(1~10485760), 키 확장자 · HEAD MIME · 앞부분 magic bytes 의 일치를 확인한다. 크기 오류는 `PRODUCT_034`, 형식 오류는 `PRODUCT_033` 이다.
  검증 때의 ETag 를 읽기와 복사 조건에 모두 넘겨 원본 교체 경합을 막는다. 교체 · 저장소 장애는 503 `PRODUCT_035`, 꺼짐은 `PRODUCT_036` 이다.
  검증은 파일 헤더 판별이며 전체 디코딩 검증은 아니다. 공개 도메인은 어드민/스토어와 분리하고 nosniff 를 적용한다(F1 인프라 계약).
- 목적지는 서버 발급 `products/{productId}/{imageId}.{ext}` 이다. 검증 형식 MIME 과 immutable 캐시 메타데이터로 복사하고 `product_image.storage_key` 에 저장한다.
  nullable 컬럼으로 기존 이관 이미지의 URL 을 보존한다. 키는 고객 · 어드민 응답에 추가하지 않으며 기존 Presenter 계약 그대로 URL 을 응답한다.
- 복사 중 실패하면 이 요청이 시도한 목적지만 보상 삭제한다. DB 저장은 확실한 롤백일 때만 보상한다.
  커밋을 시작한 뒤의 실패는 `afterCompletion(ROLLED_BACK)` 으로 와도 확실한 롤백으로 보지 않는다 — 커밋된 뒤 응답만 잃은 때도 그렇게 온다(#1921).
  콜백은 카테고리 잠금 전에 등록해 롤백 확정 표시만 남기고, `TransactionTemplate.execute` 가 DB 자원을 정리한 뒤 Facade 에서 외부 삭제한다.
  커밋 결과 불명 · 트랜잭션 시작 실패 · 커밋 후 응답 변환 실패에서는 삭제하지 않는다. 보상 실패는 원래 오류를 보존하고 경고를 남기며 운영 고아 객체 대조가 필요하다.
  원본 업로드는 임시 접두어 수명(1일)까지 남겨 재시도할 수 있다. 존재하는 원본은 같은 운영자가 재사용할 수 있으며, 일회 소비 토큰은 아니다.
  등록 자체는 멱등하지 않으므로 응답 유실 시 목록을 확인한 뒤 재시도한다. 커밋 중 실패는 시간 초과여도 `PRODUCT_045`(다시 시도)가 아니라 500 이다. 이미지 교체/삭제는 위 정지 이미지 전체 편집 API를 사용한다. 기존 옵션 이름·순서는 아래 `/options` API로 편집한다.
- **고정한 상품 미디어 원본 (#359 C1, D15)** — 등록 명령(`ProductCreateCommand.Image`)은 업로드 키 대신 서버가 만든 관리 원본(`ProductImageManagedSource` — 업로드 확정
  미디어 키 `products/media/{actorId}/{UUID}/{SHA-256}.{ext}` 와 고정한 ETag · 크기 · 형식)을 받을 수 있다. AI 상품 초안 적용(§2-14 C2)이 초안에 고정한 이미지를 상품 이미지로
  복사할 때만 쓰고, 어드민 등록 본문으로는 받지 않는다(요청 DTO 에 칸이 없다). 키 소유는 다시 보지 않는다 — 초안 저장 때 검증 · 고정했다. 구성 판정(8장 · 대표 한 장 · 같은 원본
  두 번 `018`), 목적지 `products/{productId}/{imageId}.{ext}`, 순서, 보상 삭제는 업로드 키와 같다. HEAD 의 ETag · 크기 · MIME 이 고정 값과 다르거나 없거나 앞부분 바이트가
  고정 형식이 아니면 400 `PRODUCT_032` 이고 복사하지 않는다(그 사이 바뀐 원본 — 초안 적용이 운영자 문구로 바꾼다). 복사는 고정한 ETag 조건이며 확인과 복사 사이 교체는
  503 `035` 다(다시 시도하면 확인 단계가 `032` 로 막는다). 원본 `products/media/**` 는 지우지 않는다.

#### SKU별 품절 임박 기준과 조회 (#229 PR-1)

`GET/PUT/DELETE /api/v1/admin/stocks/{skuId}/low-stock-policy`와 `GET /api/v1/admin/stocks/low?page=0&size=20`는 조회(GET)가 `AdminAuthority.INVENTORY_READ`, 설정 · 해제가 `INVENTORY_MANAGE` 다(`STAFF` 는 조회도 403).
PUT은 `{thresholdQuantity}`(필수 long, 0 이상)를 받고 정책만 교체한다. GET은 `{skuId,enabled,thresholdQuantity,updatedAt}`이며,
미설정은 `enabled:false`와 nullable 칸 null이다. DELETE는 미설정도 200이다. 없는 SKU·삭제 상품은 404 `STOCK_ALERT_001`, 잠금 경합은 409 `STOCK_ALERT_002`다.
목록은 `PageResponse`(size 1~100)이며 설정된 SKU 중 판매 가능 수량이 기준 이하인 항목만 낸다. 무제한·삭제 상품은 제외하고 숨김·판매 중지는 상태와 함께 포함한다.
재고 미등록은 수량 0이며 판매 가능 수량 → SKU ID 오름차순이다. 재고 수량·선점·복원은 변경하지 않는다.
검증 코드 `STOCK_ALERT_101~105`, 저장·잠금·감사·목록 필드와 후속 범위는 [품절 임박 기준 가이드](stock-alert-guide.md)를 따른다.
정기 알림·재주문 추천·재입고 발송은 이 API의 기능이 아니다.

#### SKU별 재주문 설정 (#229 ② R1)

`GET/PUT/DELETE /api/v1/admin/stocks/{skuId}/reorder-setting`은 조회(GET)가 `INVENTORY_READ`, 저장 · 삭제가 `INVENTORY_MANAGE` 다(`STAFF` 는 조회도 403).
PUT은 `{leadTimeDays, incomingQuantity}`를 받아 설정 전체를 교체한다. 납기 `leadTimeDays` 는 1~365(int), 입고 예정 수량 `incomingQuantity` 는 0 이상(long)이며
각각 null(생략)이면 "기본 납기" · "모름"이다. 둘 다 null이면 400 `STOCK_REORDER_003` — 비우려면 DELETE를 쓴다.
GET은 `{skuId,configured,leadTimeDays,incomingQuantity,incomingUpdatedAt,updatedAt}`이며 미설정은 `configured:false`와 nullable 칸 null이다.
`incomingUpdatedAt` 은 입고 예정 수량이 바뀐 시각이고, 같은 수량을 다시 보내면 보존된다. DELETE는 미설정도 200이다.
없는 SKU·삭제 상품은 404 `STOCK_REORDER_001`, 잠금 경합은 409 `STOCK_REORDER_002`, 검증 코드는 `STOCK_REORDER_101~103` 이다.
재고 수량·선점·복원은 변경하지 않고 입고 처리와 연동하지 않는다. 추천 목록 계산과 공급처 · 발주서는 이 API의 기능이 아니다([품절 임박 기준 가이드](stock-alert-guide.md) 재주문 설정 절).

#### 재주문 추천 목록 (#229 ② R3)

`GET /api/v1/admin/stocks/reorder-suggestions?status=&page=0&size=20` 은 `INVENTORY_READ` 다(`STAFF` 403). 정기 계산해 둔 스냅숏을 읽고 조회 때 다시 계산하지 않는다.
본문은 `PageResponse` 를 감싼 `{calculatedAt, stale, salesWindowDays, defaultLeadTimeDays, safetyDays, coverDays, suggestions}` 이며 계산 전이면 `calculatedAt` · 계산 기준 null,
`stale:true`, 빈 목록이다. `status` 는 `REORDER_NOW` / `LEAD_TIME_MISSING` / `SUFFICIENT` / `NO_RECENT_SALES`(없는 값은 공용 파라미터 형식 오류 400), size 1~100,
검증 코드 `STOCK_REORDER_104~105`. 항목의 상태 · 납기 출처 · 확인할 점은 `{code,name,description}` 이고 금액 · 원가 · 공급처는 없다. 자동 발주는 하지 않는다.
필드 · 정렬 · 산식은 [품절 임박 기준 가이드](stock-alert-guide.md) 재주문 추천 절을 따른다.

각 추천 항목은 nullable 문자열 `optionName`과 기존 `optionValueKey`를 반환한다(#914).
표시명은 조회 시점의 그룹·옵션 이름을 그룹 진열 순서와 그룹 ID 순으로 연결한다. 예를 들어 `색상: 빨강 · 사이즈: M`이다.
은퇴한 그룹과 값의 이름도 포함한다. 옵션이 없는 SKU는 null이고, 참조를 찾을 수 없으면 `알 수 없는 옵션`으로 표시한다.
이름·순서의 변경은 다음 조회에 반영되며 계산 시각·추천 수치·상태는 저장된 스냅숏 값을 유지한다.

#### 재주문 추천 설명 입력 internal (#815 P1)

**어드민 재주문 설명 요청 (#815)**

- `POST /api/v1/admin/stocks/reorder-suggestions/explanations`은 `INVENTORY_MANAGE`와 `INVENTORY_READ`가 모두 필요하다. 요청은 숫자 문자열 `skuId`와 조회한 추천의 ISO-8601 `calculatedAt`이다.
- 등록과 동일 운영자의 영수증 재생은 모두 202와 `dataBody: { jobId: string }`을 반환한다. 영수증은 SKU·계산 시각·서버 레시피에 고정되며 작업 종료 뒤에도 같은 ID를 반환한다. 요청자는 JWT에서 확인한다.
- 추천 없음은 404 `STOCK_REORDER_004`, 다른 요청자 또는 교체된 추천은 409 `STOCK_REORDER_006`, 기능 비활성 또는 등록 장애는 503 `STOCK_REORDER_007`이다. 오류에는 다른 요청자의 식별자를 싣지 않는다.
- product-service는 서비스 JWT로 `POST /internal/v1/reorder-explanations`을 호출한다. 이 POST는 `SERVICE_product-service`만 허용한다. 작업 상세와 완료 알림은 기존 요청자 전용 작업 계약을 사용한다. 설명 실행이 꺼져도 발급된 작업의 목록과 상세를 읽을 수 있다. 추천 목록의 설명 조회는 아래 별도 계약을 사용한다.

**어드민 재주문 추천 목록의 저장 설명 (#815)**

- 기존 `GET /api/v1/admin/stocks/reorder-suggestions`의 각 행에 `explanation`(문자열)과 `explanationGeneratedAt`(UTC ISO instant)이 추가된다. 두 값은 현재 활성 추천 세대에서 본인이 요청한 성공 작업의 결과가 있을 때 함께 오며, 그 외에는 null이다. 응답은 `Cache-Control: no-store`를 사용한다.
- product-service만 `POST /internal/v1/reorder-explanations/results`를 호출한다. 본문은 현재 페이지의 `{calculatedAt, skuIds, requestedByMemberId}`이며, 마이크로초 단위 계산 시각과 중복 없는 1~100개 양의 정수 SKU를 받는다. 운영자 ID는 Product의 JWT 주체에서 가져온다.
- Operations는 `{calculatedAt, items: [{skuId, explanation, generatedAt}]}`를 200과 `Cache-Control: no-store`로 반환한다. `skuId`는 문자열이다. 기능 OFF에서는 항목이 비어 있다. 같은 세대·SKU·서버 레시피의 영수증, 실행 결과와 요청자 소유 성공 작업이 모두 일치해야 한다.
- 계산 전·만료된 세대·조회 중 교체·Operations 장애에서는 추천 목록을 그대로 반환하며 설명을 붙이지 않는다.

`GET /internal/v1/stocks/reorder-suggestions/{skuId}/explanation-input?calculatedAt=<ISO instant>`는 `SERVICE_operations-service`만 호출할 수 있다.
`skuId`는 양수, `calculatedAt`은 어드민 목록 응답에 표시된 계산 시각이 필수다. 200 응답은 `Response` 봉투와 `Cache-Control: no-store`를 쓴다.

- 미계산 또는 해당 SKU 추천 없음(상품 삭제 포함)은 404 `STOCK_REORDER_004`. 현재 스냅숏 시각과 다른 요청은 SKU 조회 전에 409 `STOCK_REORDER_005`.
- SKU 양수 제약은 400 `STOCK_REORDER_101`, 파라미터 형식 오류는 `PRODUCT_198`, 계산 시각 누락은 `PRODUCT_199`.
- 본문 필드와 출처는 [품절 임박 기준 가이드](stock-alert-guide.md)의 재주문 추천 설명 입력 절을 따른다.

#### 고객 재입고 알림 신청 (#229 ③-1)

`PUT · DELETE /api/v1/products/{productId}/restock-alerts/{skuId}` 와 `GET /api/v1/products/{productId}/restock-alerts` 는 `hasRole('CUSTOMER')` 다(비로그인 401, 운영자 토큰 403).
신청은 본문 없이 경로로 받는 멱등 PUT 이며 같은 옵션 재신청은 처음 신청 `{productId, skuId, subscribedAt}` 을 그대로 돌려준다. 취소는 신청이 없어도 200 이다.
품절 옵션만 신청할 수 있고 오류는 `RESTOCK_ALERT_001`(상품 없음 · 숨김) · `002`(이 상품에 없는 옵션) · `003`(판매 종료) · `004`(품절 아님) · `005`(회원당 100개 초과),
검증 `101~102` 다. 발송 · 수신 동의는 이 API 의 기능이 아니다([품절 임박 기준 가이드](stock-alert-guide.md) 고객 재입고 알림 절).

### 2-7. 고객 상품의 프리오더 · 영상 필드 (product-service, #61)

고객 상품 목록과 상세의 상품명·요약·상세 HTML은 `Accept-Language`가 `en` 계열일 때 영문 저장 값을 우선한다(#20).
영문 값이 비어 있으면 **필드별로** 기존 한국어 값을 사용한다. 헤더가 없거나 지원하지 않는 언어도 한국어다.
두 응답에는 `Vary: Accept-Language`를 넣어 언어별 캐시를 구분한다. 고객 상품 목록 · 상세 · 상세 SKU의 `saleStatus` metadata도 같은 요청 언어를 사용한다.
`en`, `en-US`, `en-GB` 등 en 계열은 영어 `name`/`description`, 한국어 · 미지원 언어 · 헤더 없음은 기존 한국어다.
JSON 모양 `{code, name, description}`과 판매 가능 판정 · code는 유지한다. 상품 문구에 영문 저장 값이 없어 한국어로 폴백해도 상태 표시는 요청 언어를 따른다.

**고객 상품 목록 검색어 (#981)**

공개 `GET /api/v1/products`의 선택적 `keyword`는 요청 원문 기준 100자까지 받는다. 앞뒤 공백을 제거한 뒤 비었거나 생략하면 전체 목록 조건을 사용한다. 100자를 넘으면 기존 오류 봉투로 HTTP 400 `PRODUCT_139`를 반환한다.

검색은 `Accept-Language`와 무관하게 국문명과 영문명 중 하나에 대소문자를 무시한 부분 일치를 적용한다. `%`와 `_`는 일반 문자로 검색한다. 표시 언어는 기존 `Accept-Language` 규칙을 따르고, 숨김·삭제 상품 제외, 카테고리·하위 카테고리, 정렬과 `SliceResponse` 규약은 그대로 적용한다. 일치하는 상품이 없으면 빈 Slice를 반환한다. 스토어프론트 검색 화면(#896)은 목록 요청에 `keyword`를 전달하고 같은 상품 목록 응답을 사용한다.

**전시 · 룩 · 사이즈표 표시 언어 (#20)** — 고객 메인 전시(`GET /api/v1/displays/main`), 룩 목록 · 상세 · 상품별 룩(`GET /api/v1/looks` · `/looks/{lookId}` · `/products/{productId}/looks`),
상품 사이즈표(`GET /api/v1/products/{productId}/size-chart`)도 같은 `Accept-Language` 규칙을 따르고 `Vary: Accept-Language` 를 싣는다(공개 캐시가 언어를 섞지 않게).
상품 카드의 이름은 상품 목록과 같은 언어 선택과 필드별 한국어 폴백을 따른다. 전시 안에 포함된 룩의 상품 카드에도 이 규칙이 적용된다.
상품 카드의 `saleStatus`, 전시의 `sectionType`, 사이즈표의 `baseUnit` · `displayUnit`은 요청 언어로 `name`과 `description`을 고른다. `code`는 고정이다.
전시 섹션 제목 · 본문, 룩 제목 · 설명, 사이즈표 템플릿 이름 · 칸 이름 · 안내는 저장된 원문을 반환한다.
어드민 · internal 응답과 어드민 전시 미리보기의 표시형 enum 메타데이터는 기존 한국어를 사용한다.

| enum | code | 영어 name |
|---|---|---|
| 전시 섹션 유형 | `HERO` · `PRODUCT_PICK` · `STORY` · `LOOK` · `DETAIL` | Hero · Product pick · Story · Look · Detail |
| 사이즈표 단위 | `CM` · `INCH` | Centimeters · Inches |

| code | 영어 name | 영어 description |
|---|---|---|
| `ON_SALE` | Available | This item is available for purchase. |
| `SOLD_OUT` | Sold out | This item is out of stock. |
| `STOP_SELLING` | No longer sold | This item is no longer sold. |

공개 전시의 `itemType` · `mediaType`, 상품 상세의 `images[].mediaType` · `customOrder.fields[].inputType`은 화면 분기용 문자열 코드다.
표시형 enum에서 FE는 `code`로 분기하고 `name`과 `description`을 표시한다(계약 검토자 `seonghoho`). [Enum 메타데이터 규약](coding-conventions.md#11-enum-metadata)
언어는 가격 · 통화 · 재고를 바꾸지 않는다. 가격 통화는 아래 고객 상세 · 목록 · 전시 · 룩의 `currency` 쿼리로만 고른다(언어와 독립).

**고객 상품 상세 명시 통화 (#20 C1)** — 정책 정본은 [usd-pricing-guide.md](usd-pricing-guide.md) §7 "C1 구현 범위"다. 목록과 전시 · 룩은 아래 C2a · C2b 표를 따른다.

| 항목 | 계약 |
|---|---|
| 요청 | `GET /api/v1/products/{productId}?currency=USD` — 선택. 생략하면 지금 응답 그대로(바이트 동일, `soldInCurrency` 키 없음) |
| 허용 값 | `store.selectable-currencies` 에 있는 `CurrencyCode` 이름과 정확히 같은 값(대문자). 기본 빈 목록 = 꺼짐, local · dev 는 `KRW,USD` |
| 400 `PRODUCT_009` | 빈 값 · 공백 · 소문자 · 모르는 통화 · 목록 밖 · 목록이 빔(꺼짐). 상품 존재와 무관하게 먼저 판정하고 메시지에 원문을 싣지 않는다 |
| 404 `PRODUCT_001` | 기존(없거나 숨긴 상품)과 함께, 그 통화 상품 가격이 없거나 그 통화로 파는 **보이는(은퇴 옵션이 아닌)** SKU 가 하나도 없는 상품 — "그 통화로 팔지 않음" |
| `skus[].salePrice` · `additionalPrice` | 명시 통화 요청에서 그 통화로 팔지 않는 SKU 만 `null`(실제 0 과 다름). FE 는 `MoneyItem \| null` 로 받는다 |
| `skus[].soldInCurrency: boolean` | 명시 통화 요청에만 있다. `false` 면 가격이 null 이고 그 통화로 고를 수 없다. `saleStatus`(품절 · 판매 종료)와 별개다 |
| 상단 `salePrice` · `listPrice` · `discountRate` · `saleStatus` | 그 통화로 파는 보이는 SKU 만으로 미지정과 같은 규칙으로 계산한다. 그 SKU 가 모두 판매 중지 · 품절이면 실제 상태(판매 종료 · 품절) 그대로다 |
| 기준통화와 같은 통화 | 미지정과 같은 값에 모든 SKU `soldInCurrency=true` |
| 구매 | 조회 전용. 장바구니 · 주문은 통화를 받지 않아 KRW 기준 상품은 KRW 로 주문된다 — FE 는 명시 통화일 때 상세 담기 · 바로 구매 · Shop the Look 담기 · 목록 · 카드 빠른 담기를 막고, 통화 선택 UI 와 같은 배포로 낸다(C3). 명시 통화 주문은 #20 D |
| 캐시 | 서버 캐시 없음. 컨트롤러는 `Cache-Control` 을 싣지 않는다(Security 기본 헤더 `no-cache, no-store, max-age=0, must-revalidate` 는 별개) · `Vary: Accept-Language`. `currency` 는 URL 쿼리라 캐시 키를 가른다(CDN 은 쿼리 포함 키, deploy-guide.md) |
| 해석 실패 | 가격 원천 drift · 손상은 기존 B4 와 같은 500 `COMMON_000` |

**고객 상품 목록 명시 통화 (#20 C2a)** — 정책 정본은 [usd-pricing-guide.md](usd-pricing-guide.md) §7 "C2 구현 범위 (C2a 목록)"다.

| 항목 | 계약 |
|---|---|
| 요청 | `GET /api/v1/products?currency=USD` — 선택. 생략하면 지금 응답 그대로(바이트 동일 — 질의 · 정렬 · 필드 무변경) |
| 허용 값 · 400 | 상세와 같은 `store.selectable-currencies` 판정. 고를 수 없으면 400 `PRODUCT_009` 이고 카테고리 · 상품을 읽지 않는다. 판정 순서: 파라미터 검증 오류(`PRODUCT_1xx` · `198`) → `PRODUCT_009` → 조회. `?currency=`(빈 값)도 400 |
| 담는 상품 | 숨김 · 삭제 제외에 더해 **그 통화로 파는 상품만** — 같은 통화 상세가 404 가 아닌 상품과 정확히 같다(기준통화가 그 통화이거나, 그 통화 상품 가격행과 그 통화로 파는 보이는 SKU 가 있다). 판매 종료 · 품절 상품은 남고 `saleStatus` 로 알린다 |
| 페이지 | 거른 뒤 자른다(offset 전 WHERE) — `hasNext` · 페이지 크기는 그 통화로 파는 상품 기준. 검색어 · 카테고리 조건은 지금과 같다 |
| 정렬 | `PRICE_ASC` · `PRICE_DESC` 는 **그 통화 기본 판매가**(기준통화면 상품 가격, 아니면 그 통화 상품 가격행), 같은 값끼리는 최신순(아이디 내림차순). `NEWEST` 는 그대로 |
| 카드 값 | `salePrice` · `listPrice` · `discountRate` · `hasOptionSurcharge` · `saleStatus` 를 그 통화 기본가 · 정가와 그 통화로 파는 SKU 의 추가금 · 판매 상태 · 재고로 미지정과 같은 규칙으로 계산한다 — 같은 통화 상세 상단 값과 같다. 금액 `currency` 는 요청 통화다. `hasOptionSurcharge` 는 **그 통화로 파는 판매중 SKU 의 추가금 최소 ≠ 최대**다(그 통화로 팔지 않는 SKU · 판매 중지 SKU 는 세지 않고, 품절 SKU 는 센다). 목록은 가격행을 PriceBook 으로 검증하지 않는다 — `PRICE_BOOK` 모드에서 가격행이 legacy 와 어긋난(drift) 상품은 목록에 있어도 상세가 500 `COMMON_000` 일 수 있다(D9 한계, 404 는 아니다) |
| 응답 모양 | 필드 추가 없음(`ProductListItemResponse` 그대로) |
| 구매 · 캐시 | 상세와 같다 — 조회 전용(C3 FE 가 목록 · 카드 빠른 담기를 막는다), `Vary: Accept-Language` 그대로, `currency` 는 URL 쿼리라 CDN 은 쿼리 포함 키 |

**고객 전시 · 룩 카드 명시 통화 (#20 C2b)** — [가격 가이드 §7](usd-pricing-guide.md#7-ae-단계와-승인-경계)의 C2b 계약을 따른다.

| 항목 | 계약 |
|---|---|
| 요청 | `GET /api/v1/displays/main`, `GET /api/v1/looks`, `GET /api/v1/looks/{lookId}`, `GET /api/v1/products/{productId}/looks`의 선택 쿼리 `currency` |
| 허용 값 · 400 | C1 · C2a와 같은 `store.selectable-currencies` 판정. 요청 검증 다음, 데이터 조회 전에 `400 PRODUCT_009`를 반환한다. 빈 값과 설정 비활성도 포함한다 |
| 카드 · 페이지 | 명시 통화로 파는 카드만 C2a와 같은 통화·금액·판매 상태로 표시한다. 구성 카드가 모두 제외된 룩은 `products: []`로 남고 룩 목록의 `hasNext`는 보이는 룩 기준이다 |
| 상품별 룩의 404 | 숨김·삭제·없는 앵커 상품과 명시 통화로 팔지 않는 앵커 상품은 `404 PRODUCT_001`. 앵커 판정은 룩 기능 플래그보다 먼저다 |
| 응답·캐시 | 통화 생략 시 기존 기준통화 카드 조회와 응답을 유지한다. `Cache-Control: max-age=60, public` · `Vary: Accept-Language`를 사용한다. CDN 캐시 키는 URL 쿼리를 포함한다 |
| FE 영향 | 기존 스토어프론트의 통화 미지정 호출은 기존 응답을 받는다. C3에서 명시 통화 조회를 연결할 때 캐시 키에 통화를 포함하고 조회와 구매 차단을 함께 적용한다 |

| 응답 | 필드 | 뜻 |
|------|------|----|
| 목록 `GET /api/v1/products` | `hoverImage` | 목록 카드 hover 용 두 번째 정지 이미지. 모양은 `thumbnail`(`ProductThumbnailItem`)과 같다. 대표 · 갤러리를 노출 순서 → 아이디 오름차순으로 세어 두 번째이고, 영상은 세지 않는다. 1장 이하면 `null` |
| 목록 `GET /api/v1/products` | `preorder: boolean` | 프리오더(예약 판매) 상품인가. `store.features.preorder` 가 꺼져 있으면 언제나 `false` |
| 상세 `GET /api/v1/products/{productId}` | `preorder: { expectedShipDate } \| null` | 프리오더가 아니거나 플래그가 꺼지면 `null`. `expectedShipDate` 가 `null` 이면 "발송일 추후 안내" |
| 상세 | `images[].mediaType` | `IMAGE` · `VIDEO`. 화면 분기용 제어 코드라 metadata 객체가 아니라 문자열이다(§11 예외) |
| 상세 | `images[].posterUrl` | VIDEO 의 재생 전 정지 이미지 URL. IMAGE 면 `null` |

- **날짜만 있는 값(`LocalDate`)은 ISO 날짜 문자열 `yyyy-MM-dd`(스토어 현지 날짜)로 내린다.** 시각(`Instant`)과 달리 시간대를 붙이지 않는다.
- 발송 예정은 고정 날짜("○월 ○일 순차 발송")다. 주문일 기준 일수는 맞춤 제작 `customOrder.leadTimeDays` 이고 서로 겹치지 않는다.
- 상세 `images[]` 는 갤러리 이미지와(`store.features.product-video` 가 켜져 있으면) 영상을 `displayOrder` → 아이디 오름차순으로 섞는다. 꺼지면 VIDEO 를 뺀다.
  대표 이미지(`thumbnail`)는 THUMBNAIL 만이다 — VIDEO 가 대표가 되지 않는다.
  목록 `hoverImage` 도 정지 이미지만 본다. 그 페이지 상품의 정지 이미지는 아이디 in 절 쿼리 한 번으로 읽고, 상품마다 다시 읽지 않는다.
- 프리오더 상품의 판매 가능 · 품절 판정과 재고 선점은 일반 상품과 같다. 화면에 발송 예정 안내만 더한다.
- 어드민 입력(#9 몫): 영상 · 포스터 URL 은 우리 오브젝트 스토리지 공개 URL(`STORAGE_PUBLIC_BASE_URL` 접두)만 받는다 — 외부 영상 URL 은 받지 않는다.
  VIDEO 는 포스터 필수(빈 문자열 거절), 그 밖에는 포스터를 받지 않는다. 프리오더가 아니면 발송 예정일을 받지 않는다(DB check 와 같은 규칙).
  유일 키는 유형별 `display_order` 라 GALLERY 와 VIDEO 가 같은 값을 가질 수 있다 — 어드민 등록은 갤러리 이미지 · 영상을 합친 순번을 매겨 동률을 만들지 않는다.

### 2-8. 어드민 응답 원칙 — 사용자는 쇼핑몰 운영자다 (#305)

어드민 콘솔을 쓰는 사람은 개발자가 아니라 **쇼핑몰 운영자(비개발자)** 다. 어드민 응답은 운영자가 읽고 판단하는 **업무 언어**만 담는다.

| 내는 것 | 내지 않는 것 (개발자 도구의 몫) |
|---------|------------------------------|
| 이름 · 상태(`{code, name, description}`) · 진행률 · 진행 문구 · 사람이 읽는 안내 문구 · 업무 시각 · 업무 금액 · 결과 파일 링크 · 운영자가 할 수 있는 동작 여부(예: `cancellable`) | 시도 횟수 · 재시도 상한 · 우선순위 · 멱등 키 · 입력 · 결과 원문(JSON) · 오류 코드 · 오류 원문 · 스택 · 워커 · 호스트 정보 · 내부 버전 |

- **실패는 안내 문구로 알린다** — 오류 코드를 그대로 내지 않고, 운영자가 다음에 할 일(다시 요청 · 범위 줄이기 · 파일 확인 · 관리자 문의)을 적은 문장으로 바꾼다.
  코드 → 문구 매핑은 그 기능이 갖는다(예: 작업은 핸들러의 `failureNotice` → 엔진 공통 문구 → 일반 문구 순, `JobQueryProcessor`).
- 기술 진단(왜 실패했나 · 몇 번 시도했나 · 어떤 입력이었나)은 로그 · 대시보드(Grafana) · 메시징 콘솔(Kafka UI, #304)에서 본다 — 어드민 API 로 열지 않는다.
- 운영자가 거를 때 쓰는 코드 값(작업 종류 코드 · 상태 코드)은 낼 수 있다 — 표시는 이름(`typeName` · `status.name`)으로 한다.
- 이미 있는 어드민 API 도 이 기준으로 본다. 검토는 `/backend-api-check` 의 점검 항목이다.
- 처음 적용한 곳: 어드민 작업 API(§7-1).

### 2-9. 메인 전시 (product-service, #63)

전시 · 룩 공용 이미지 업로드(#508): `AdminAuthority.CATALOG_MANAGE` `POST /api/v1/admin/displays/image-uploads`는
`{contentType, contentLength}`를 받아 201 `{uploadKey, uploadUrl, method, headers, expiresAt}`를 반환한다.
반환한 헤더로 PUT한 뒤 같은 관리자가 `POST /api/v1/admin/displays/image-uploads/{uploadKey}/confirm`(본문 없음)을 호출하면
200 `{publicUrl, contentType, contentLength}`를 받는다. 모두 Response 봉투이며 성공 응답은 no-store다.
JPEG · PNG · WebP, 1바이트~10MiB만 허용한다. 업로드 키는 canonical lowercase UUID.ext basename이다.
잘못된 키/형식/크기는 400, 없는 객체/타인 namespace는 동일 404, 원본 변경은 409, 비활성/저장소 실패는 503(MEDIA_UPLOAD_ 접두어)다.
확정 publicUrl을 기존 전시 pcUrl/mobileUrl 또는 룩 image.url에 저장한다. width/height는 모르면 생략하며 서버에서 계산하지 않는다.
전시 영상 업로드(#796): 같은 권한 · 흐름 · 응답으로 `POST /api/v1/admin/displays/video-uploads`와
`POST /api/v1/admin/displays/video-uploads/{uploadKey}/confirm`을 둔다. MP4(video/mp4)만, 1바이트~100MiB이고 키는 `UUID.mp4`다.
확정은 HEAD 크기 · MIME과 앞부분 ISO BMFF ftyp box(MP4 계열 brand)를 검증한다. 영상 오류 코드는 MEDIA_UPLOAD_008~012 · 107~110이고, 이미지와 같이 쓰는 002 · 005(409) · 103 · 104도 돌려준다.
확정 publicUrl은 전시 VIDEO의 pcUrl/mobileUrl에 넣고, 대표 사진(pcPosterUrl/mobilePosterUrl)은 이미지 업로드 API의 publicUrl을 넣는다.
조건부 검증/복사, 보관 정책과 FE 흐름의 정본은 [display-media-upload-guide.md](display-media-upload-guide.md)다.

메인 화면의 섹션(블록)을 어드민이 바꾼다. 섹션 유형은 브랜드와 무관한 블록 이름(`HERO` · `PRODUCT_PICK` · `STORY` · `LOOK` · `DETAIL`)이고,
브랜드 문구는 섹션의 **제목 값**이다 — 코드에 고객사 이름 · 문구를 두지 않는다(`architecture-guide.md` §9). 이 유형은 페이지 빌더(#74)의 블록으로 그대로 옮긴다.

| 경로 | 권한 | 성공 | 주요 오류 |
|------|------|------|-----------|
| `GET /api/v1/displays/main` | `permitAll()` | 200 노출 중인 섹션 목록 · `Cache-Control: max-age=60, public` | 400 `PRODUCT_009` |
| `POST /api/v1/admin/displays/preview` | `CATALOG_MANAGE` | 200 현재 노출 가능한 초안 · 고객 메인과 같은 JSON · `Cache-Control: no-store` | 400 `PRODUCT_047~054` · `DISPLAY_001~002` · 검증 `PRODUCT_140~168` · `DISPLAY_101~102` · 503 `PRODUCT_055` |
| `GET /api/v1/admin/displays/sections` | `CATALOG_READ` | 200 전체 섹션(비노출 · 기간 밖 포함, 배열 순서 = 노출 순서, `liveStatus` 파생) | — |
| `GET /api/v1/admin/displays/sections/{sectionId}` | `CATALOG_READ` | 200 | 404 `PRODUCT_046` |
| `POST /api/v1/admin/displays/sections` | `CATALOG_MANAGE` | 201 — 순서는 마지막 + 1 | 400 `PRODUCT_047~054` · `DISPLAY_001~002` · `DISPLAY_101~102` · 409 `PRODUCT_056` · `PRODUCT_058` · 503 `PRODUCT_055` |
| `PUT /api/v1/admin/displays/sections/{sectionId}` | `CATALOG_MANAGE` | 200 — 섹션 필드 · 아이템 전체 교체 | 위와 같음 + 404 `PRODUCT_046` |
| `DELETE /api/v1/admin/displays/sections/{sectionId}` | `CATALOG_MANAGE` | 200 — 아이템도 지운다. 남은 순서를 다시 매기지 않는다 | 404 `PRODUCT_046` · 409 `PRODUCT_058` |
| `PATCH /api/v1/admin/displays/sections/order` | `CATALOG_MANAGE` | 200 새 순서의 전체 목록 — 본문 `{sectionIds}` 는 현재 전체 집합과 같아야 한다 | 400 `PRODUCT_057` · 409 `PRODUCT_058` |

- **저장 전 미리보기(#340)**: 본문 `{sections: [DisplaySectionUpsertRequest, ...]}` 은 전체 초안이며 최대 50개, 빈 배열을 허용한다.
  `sections` 누락 · null 은 400 `PRODUCT_166`, 50개 초과는 `PRODUCT_167`, null 원소는 `PRODUCT_168`이다. 중첩 요청은 기존 `PRODUCT_140~165` 검증을 그대로 쓴다.
  숨김 · 기간 밖 초안도 모든 섹션 규칙(`PRODUCT_047~054`, 미디어 미설정 `055`)과 상품 존재를 확인한다. 없는 상품은 `050`, 숨긴 상품은 허용 후 고객 카드에서 제외한다.
  응답은 `DisplayMainResponse`와 같은 섹션 · 미디어 · 상품 카드 JSON 형태다. 현재 서버 Clock으로 노출을 판정하며 임의 시각 파라미터는 받지 않는다.
  섹션과 아이템은 요청 배열 순서다. `sectionId`는 `preview-section-<섹션 인덱스>`, `itemId`는 `preview-item-<섹션 인덱스 * 30 + 아이템 인덱스>`인 임시 문자열이다.
  필터 전 배열 위치를 쓰므로 필터 후 번호가 건너뛸 수 있다. 저장 식별자가 아니므로 저장 · 수정 요청의 식별자로 쓰면 안 된다. 상품 · 이미지 식별자는 실제 식별자다.
  전시 DB 읽기 · 쓰기 · 잠금과 Snowflake 발급은 없고 상품과 참조 룩을 bulk 조회한다. DB의 현재 전시 구성과 합치지 않는다. 응답은 `no-store`다.
  FE 영향 · 계약 리뷰어: `seonghoho` — 어드민 인증 BFF에서 preview를 호출하고 결과를 기존 미리보기 렌더러에 전달한다. 임시 ID는 저장 ID와 구분한다.
  storefront 공개 action으로 ADMIN 자격증명을 전달하거나 해당 API 인가를 완화하지 않는다. 어드민 관리 조회의 metadata 형태와 달리
  미리보기의 `itemType` · `mediaType`은 고객 메인처럼 문자열이며 고객/어드민 DTO·Presenter는 분리한다.
- **노출 조건**: `visible` 이고 `startAt ≤ now < endAt`(둘 다 비면 제한 없음). 섹션 · 아이템은 순서 → 아이디 오름차순이다.
  시각은 마이크로초로 잘라 저장 · 판정한다(DB `timestamp(6)` 과 같은 값). 0001 ~ 9999년 밖은 400 `PRODUCT_165`.
- **아이템**: `MEDIA`(PC · 모바일 주소 따로, 모바일이 없으면 PC, VIDEO 는 PC 포스터 필수), `PRODUCT`(상품 아이디), `LOOK`(룩 아이디)이다.
  HERO 미디어 1~10 · PRODUCT_PICK 상품 1~20 · STORY 미디어 0~10 · LOOK 룩 참조 1~10 · DETAIL 미디어 1~10, 섹션당 아이템 30 · 섹션 50 상한이다.
  LOOK 섹션은 `{itemType:"LOOK", lookId:"...", caption?:"..."}`만 받으며 미디어 · 상품을 직접 저장하지 않는다(#372). 같은 섹션의 중복 룩은 400 `DISPLAY_002`다.
- **메인 Shop the Look의 단일 원천**은 §2-11의 룩(`Look` · `LookItem`)이다. 전시는 배치 · 노출 기간 · 룩 참조 순서만 소유한다.
  고객/미리보기 LOOK 아이템은 `{itemId, itemType:"LOOK", media:null, product:null, look:{lookId,title,description,image:{url,width,height,altText},products:[상품 카드]},caption}`이다.
  룩의 현재 이미지와 구성 순서로 펼치며, 카드는 상품 목록 및 고객 룩 API와 같은 값이다. 섹션의 제목 · 링크 등은 전시 설정을 유지한다.
  `store.features.looks=false` · 숨긴 룩 · 삭제/읽는 사이 삭제된 룩은 아이템에서 빠진다. 모두 빠지면 섹션은 `items:[]`로 남는다.
  룩은 남아 있고 구성 상품만 모두 숨김/삭제되면 `look.products:[]`로 남긴다. 응답 캐시(60초) 동안 변경 전 값이 보일 수 있다.
  어드민 쓰기와 미리보기는 숨긴/기간 밖 섹션도 룩 존재를 확인한다(없는 룩 400 `DISPLAY_001`). 숨긴 룩도 참조 가능하며 기능 플래그와 무관하다.
  어드민 조회는 `lookId` 문자열을 반환하고 삭제된 룩도 원래 참조 ID를 유지한다. 존재 확인 직후 삭제되는 경쟁은 dangling 참조를 허용하고 고객 조회에서 제외한다.
  이관 전 미디어+상품 LOOK은 어드민 읽기 · 삭제만 유지하고 고객 응답에서 섹션 전체를 제외한다. 새 저장/미리보기는 400 `PRODUCT_047`이다.
  기존 데이터 전환 및 BE/FE 동시 배포는 [LOOK 참조 전환 가이드](display-look-migration.md)를 따른다. 자동 추측 변환은 하지 않는다.
- **상품 카드**는 고객 상품 목록 항목과 같은 필드 · 같은 계산(`ProductSaleSummary`)이다 — `hoverImage` 포함. `DisplayProductCardParityTest` 가 두 응답을 비교한다.
  숨긴 상품 아이템은 고객 응답에서 빠지고, 그래서 `PRODUCT_PICK` 이 비어도 섹션은 남는다. 숨긴 상품도 등록은 된다(없는 상품만 400 `PRODUCT_050`).
- **미디어 주소**는 스토리지 공개 주소(`store.media.public-base-url` ← `STORAGE_PUBLIC_BASE_URL`) 아래만 받는다. 키는 `[A-Za-z0-9._~-/]` 와 `%XX` 만,
  `..` · `//` · 쿼리 · 프래그먼트 금지(400 `PRODUCT_054`). 공개 주소가 없으면 미디어가 있는 쓰기를 503 `PRODUCT_055` 로 닫는다. 판정은 쓰기 시점에만 한다 —
  공개 주소(CDN)를 바꾸면 저장된 주소는 그대로다.
- **링크**는 `/` 로 시작하는 상대 경로 또는 https 만(`//host` · `javascript:` · 백슬래시 · 공백 거절). https 의 호스트는 가리지 않는다 — FE 는 외부 링크에
  `rel="noopener noreferrer"` 를 붙인다.
- **모든 문구(제목 · 부제 · 본문 · 링크 문구 · caption · altText)는 평문이다.** HTML 로 해석하지 않는다 — FE 는 텍스트 노드로만 렌더하고 개행은
  `white-space` 로 처리한다. 제어 문자는 400 `PRODUCT_164`(본문만 개행 · 탭 허용). 길이는 UTF-16 코드 유닛 기준이다.
- **동시성**: 쓰기 4종은 전체 섹션 행 잠금(5초) 뒤 다시 읽어 판정하고 마지막 쓰기가 이긴다(§2-5 카테고리와 같다). 섹션이 0개일 때만 동시 생성이 직렬화되지 않아
  둘 다 순서 0 을 받는다 — 아이디 순으로 정렬되고 순서 변경으로 정리된다.
- **캐시**: `public` 은 공개 · 사용자 무관 · 개인정보 없는 응답에만 쓴다. 고객 메인은 1분 늦어도 가격 · 재고를 상세 · 주문이 다시 계산하므로 결제 금액을 바꾸지 않는다.
  공개 메인 응답은 §2-7의 언어 규칙에 따라 `Vary: Accept-Language`를 싣는다. 통화별 응답이 생기면 같은 방식으로 나눈다.
  어드민 미리보기(`POST /api/v1/admin/displays/preview`)는 `Cache-Control: no-store`와 한국어 enum 메타데이터를 사용한다.
- 오류 코드: `PRODUCT_046`(섹션 없음 404) · `047`(유형이 받지 않는 아이템) · `048`(아이템 수 범위) · `049`(상품 중복) · `050`(없는 상품) · `051`(기간) ·
  `052`(링크 주소) · `053`(문구만 있는 링크) · `054`(미디어 주소) · `055`(공개 주소 미설정 503) · `056`(섹션 상한 409) · `057`(순서 변경 집합) · `058`(잠금 409).
  룩 참조 오류는 `DISPLAY_001`(없는 룩) · `DISPLAY_002`(중복), 요청 검증은 `DISPLAY_101`(양수 룩 ID) · `DISPLAY_102`(LOOK은 lookId만 필수)다.
  기존 검증 코드는 `PRODUCT_140~168`(`DisplayValidationMessage`). 번호 공간 `PRODUCT_` 를 `ProductErrorCode` · `DisplayErrorCode` · `SizeChartErrorCode`(059~, §2-10)가 나눠 쓴다 — 새 번호는 세 클래스를 모두 보고 고른다.
  **검증 대역 `PRODUCT_1xx` 는 소진됐다** — 새 컨텍스트는 자기 접두어를 연다(룩은 `LOOK_`, §2-11 · SKU 원가는 `SKU_COST_`, §2-12 · `coding-conventions.md` §8-2).
- 계층 — display Facade는 product의 Processor(`ProductListProcessor.summarizeVisible` · `ProductLookupProcessor`)와 look의 Processor(`LookProcessor.existingIds` · `LookWebProcessor.getVisibleContentsByIds`)를 조합한다(H8).
  display Processor에는 domain(`ProductSummary` · `LookContent`)만 넘기고 다른 컨텍스트의 Info/DTO/Presenter는 공유하지 않는다.
  룩 머리는 상한 100개인 전체 조회에서 참조만 골라 아이템을 한 번에 읽는다. 모든 직접 상품과 참조 룩의 상품 ID를 합쳐 상품 카드를 한 번만 조회한다.
  상품 카드의 `customOrder` · `preorder` 는 목록과 같은 플래그 판정(#61)이다.
- **어드민 응답은 운영자 언어다(#305).** 순서는 배열 순서로만 전하고 내부 순서 번호(`displayOrder`, 삭제 뒤 빈 번호가 남는다) · 저장마다 새로 발급되는
  아이템 아이디는 내지 않는다. `itemType` · `mediaType` 은 `{code,name,description}`(미디어 · 상품 · 룩 참조, 이미지 · 영상)이고 — 고객 응답은 분기용 문자열 그대로 —
  노출 상태는 `liveStatus`(LIVE 노출 중 · HIDDEN 숨김 · SCHEDULED 예정 · ENDED 종료, 숨김이 기간보다 앞선다)로 낸다. 고객 메인 노출과 같은 판정(`DisplaySection.liveStatusAt`)이다.
  요청은 code 문자열로 받는다.

#### 어드민 대용량 멀티파트 업로드 (#1820)

`/api/v1/admin/displays/multipart-uploads`에서 세션 생성·조회, 이미 전송한 조각 조회, part PUT 주소 발급, 완료, 취소를 제공한다. 최초 생성은 201이고 같은 요청의 멱등 재요청과 나머지 작업은 200이다. 성공 응답에는 `Cache-Control: no-store`를 적용한다. 완료 응답은 비공개 격리 세션의 상태를 제공한다. [요청·응답과 오류 계약](display-media-upload-guide.md#대용량-멀티파트-업로드-1820)

### 2-10. 상품 사이즈표 (product-service, #216)

상품 상세 본문에는 사이즈표를 넣지 않는다. 공개 상품 상세 계약(#9)과 갈라 두어, 표가 없어도 상세 응답이 바뀌지 않게 한다.
부모 상품당 0~1개인 선택 하위 리소스다(§2-2). 고객 · 어드민 DTO 를 공유하지 않는다. 아이디는 문자열이다.
Idempotency-Key · 작성자 칸은 없다. 치수는 금액이 아니라 `numeric(10,2)` JSON number 다.

| 경로 | 권한 | 성공 | 주요 오류 |
|------|------|------|-----------|
| `GET /api/v1/admin/size-chart-templates?page=&size=` | `CATALOG_READ` | 200 `PageResponse` 요약 `{templateId, name, baseUnit, columnCount}` — 최신순(아이디 내림차순). page/size 기본 0/20, size 1~100 | 400 `PRODUCT_101` · `PRODUCT_102` |
| `GET /api/v1/admin/size-chart-templates/{templateId}` | `CATALOG_READ` | 200 항목 포함 | 404 `PRODUCT_059` |
| `POST /api/v1/admin/size-chart-templates` | `CATALOG_MANAGE` | 201 생성한 템플릿 | 400 `PRODUCT_060` · `PRODUCT_061` · `PRODUCT_100` · `PRODUCT_170~182` |
| `PUT /api/v1/admin/size-chart-templates/{templateId}` | `CATALOG_MANAGE` | 200 전체 교체 | 404 `PRODUCT_059` · 409 `PRODUCT_062` · `PRODUCT_072` · 400 `PRODUCT_060` · `PRODUCT_061` · `PRODUCT_071` |
| `DELETE /api/v1/admin/size-chart-templates/{templateId}` | `CATALOG_MANAGE` | 200 `dataBody: null` — 항목과 삭제한 상품의 남은 사이즈표까지 행 삭제 | 404 `PRODUCT_059` · 409 `PRODUCT_063` · `PRODUCT_072` |
| `GET /api/v1/admin/products/{productId}/size-chart` | `CATALOG_READ` | 200 저장 값. 숨긴 상품 포함. 표가 없으면 `dataBody: null` | 404 `PRODUCT_064` |
| `PUT /api/v1/admin/products/{productId}/size-chart` | `CATALOG_MANAGE` | 200 전체 교체(없으면 생성). 값은 저장 단위 그대로 | 404 `PRODUCT_064` · 400 `PRODUCT_065~070` · `PRODUCT_183~197` · 409 `PRODUCT_072` · `PRODUCT_073` |
| `GET /api/v1/products/{productId}/size-chart?unit=` | `permitAll()` | 200. `unit` 생략 시 저장 단위. `unit=CM\|INCH` 이면 그 단위로 바꾼 값. 표가 없으면 `dataBody: null` | 404 `PRODUCT_001`(없거나 숨긴 상품) · 400 `PRODUCT_198`(unit) |

- **템플릿**: `{name, baseUnit, columns:[{name, description?, displayOrder}]}`. 항목 1~20. 이름 1~50, 항목 이름 1~30, 설명 200(nullable), `displayOrder` 0 이상.
  이름 · 순서가 템플릿 안에서 겹치면 400 `PRODUCT_060` · `PRODUCT_061`. `baseUnit` 은 `CM` · `INCH` 이고 치수를 저장하는 단위다.
- **쓰는 중**은 삭제하지 않은 상품(숨김 · 판매 종료 포함)의 사이즈표가 이 템플릿을 쓴다는 뜻이다. 상품은 soft delete 라 삭제한 상품의 사이즈표도 행이 남지만, 템플릿 삭제 · 수정을 막지 않는다(#1909).
- **쓰는 중인 템플릿 수정**: 쓰는 중이면 `baseUnit` 변경과 항목 추가 · 삭제는 409 `PRODUCT_062` 다. 본문에 기존 `columnId` 를 실어 이름 · 설명 · 순서만 바꾼다. 사이즈표가 하나라도 있으면(삭제한 상품의 것 포함) 같은 `columnId` 를 두 번 보낸 입력은 400 `PRODUCT_071` 이다.
  사이즈표가 하나도 없으면 항목을 새 아이디로 통째로 다시 만든다(요청의 `columnId` 는 쓰지 않는다).
  삭제한 상품의 사이즈표만 있으면 구조가 같은 수정은 항목 아이디를 유지하고, 구조가 바뀌는 수정은 남은 사이즈표를 지운 뒤 항목을 다시 만든다.
- **템플릿 삭제**: 쓰는 중이면 409 `PRODUCT_063` 이다. 아니면 삭제한 상품의 남은 사이즈표(칸 · 행 · 표)와 항목 · 템플릿을 한 트랜잭션에서 지운다.
  그 뒤 삭제한 상품의 어드민 사이즈표 조회는 `dataBody: null` 이고, AI 초안은 적용할 때 409 로 끝난다 — 초안의 템플릿이 지워지거나 바뀌었으면 `SIZE_CHART_DRAFT_006`, 초안의 템플릿은 그대로인데 기준 사이즈표만 지워졌으면 `SIZE_CHART_DRAFT_007` 이다.
- **상품 사이즈표**: `{templateId, note?, rows:[{sizeLabel, displayOrder, cells:[{columnId, value}]}]}`. 행 1~30. 사이즈 이름 1~20, note 500(nullable).
  각 행은 그 템플릿의 항목을 빠짐없이 한 번씩 담는다. 모르는 `columnId` · 누락 · 한 행 안의 중복은 400 `PRODUCT_066` · `PRODUCT_067` · `PRODUCT_068`.
  사이즈 이름 · 순서 중복은 400 `PRODUCT_069` · `PRODUCT_070`. 값은 0 초과 9999.99 이하, 소수 둘째 자리까지(400 `PRODUCT_197`).
  템플릿이 없으면 경로가 아니라 본문 참조라 400 `PRODUCT_065` 다. 어드민 경로의 상품이 없으면 404 `PRODUCT_064` — 상품 상세의 `PRODUCT_001` 을 재사용하지 않는다. 숨긴 상품은 있는 상품이다.
- **고객 조회**: 없거나 숨긴 상품은 상품 상세와 같이 404 `PRODUCT_001` 이다. 보이는 상품에 표가 없으면 200 · `dataBody: null` 이다. 어드민 조회도 표가 없으면 200 · `dataBody: null` 이다(상품 자체가 없을 때만 404).
- **단위**: 저장은 템플릿 `baseUnit` 그대로다. 변환은 고객 응답에서만 한다. `unit` 을 빼면 `displayUnit` 은 저장 단위와 같고 값은 그대로다(scale 을 다시 매기지 않는다).
  `unit=CM` 또는 `INCH` 이면 1 인치 = 2.54 센티미터, 소수 둘째 자리 반올림(`HALF_UP`)한 값을 `displayUnit` 기준으로 낸다. 어드민 응답은 항상 저장 값이고 `displayUnit` 을 내지 않는다.
  단위는 판매 상태와 같이 `{code, name, description}` 다. 잘못된 `unit` 은 400 `PRODUCT_198` 이고, 본문 enum 이 아니면 400 `PRODUCT_100` 이다.
- **순서 번호는 응답에 넣는다.** 수정 본문이 `displayOrder` · `columnId` 를 다시 받아야 해서다(전시 §2-8 이 내부 순서를 숨기는 것과 다르다). 표 · 행 아이디는 저장마다 다시 매길 수 있어 내지 않는다.
- **동시성**: 템플릿 행을 먼저 잠그고 그다음 상품 표 행을 잠근다(5초). 남은 사이즈표를 지울 때도 템플릿 → 표(아이디 순서)로 잠근 뒤 칸부터 지운다. 잠금을 못 얻으면 409 `PRODUCT_072`. 다른 템플릿 잠금을 잡은 저장이 같은 상품에 먼저 커밋되면 409 `PRODUCT_073` 이다. 마지막 쓰기가 이긴다.
- 오류 코드: `PRODUCT_059`(템플릿 없음 404) · `060`(항목 이름 중복) · `061`(항목 순서 중복) · `062`(사용 중 구조 변경 409) · `063`(사용 중 삭제 409) ·
  `064`(어드민 상품 없음 404) · `065`(본문 템플릿 없음 400) · `066`(모르는 항목) · `067`(항목 누락) · `068`(행 안 항목 중복) · `069`(사이즈 이름 중복) ·
  `070`(사이즈 순서 중복) · `071`(항목 아이디 중복) · `072`(잠금 409) · `073`(상품 표 유니크 409).
  필드 검증은 `PRODUCT_170~197`(`SizeChartValidationMessage`). page · size 는 서비스 공용 `PRODUCT_101` · `PRODUCT_102` 다.
- **감사 (#163)** — 템플릿 생성 · 수정 · 삭제와 상품 사이즈표 저장의 성공 · 실패를 `admin.audit` 한 줄로 남긴다(`security-guide.md` §11-4 — `SIZE_CHART_TEMPLATE_CREATE` ·
  `SIZE_CHART_TEMPLATE_UPDATE` · `SIZE_CHART_TEMPLATE_DELETE` 대상 `size-chart-template:<id>`(만들지 못한 생성은 `-`), `PRODUCT_SIZE_CHART_REPLACE` 대상 `product:<productId>`).
  행위자는 access 토큰의 memberId 다. 본문 검증 400 · 401 · 403 은 남기지 않는다. 치수 · 항목 값은 싣지 않는다.
- **게이트웨이**: 상품 사이즈표는 기존 `products/**` 로 라우팅된다. 템플릿 접두어 `/api/v1/admin/size-chart-templates/**` 는 §1-2 와 `ServiceRoute.PRODUCT` 에 함께 있다.

#### AI 사이즈표 초안 (#217, TEXT · IMAGE 단계)

기존 GET/PUT 사이즈표 응답은 유지한다. 새 초안은 AI 결과를 상품 표에 바로 쓰지 않고 운영자가 검토·수정한 뒤 적용한다.
TEXT 는 승인된 측정 항목 어휘만 받는다. IMAGE 는 관리 키 상품 이미지만 받고 플래그 `size-chart.draft.image-enabled`(기본 `false`)로 닫혀 있다 —
닫혀 있으면 IMAGE 생성 · 이미지 후보 · 확인 모두 400 `SIZE_CHART_DRAFT_011` 이다. TEXT 후보는 `GET /api/v1/admin/products/{productId}/size-chart/text-sources`(CATALOG_READ), 일괄 제출은 `POST /api/v1/admin/size-chart-drafts/batches`(CATALOG_MANAGE, 최대 10개)다. 둘 다 no-store다. 배치는 항목별 UUID·성공/실패·재시도 가능 여부를 반환하고 중복 상품·키는 부작용 전에 거절한다. 선택 TEXT는 sourceText 및 textSelection의 sourceId·bodyHash를 현재 본문 후보와 대조한다. 기존 단건 해시·입력·적용과 IMAGE 승인 계약은 유지한다. 정본은 [AI 사이즈표 계약](ai-size-chart-guide.md)이다.

| 경로 | 권한 | 성공·주요 오류 |
|---|---|---|
| `POST /api/v1/admin/products/{productId}/size-chart/drafts` | `CATALOG_MANAGE` | UUID `Idempotency-Key` 필수. `{templateId,mode:TEXT,sourceText}` 또는 `{templateId,mode:IMAGE,images:[{sourceId,approvedContentHash}](1~4장),personalInfoRemovedConfirmed:true}` → 202 `{draftId,jobId}`. 결합이 불명확하면 503 `SIZE_CHART_DRAFT_501` + 복구용 `Location`. 승인 뒤 이미지가 바뀌었으면 409 `SIZE_CHART_DRAFT_015` |
| `GET /api/v1/admin/products/{productId}/size-chart/image-sources` | `CATALOG_READ` | 200 `[{sourceId,previewUrl,eligible,reason{code,name,description}}]`. 이미지를 내려받지 않는다 |
| `GET /api/v1/admin/products/{productId}/size-chart/image-sources/{sourceId}/inspection` | `CATALOG_MANAGE` | 200 `{sourceId,contentHash,contentType,contentLength}`. 승인 흐름이고 최대 5MiB 를 읽어 GET 이지만 관리 권한이다 |
| `GET /api/v1/admin/products/{productId}/size-chart/text-sources` | `CATALOG_READ` | 200 `[{sourceId,bodyHash,sourceText}]`. 국문·영문 본문의 엄격 검사한 표만. 자유 문장·개인정보·숨김·병합 셀·중첩 표는 블록째 제외 |
| `POST /api/v1/admin/size-chart-drafts/batches` | `CATALOG_MANAGE` | `{items:[{productId,idempotencyKey,input}]}`(1~10개, input 은 단건 생성 본문) → 200 `{items:[{productId,idempotencyKey,draftId,jobId,errorCode,retryable}]}`(요청 순서). 0개·10개 초과·중복 상품·중복 UUID 는 부작용 전 400 `SIZE_CHART_DRAFT_118` |
| `GET /api/v1/admin/size-chart-drafts?productId=&requestedByMe=&page=&size=` | `CATALOG_READ` | 200 최신순 `PageResponse`. operations 항목별 조회 없음 |
| `GET /api/v1/admin/size-chart-drafts/{draftId}` | `CATALOG_READ` | 200 템플릿·구조화 후보·경고·상태·버전. 만료 410 `SIZE_CHART_DRAFT_005` |
| `POST /api/v1/admin/size-chart-drafts/{draftId}/refresh` | `CATALOG_MANAGE` | 200 확정 작업 결과를 초안에 반영. 진행 중이면 기존 상태 반환 |
| `POST /api/v1/admin/size-chart-drafts/{draftId}/apply` | `CATALOG_MANAGE` | `{expectedDraftVersion,correctedChart,acknowledgedWarningIds}` → 200 적용 영수증. 최신 표·템플릿과 충돌하면 409 |

모든 초안 응답은 `Cache-Control: no-store`이며 ID와 중첩 열 ID는 문자열이다. 상세에는 원문 입력·프롬프트·요청 해시를 내지 않는다.
GET은 product의 저장 상태만 읽는다. 작업 완료는 기존 operations 작업 알림으로 확인하고 refresh를 명시적으로 호출한다.
같은 운영자·키·정규 입력은 보관 기간 안에 같은 draft/job을 돌려주고, 다른 입력은 409 `SIZE_CHART_DRAFT_002`다.
IMAGE 오류: 기능 닫힘 400 `011`, 이 상품에 없는 이미지 404 `012`, 쓸 수 없는 이미지 400 `013`, 형식·크기(JPEG·PNG·WebP, 5MiB) 400 `014`,
승인 뒤 변경 409 `015`, internal 생성 이미지 변경 410 `016`(재시도 불가), 이미지 저장소 장애 503 `504`.
IMAGE 필드 검증: 이미지 수·중복 `112`, 이미지 아이디 `113`, 확인값 `114`, 개인정보 확인 `115`, IMAGE에 텍스트 `116`, TEXT에 이미지 `117`.
일괄·선택 TEXT: 배치 구조 400 `118`, textSelection 형식 400 `119`, 항목 UUID 400 `120`, 본문 후보 변경 409 `017`. 항목 하나의 필드 오류도 의도적으로 배치 전체 400 이다.
접수 뒤 항목 오류는 항목의 `errorCode` 로만 싣는다 — 단건과 같은 코드 체계(업무 오류는 `001`·`003`·`030` 등으로 매핑, 예상하지 못한 오류는 `505` 재시도 가능).
응답 `idempotencyKey` 는 정규화한 소문자 UUID 다. 실패 항목만 같은 운영자·UUID·입력으로 다시 보낸다. 사전 벌크 조회 장애는 배치 전체 503 `505` 다.
항목마다 작업 등록(최대 약 5s)을 순서대로 불러 10개면 게이트웨이 10s 를 넘길 수 있다. 504·네트워크 오류면 **같은 본문(같은 키) 전체를 그대로 다시 보낸다** — 키를 새로 만들면 초안이 중복된다.
내용과 product 측 멱등 키는 기본 7일이다. 만료 직후 상세·refresh·apply는 410, 목록은 제외한다.
동일 키를 만료 뒤 자동 재시도하면 새 유료 작업이 생길 수 있으므로 FE는 만료된 키를 재사용하지 않는다.
apply는 기존 #216의 완전한 행·칸 검증과 캡처한 템플릿·표 revision을 확인하고, 표 교체와 초안 영수증을 한 트랜잭션으로 저장한다.
생성 경로는 기존 `products/**`, 목록·상세·refresh·apply는 `ServiceRoute.PRODUCT`의 새 `size-chart-drafts/**` 접두어다.

### 2-11. 룩 — Shop the Look (product-service, #62)

룩 대표 이미지의 브라우저 업로드는 §2-9의 공용 발급 → PUT → 확정 흐름을 사용한다(#508).
룩 생성/수정은 기존 image.url 공개 URL 계약을 유지하며 치수는 선택 입력이다.

룩은 대표 이미지 한 장과 구성 상품 1~20개의 묶음이다. 어드민이 만들고 순서를 정한다. 메인 전시의 `LOOK` 섹션(§2-9)은 이 룩의 ID를 참조한다. 화보와 구성 상품은 여기 한 곳에서 관리한다.
고객 노출은 기능 플래그 `store.features.looks`(기본 꺼짐)가 정하고, 어드민 API 는 플래그와 무관하게 동작한다(켜기 전에 미리 만들어 둔다, `architecture-guide.md` §9).
플래그 · 숨긴 룩 판정은 고객 조회 Processor(`LookWebProcessor`) 한 곳에서만 한다 — 어드민 Processor(`LookProcessor`)에 섞지 않는다.

| 경로 | 권한 | 성공 | 주요 오류 |
|------|------|------|-----------|
| `GET /api/v1/looks?page=&size=` | `permitAll()` | 200 `SliceResponse` `{contents:[{lookId, title, image, products}], hasNext}` — 보이는 룩, 노출 순서. page/size 기본 0/20, size 1~100 · `Cache-Control: max-age=60, public` | 400 `PRODUCT_009` · `PRODUCT_101` · `PRODUCT_102` · `PRODUCT_198` |
| `GET /api/v1/looks/{lookId}` | `permitAll()` | 200 `{lookId, title, description, image, products}` · 같은 캐시 | 404 `LOOK_001`(없음 · 숨김 · 플래그 꺼짐) · 400 `PRODUCT_009` · `LOOK_118` · `PRODUCT_198`(숫자 아님) |
| `GET /api/v1/products/{productId}/looks` | `permitAll()` | 200 `{looks:[...목록 항목과 같은 모양]}` — 상품이 든 보이는 룩 전체, 노출 순서 · 같은 캐시 | 404 `PRODUCT_001`(없거나 숨긴 상품 또는 선택 통화 미판매, 플래그보다 먼저) · 400 `PRODUCT_009` · `PRODUCT_198`(숫자 아님) |
| `GET /api/v1/admin/looks` | `CATALOG_READ` | 200 전체(숨김 포함, 최대 100개, 배열 순서 = 노출 순서) `{looks:[...]}` | — |
| `GET /api/v1/admin/looks/{lookId}` | `CATALOG_READ` | 200 | 404 `LOOK_001` · 400 `LOOK_118` |
| `POST /api/v1/admin/looks` | `CATALOG_MANAGE` | 201 — 순서는 마지막 + 1 | 400 `LOOK_003~005` · `LOOK_009` · `LOOK_101~117` · 409 `LOOK_002` · `LOOK_008` · 503 `LOOK_006` |
| `PUT /api/v1/admin/looks/{lookId}` | `CATALOG_MANAGE` | 200 — 룩 칸 · 구성 상품 전체 교체(순서 그대로) | 위와 같음 + 404 `LOOK_001` · 400 `LOOK_118`(경로) |
| `DELETE /api/v1/admin/looks/{lookId}` | `CATALOG_MANAGE` | 200 `dataBody: null` — 구성 상품도 지운다. 남은 순서를 다시 매기지 않는다 | 404 `LOOK_001` · 400 `LOOK_118`(경로) · 409 `LOOK_008` |
| `PATCH /api/v1/admin/looks/order` | `CATALOG_MANAGE` | 200 새 순서의 전체 목록 — 본문 `{lookIds}` 는 현재 전체 집합과 같아야 한다 | 400 `LOOK_007` · `LOOK_119~122` · 409 `LOOK_008` |

- **본문**: `{title, description?, image:{url, width?, height?, altText?}, visible, productIds:[...]}`. 제목 1~100, 설명 1000(개행 · 탭 허용), 주소 500,
  대체 텍스트 200, 크기는 양수. `productIds` 는 1~20개이고 **배열 순서가 구성 순서**다. 아이디는 문자열로 보내도 된다.
- **어드민 응답**(목록 · 상세 · 쓰기): `{lookId, title, description, image:{url, width, height, altText}, visible, products:[{productId, name, visible, saleStatus, deleted}]}`. 아이디는 문자열이다.
  순서는 배열 순서로만 전하고 내부 순서 번호(`displayOrder`) · 아이템 아이디는 내지 않는다(§2-8). `saleStatus` 는 `{code, name, description}`(판매중 · 판매 종료)이다.
- **비노출 · 판매 종료 · 삭제 상품**: 어드민 쓰기는 숨김 · 판매 종료 상품을 받는다. 없는 상품은 400 `LOOK_004`(메시지에 요청 순서의 없는 아이디 목록), 삭제 상품은 400 `LOOK_009`(메시지에 요청 순서의 삭제 아이디 목록)로 거절한다. 둘 다 있으면 `LOOK_004` 를 먼저 반환한다.
  이미 구성된 상품이 나중에 삭제되어도 룩 구성은 유지한다. 어드민 조회는 상품마다 `visible` · `saleStatus` · `deleted` 를 내고, 상품 행이 없으면(데이터 오류) `name` · `saleStatus` 가 null · `visible=false` · `deleted=false` 다.
- **고객 응답 규칙**:
  - 기능 플래그가 꺼지면 데이터는 그대로 두고 응답에서만 숨긴다 — 목록 200 빈 `contents`(저장소를 읽지 않는다), 상세 404 `LOOK_001`, 상품별 200 `looks: []`.
    상품별 룩은 상품 확인(없거나 숨긴 상품 404 `PRODUCT_001`)이 플래그보다 먼저다 — 상품 상세와 같은 존재 판정을 지킨다.
  - 숨긴 룩은 목록에 없고 상세는 없는 룩과 같은 404 `LOOK_001` 이다(존재를 드러내지 않는다).
  - `products` 는 상품 목록 항목(`GET /api/v1/products`)과 같은 카드 · 같은 계산(`ProductListProcessor.summarizeVisible`)이다 — `LookProductCardParityTest` 가 JSON 을 비교한다.
    숨긴 · 삭제 상품은 빠지고, 판매 종료 · 품절은 `saleStatus` 로 남는다. **상품이 모두 빠져도 룩은 남는다(`products: []`)** — 그때 FE 는 "함께 담기" 를 숨긴다.
  - 정렬은 `display_order` 오름차순 → 아이디 오름차순으로 **어드민 목록과 같다** — 어드민이 본 배열 순서가 고객 순서다.
  - 읽기 전용 `REPEATABLE_READ` 트랜잭션에서 룩·아이템·카드를 같은 시점으로 읽는다. 공유 캐시로 인해 어드민 변경·상품 숨김이 최대 캐시 시간 수준 늦게 보일 수 있다.
  - `Cache-Control: max-age=60, public` — 메인 전시(§2-9)와 같은 판단이다. 어드민 변경 · 상품 숨김이 최대 1분 늦게 보인다.
- **이미지 주소**는 메인 전시와 같은 규칙(`MediaUrlPolicy`, §2-9)이다 — 공개 주소 밖은 400 `LOOK_005`(메시지에 공개 주소를 싣지 않는다), 공개 주소가 없으면 이미지가 필수라
  모든 쓰기가 503 `LOOK_006` 이다.
- **`title` · `description` · `image.altText` 는 평문이다.** 서버가 HTML 을 정제하지 않으므로 FE 는 텍스트 노드로만 렌더한다(`description` 의 개행은 `white-space` 로).
  제어 문자는 400(`LOOK_103` · `105` · `112`, 설명만 개행 · 탭 허용). 길이는 UTF-16 코드 유닛 기준이고, 앞뒤 공백을 빼기 전 원문 기준이다(저장은 앞뒤 공백을 뺀 값).
  필수 칸(`title` · `image.url`)은 앞뒤 공백(전각 공백 등 유니코드 공백 포함, `strip()` 기준)을 뺀 뒤 비면 400(`LOOK_101` · `LOOK_107`)이고, 선택 칸(`description` · `altText`)은 같은 기준으로 비면 null 로 저장한다.
- **동시성**: 쓰기 4종은 전체 룩 행 잠금(대기 2초 · 트랜잭션 5초) 뒤 다시 읽어 판정하고 마지막 쓰기가 이긴다(메인 전시와 같다). 버전 칸은 없다.
  잠금을 못 얻으면 409 `LOOK_008`. 룩이 0개일 때만 동시 생성이 직렬화되지 않아 둘 다 순서 0 을 받는다 — 아이디 순으로 정렬된다.
- 오류 코드: `LOOK_001`(룩 없음 404) · `002`(룩 100개 상한 409) · `003`(같은 상품 중복) · `004`(없는 상품) · `005`(이미지 주소) · `006`(공개 주소 미설정 503) ·
  `007`(순서 변경 집합) · `008`(잠금 409) · `009`(삭제 상품 400). 검증은 `LOOK_101~122`(`LookValidationMessage`). 깨진 JSON · 타입 불일치 · 필수 파라미터는 서비스 공용 `PRODUCT_100` · `198` · `199` 다.
  `PRODUCT_1xx` 검증 대역이 다 차서 컨텍스트 접두어 `LOOK_` 를 새로 열었다(`coding-conventions.md` §8-2).
- 계층 — look 컨텍스트는 product 컨텍스트의 Processor(어드민 `ProductLookupProcessor`, 고객 `ProductListProcessor.summarizeVisible` · `ProductDetailProcessor.getVisibleProduct`)와
  domain(`Product` · `ProductSummary`)만 쓴다(H8). 판매 상태 · 상품 카드는 Info 로 옮겨 Presenter 에 넘긴다.
- **게이트웨이**: `/api/v1/looks/**` · `/api/v1/admin/looks/**` 는 §1-2 와 `ServiceRoute.PRODUCT` 에 함께 있다. 상품별 룩은 기존 `/api/v1/products/**` 다.
  게이트웨이 · 서비스 모두 `/api/v1/admin/**` 밖은 익명 허용이고, 고객 3경로는 메서드의 `permitAll()` 로 연다(메인 전시와 같다).

### 2-12. SKU 원가 이력 (product-service, #361)

SKU 원가(매입 · 제작 원가, 포장 변동비)를 적용 시작 시각이 있는 이력으로 둔다 — 고치지 않고 행을 더한다(append-only). 주문 시점의 원가를 나중에 그대로 다시 고르기 위해서다.
원가는 **어드민 전용**이다 — 고객 응답 · 서비스 간 SKU 조회(`SkuInternalItem`)에 넣지 않는다. 컨텍스트는 `domainlayer/skucost` 이고 고객 진입(`adapter/in/web`)이 없다.
서비스 간에는 공헌이익 집계용 시점 원가 조회 하나만 연다(허용 호출자 operations-service, 아래 "서비스 간 시점 원가 조회").
Idempotency-Key 는 없다(같은 시작 시각의 재전송은 유니크 키가 409 로 막는다). 기록한 어드민은 토큰의 memberId 만 남기고 이름을 내지 않는다. 아이디는 문자열이다.

| 경로 | 권한 | 성공 | 주요 오류 |
|------|------|------|-----------|
| `GET /api/v1/admin/skus/{skuId}/costs` | `COST_READ` | 200 `{skuId, costs:[항목]}` — 지금 적용되는 유형별 원가, GOODS → PACKAGING 순 | 404 `PRODUCT_002` · 400 `SKU_COST_110` |
| `GET /api/v1/admin/skus/{skuId}/costs/histories?costType=&page=&size=` | `COST_READ` | 200 `PageResponse<항목>` — 적용 시작 내림차순 · 아이디 내림차순 고정. page/size 기본 0/20, size 1~100 | 404 `PRODUCT_002` · 400 `PRODUCT_101` · `102` · `198`(costType) · `SKU_COST_110` |
| `POST /api/v1/admin/skus/{skuId}/costs` | `COST_MANAGE` | 201 추가한 항목 | 404 `PRODUCT_002` · 400 `SKU_COST_001` · `PRODUCT_100` · `SKU_COST_101~110` · 409 `SKU_COST_002~006` |

- **항목**: `{costId, costType{code,name,description}, amount{amount,currency}, effectiveFrom, reason, adminMemberId, createdAt}`. `createdAt` 은 기록 시각, `effectiveFrom` 은 적용 시작(포함)이다.
- **본문**: `{costType, amount:{amount,currency}, effectiveFrom?, reason}`. `costType` 은 `GOODS`(매입 · 제작 원가) · `PACKAGING`(포장 변동비)다.
  금액은 최소 화폐 단위 정수 0 이상이다 — **0 은 "0원이라고 명시했다"** 이고 행이 없는 것(미입력)과 다르다. `reason` 은 앞뒤 공백을 빼고 1~200자, 제어 · 서식 문자 금지다.
- **시간 규칙**: `effectiveFrom` 을 빼면 서버 시각(지금)이다. 시작과 지금을 모두 마이크로초로 잘라 저장 · 판정한다. 지금 + 5분보다 뒤는 400 `SKU_COST_001` — 예약 적용은 받지 않고 화면 시계 오차만 받는다.
  1970-01-01T00:00:00Z 보다 이르면 400 `SKU_COST_109`.
  - **첫 행**(그 SKU · 유형에 행이 없을 때)만 지금보다 과거 시작을 받는다 — 미입력을 값으로 채울 뿐 이미 알던 원가를 바꾸지 않는다.
  - **행이 있으면** 시작이 **지금 이후**(`effectiveFrom >= now`)여야 하고(아니면 409 `SKU_COST_006`) **최신 행 시작보다 반드시 뒤**여야 한다(아니면 409 `SKU_COST_002`).
    지난 구간의 원가(그 구간에 난 주문의 원가)를 나중에 몰래 바꾸지 않기 위해서다(#361 완료 기준).
  - 판정 순서: 미래 한도(`001`) → 통화(`003`) → 소급(`006`) → 최신보다 뒤(`002`). 소급과 `002` 가 함께 걸리면(지금보다 앞이면서 최신 행 시작 이하) `006` 을 낸다.
    지금 이후인데 `002` 인 경우는 최신 행이 5분 오차 안의 미래 시작일 때뿐이다.
  - FE: "지금부터 적용" 은 `effectiveFrom` 을 비워 보낸다(화면 시계로 채우면 서버 시각보다 앞서 `006` 이 날 수 있다).
- **통화 고정**: SKU · 유형 타임라인의 통화는 첫 행 통화다. 다른 통화는 409 `SKU_COST_003`(메시지에 현재 통화). 판매가 통화와 같을 필요는 없다 — 불일치 처리는 #362.
- **미입력 = 부재**: 현재 원가 조회에서 한 번도 입력하지 않은 유형은 항목이 없다. 0 으로 채우지 않는다. 시작이 아직 오지 않은 행(5분 오차 안)만 있는 유형도 지금은 항목이 없다.
- **동시성**: 추가는 SKU 행을 잠그고(`SkuRepository#findByIdForUpdate`, 대기 2초 · 트랜잭션 5초) 최신 행을 읽어 판정한다. 잠금을 못 얻으면 409 `SKU_COST_005`(다시 시도).
  잠금을 비켜 간 같은 시작 시각의 동시 추가는 유니크 `uk_sku_cost_sku_id_cost_type_effective_from` 이 409 `SKU_COST_004` 로 막는다. 엔티티는 `@Immutable` 이고 `@Version` 이 없다.
- 오류 코드: `SKU_COST_001`(미래 시작 400) · `002`(최신보다 뒤 아님 409) · `003`(통화 불일치 409) · `004`(유니크 409) · `005`(잠금 409) · `006`(이미 원가가 있는 유형의 소급 409). 없는 SKU 는 상품 컨텍스트의 `PRODUCT_002` 다.
  필드 검증은 `SKU_COST_101~109`, 경로 skuId 양수는 `SKU_COST_110`(룩의 `LOOK_118` 과 같은 자기 코드)이다(`SkuCostValidationMessage`).
  `PRODUCT_1xx` 검증 대역이 차서 컨텍스트 접두어 `SKU_COST_` 를 새로 열었다(룩 §2-11 과 같다, `coding-conventions.md` §8-2). 깨진 JSON · 타입 불일치 · 필수 파라미터는 서비스 공용 `PRODUCT_100` · `198` · `199`,
  page · size 는 서비스 공용 `PRODUCT_101` · `PRODUCT_102` 다. 오류 메시지 · 로그에 금액을 넣지 않는다.
- **게이트웨이**: 새 접두어 `/api/v1/admin/skus/**` 는 §1-2 와 `ServiceRoute.PRODUCT` 에 함께 있다. 서비스 간 시점 원가 조회(`/internal/v1/sku-costs/query`)는
  `/internal/**` 이라 게이트웨이가 라우팅하지 않는다(`GatewayRequestGuardFilter` 가 404 `GATEWAY_001`, §1 표).

#### 서비스 간 시점 원가 조회 (#361 PR-B)

`POST /internal/v1/sku-costs/query` — (SKU, 시각) 쌍마다 그 시각에 적용되는 유형별 원가를 한 번에 낸다. 허용 호출자는 `SERVICE_operations-service` 하나다(공헌이익 집계 #362,
호출 구현은 #362). 다른 서비스 권한은 403 `SECURITY_005`, 서비스 토큰이 없으면 401 `SECURITY_007` 이다. 아무것도 바꾸지 않는 읽기 전용 트랜잭션이다.

- **본문**: `{"items": [{"skuId": "123", "at": "2026-10-29T01:00:00Z"}]}`. `items` 1~100개(합치기 전 원문 개수), `skuId` 양수(문자열 · 숫자 모두 받는다), `at` 필수(UTC ISO-8601).
- **응답**: `{"items": [{skuId, at, costs:[{costType{code,name,description}, amount{amount,currency}, effectiveFrom, recordedAt}]}]}`.
  `costs` 는 그 시각에 적용되는 유형별 행 — GOODS → PACKAGING 순이고 유형마다 `effectiveFrom <= at` 인 행 중 시작이 가장 늦은 행이다(시작 포함). `recordedAt` 은 그 행의 기록 시각이다.
- **정규화**: `at` 은 마이크로초로 잘라 비교하고 응답 `at` 도 자른 값이다(저장 · 현재 원가 조회와 같은 정밀도). 자른 뒤 같은 (skuId, at) 쌍은 하나로 합치고, 응답 순서는 요청에서 처음 나온 순서다.
- **부재 구분**: **없는 SKU 는 응답 항목에서 빠진다**(404 로 전체를 실패시키지 않는다 — §1-3). SKU 는 있는데 그 시각의 원가가 없으면 `costs` 가 빈 배열이다 —
  "SKU 없음" 과 "원가 미입력" 을 호출한 쪽이 구분한다. 한 유형만 없으면 그 유형만 빠진다. **0 으로 채우지 않는다.** 숨긴 · 삭제 상품의 SKU 도 있는 SKU 다.
- **미래 시각**: 거부하지 않는다. 단 지금 이후 시각의 결과는 이후 원가 추가(시작은 지금 + 5분까지)로 바뀔 수 있다 — 확정값이 필요하면 지난 시각으로 부른다. 지난 시각이어도 원가가 미입력인 유형은 이후 첫 입력(첫 행만 과거 시작 허용)으로 채워질 수 있으니, 호출자는 집계 시점 결과를 스냅숏으로 저장한다.
- **질의**: SKU 존재 확인 in 절 1회(`SkuLookupProcessor#findExistingIds`) + 원가 행 SELECT 1회(`sku_id in (..) and effective_from <= max(at)`)이고,
  SKU 별로 묶어 쌍마다 메모리에서 `SkuCostTimeline#resolveAt` 으로 고른다. 있는 SKU 가 없으면 원가 질의를 보내지 않는다.
- **검증 코드**: `SKU_COST_111`(items 없음 · 빈 배열) · `112`(100개 초과) · `113`(원소 null) · `114`(skuId 없음) · `115`(skuId 양수 아님) · `116`(at 없음) ·
  `117`(at 이 1970-01-01T00:00:00Z ~ 9999-12-31T23:59:59.999999Z 밖 — DB 가 받지 못하는 시각이 500 으로 새지 않게 한다). 깨진 JSON · 시각 형식 오류는 서비스 공용 `PRODUCT_100` 이다.

### 2-13. 상품 삭제 (soft delete) · 옵션 은퇴 (product-service, #9)

#### 어드민 상품 삭제 API (#9 E2 삭제)

- `DELETE /api/v1/admin/products/{productId}`는 `AdminAuthority.CATALOG_MANAGE` 다. 본문·버전 파라미터 없이 현재 저장된 상품을 삭제하며 200 `dataBody: null`을 반환한다.
  상품 아이디는 양수(400 `PRODUCT_105`), 숫자 변환 실패는 400 `PRODUCT_198`, 없는 상품은 404 `PRODUCT_001`이다. 익명은 401, CUSTOMER는 403이다.
- 이미 삭제된 상품은 200이며 삭제 시각·수정 시각·버전을 다시 쓰지 않는다. 숨김·판매 종료 상품도 삭제할 수 있다. 복구 API는 없다.
- JWT 관리자 ID로 `PRODUCT_DELETE` 감사를 남긴다. 대상은 `product:<id>`이며 성공·업무 실패·롤백 결과를 커밋 이후 기록한다. 요청 검증·인증·인가 실패는 기록하지 않는다.
- `ProductAdminFacade`의 최대 5초 DB 트랜잭션에서 `ProductDeleteProcessor`가 삭제 상품을 포함해 헤더를 읽고 `Product.softDelete(now)`로 상태를 바꾼다.
  삭제 시각은 UTC 마이크로초 정밀도이며, `visible=false`·`saleStatus=STOP_SELLING` 외 편집 설정·등록자는 보존한다.
  `ProductMapper`가 읽은 버전을 유지한 헤더를 merge하고 즉시 flush한다. 읽기 이후 동시 수정·삭제가 먼저 반영되면 409 `PRODUCT_010`이다.
  FE는 다시 조회한 뒤 재시도한다. 조회와 삭제 사이에 먼저 완료된 편집도 현재 상태를 대상으로 삭제하므로, 편집 화면 버전 비교 계약은 없다.
- 다른 요청이 상품 행을 오래 잡아 잠금 시간 초과·교착으로 롤백된 때도 409 `PRODUCT_010`이다(#1921). 기본 정보·가격·옵션·맞춤 제작·이미지·통화 가격·콘텐츠 블록 수정, 상품 삭제, AI 초안의 기존 상품 적용이 같다.
  커밋 중의 시간 초과는 이미 반영됐을 수 있어 바꾸지 않고 500 으로 둔다. 카테고리 연결 수정은 카테고리 트리도 잠그므로 `PRODUCT_045` 그대로다.
- SKU·옵션·이미지·맞춤 입력·진열 카테고리·재고·선점과 기존 주문을 변경하지 않는다. 신규 선점은 기존 판매 가능 판정으로 거절하고,
  internal SKU 조회에는 상품과 SKU를 유지하며 `purchasable=false`로 알린다. S3·Kafka·서비스 간 호출은 없다. 새 엔티티·운영 DDL도 없다.
- 상품 기본 정보 수정은 아래 `/header` API가 담당한다. 카테고리 편집은 `/categories`, 가격 편집은 `/pricing`, 정지 이미지 편집은 `/images`, 기존 옵션 이름·순서는 `/options`, 기존 SKU 필드는 `PUT /skus`, 옵션 값 · 새 조합 SKU 추가는 `POST /skus`, 맞춤 제작 설정은 `/custom-order` API로 편집한다. FE 계약 검토자는 `seonghoho`다.

#### 어드민 상품 기본 정보 수정 API (#9 후속)

- `PUT /api/v1/admin/products/{productId}/header`는 `AdminAuthority.CATALOG_MANAGE` 이며 `version`, `name`, `summary`, `descriptionHtml`, `saleStatus`, `visible`과 선택적 `nameEn`, `summaryEn`, `descriptionHtmlEn`을 받는다. 기본 문구는 전체 교체하고 영문 문구는 빠지거나 null이면 기존 값을 유지한다(기존 FE 호환). 영문 값을 지우려면 빈 문자열을 보낸다. 영문 입력은 등록 뒤 이 API에서 추가한다. 응답은 영문 문구를 포함한 `product`(어드민 상세 스냅숏)와 두 HTML 정제 결과를 합친 `descriptionHtmlSanitized`다.
- 버전은 직전 어드민 상세 조회에서 얻은 값을 보낸다. 불일치·동시 merge 충돌은 409 `PRODUCT_010`, 없거나 삭제된 상품은 404 `PRODUCT_001`이다. 상세 HTML은 등록과 같은 허용 목록으로 정제한다.
- 카테고리·가격·프리오더·맞춤 입력·옵션·SKU·이미지·재고·선점은 이 API에서 수정하지 않는다. 카테고리 연결을 바꾸지 않아 카테고리 행 잠금은 필요 없다. 수정 트랜잭션은 5초이며 `PRODUCT_UPDATE` 감사를 남긴다. #20에서 `product.name_en`, `summary_en`, `description_html_en` nullable 컬럼을 추가한다. FE는 수정 후 반환된 버전과 정제 경고를 사용한다.

#### 어드민 상품 가격 수정 API (#9 후속)

`PUT /api/v1/admin/products/{productId}/pricing` 은 `AdminAuthority.CATALOG_MANAGE` 다. 본문은 `{version, salePrice: {amount, currency}, listPrice?: {amount, currency}}`다.
`version`은 필수 0 이상(`PRODUCT_EDIT_101`), 판매가는 필수(`PRODUCT_084`)이며 금액은 등록과 같은 0~100000000 최소 화폐 단위다.
정가를 생략하거나 null로 보내면 기존 정가를 삭제한다. 정가가 있으면 판매가와 통화가 같고 판매가보다 커야 한다.
현재 상품의 통화를 유지한다(기존 USD 상품도 편집 가능). 모든 SKU 추가금의 통화가 판매가와 같아야 하며, 판매중 SKU가 있으면 그중 추가금 0인 SKU가 하나 이상이어야 한다.
위 가격 규칙 위반은 400 `PRODUCT_016`이다.
#20 A의 [USD 고정 가격 정책](usd-pricing-guide.md)은 상품×통화 기본가·정가 + SKU×통화 추가금이며 환산은 하지 않는다.
이 API 는 기준통화만 다룬다. 추가 통화는 아래 "상품 추가 통화 가격"(#20 B2) 이 따로 편집하며, 이 API 는 추가 통화 행을 지우거나 바꾸지 않는다.
고객 상품 상세의 명시 통화와 nullable SKU 는 C1 로 구현됐다(§2-7 "고객 상품 상세 명시 통화" — 미지원 통화 400 `PRODUCT_009` · 그 통화 가격 없는 상품 404 `PRODUCT_001`).
고객 상품 목록과 전시 · 룩의 명시 통화는 C2a · C2b로 구현됐다(§2-7). internal 명시 통화(D)는 후속 범위다. 위 기존 API와 통화 없는 internal의 금액 필수 계약은 바뀌지 않는다.
숨김 상품도 편집할 수 있으며 없거나 삭제된 상품은 404 `PRODUCT_001`이다. 오래된 버전은 값이 같아도 409 `PRODUCT_010`이다.
조회 시 이미 오래된 버전이면 동일 가격이어도 거절한다. 현재 버전으로 동일한 가격을 보내면 저장을 생략하고 버전을 유지한다(동일 요청도 버전을 올리는 카테고리 교체와 다름). 실제 가격 쓰기 경합은 409 `PRODUCT_010`이며 실제 변경 시 상품 버전이 증가한다.
200 응답은 기존 편집용 상세 스냅숏이며 식별자는 문자열이다. 목록·고객 상세·internal SKU 조회는 변경된 판매가를 즉시 사용한다.
기존 주문 항목은 주문 시점의 가격 스냅숏을 유지한다. SKU 추가금·원가·재고·기존 선점·카테고리·주문/결제 데이터는 변경하지 않는다.
감사 action은 `PRODUCT_PRICING_REPLACE`이며 대상 상품 식별자와 성공/실패만 기록하고 금액은 기록하지 않는다. FE 계약 검토자는 `seonghoho`다.

#### 상품 추가 통화 가격 (#20 B2)

기준통화(어드민 상세의 가격 통화) 밖의 통화 가격을 편집한다. 정책 정본은 [usd-pricing-guide.md](usd-pricing-guide.md) §2 · §7-2 다.

| 메서드 | 경로 | 권한 | 감사 |
|---|---|---|---|
| `GET` | `/api/v1/admin/products/{productId}/currency-prices` | `CATALOG_READ`(STAFF 이상) | 없음 |
| `PATCH` | 같은 경로 | `CATALOG_MANAGE`(ADMIN · OWNER) | `PRODUCT_CURRENCY_PRICES_UPDATE`, 대상 `product:<id>` 와 성공/실패만(통화 · 금액 · SKU 없음) |

- **기능 플래그** — `additional-currency-pricing.admin-edit-enabled`(기본 false, `local` 만 true)다. 꺼지면 GET · PATCH 모두 409 `PRODUCT_PRICE_001` 이다.
  인가는 플래그보다 먼저라 익명 401 · 권한 부족 403 은 그대로다. FE 는 GET 이 409 `PRODUCT_PRICE_001` 이면 섹션을 숨긴다.
- **PATCH 본문** — 통화와 SKU 를 키로 둔 병합 맵이다. 배열 항목은 생략과 null 을 구분하지 못해 맵을 쓴다.

  ```json
  { "version": 7,
    "currencyPrices": {
      "USD": { "salePrice": 1237, "listPrice": null,
               "skuAdditionalAmounts": { "101": 0, "102": 350, "103": null } } } }
  ```

  | 위치 | 키 없음 | 명시 null | 값 |
  |---|---|---|---|
  | `currencyPrices.<통화>` | 그 통화 전체 보존 | 상품 가격행과 그 통화 SKU 행 전부 삭제 | 아래 규칙으로 저장 |
  | `skuAdditionalAmounts.<skuId>` | 그 SKU 보존 | 그 SKU 행 삭제(그 통화 미지원) | upsert, `0` 은 실제 0 |
  | `skuAdditionalAmounts` 자체 | SKU 집합 보존 | 보존 | — |
  | `salePrice` / `listPrice` | 판매가 필수 / 정가 없음 | 400 / 정가 없음 | 한 쌍 전체 교체(`PUT /pricing` 과 같음) |

  금액은 그 통화의 최소 화폐 단위 정수(USD 는 센트)이며 통화는 맵 키가 정한다. 소수(`12.37`)는 절삭하지 않고 400 `PRODUCT_100` 이다.
  기본가 0 은 허용한다. 유효한 PATCH 는 같은 값이어도 버전을 1 올린다(`PUT /skus` 와 같음). 없는 통화 · 행에 보낸 null 은 오류가 아니다.
- **응답**(GET · PATCH 공통, 200)

  ```json
  { "productId": "...", "version": 8, "baseCurrency": "KRW", "editableCurrencies": ["USD"],
    "currencyPrices": [ { "currency": "USD", "salePrice": {"amount": 1237, "currency": "USD"}, "listPrice": null,
                          "skus": [ {"skuId": "...", "registered": true, "additionalPrice": {"amount": 0, "currency": "USD"}},
                                    {"skuId": "...", "registered": false, "additionalPrice": null} ] } ] }
  ```

  `currencyPrices` 는 저장된 추가 통화만 통화 순서로 싣는다. `skus` 는 판매 중지 · 은퇴를 포함한 전체 SKU 를 아이디 오름차순으로 낸다.
  기준통화 금액은 싣지 않는다(어드민 상세가 정본). `editableCurrencies` 는 기준통화를 뺀 지원 통화이며 FE 는 통화를 하드코딩하지 않는다.
  읽기는 가격 규칙을 검증하지 않아 어긋난 데이터도 열어 볼 수 있다. 깨진 상태의 편집은 500 이며 B7 점검 절차로 복구한다. FE 는 PATCH 응답의 `version` 을 다른 섹션 저장에 쓴다.
- **오류**

  | 코드 | 상태 | 뜻 |
  |---|---|---|
  | `PRODUCT_PRICE_001` | 409 | 기능 꺼짐 |
  | `PRODUCT_PRICE_002` | 400 | 기준통화를 이 API 로 편집 · 삭제 |
  | `PRODUCT_PRICE_003` | 400 | 이 상품 SKU 가 아님(다른 상품 · 없는 SKU) |
  | `PRODUCT_PRICE_004` | 400 | 편집 결과 그 통화 지원 SKU 가 0개(통째로 끄려면 `"<통화>": null`) |
  | `PRODUCT_PRICE_005` | 400 | 정가 ≤ 판매가, 지원 판매중 SKU 중 추가금 0 없음, 합산 overflow |
  | `PRODUCT_PRICE_101~105` | 400 | `currencyPrices` 1개 이상 / 판매가 필수 · 0~1억 / 정가 범위 / SKU 맵 100개 · 키 양수 / 추가금 0~1억 |

  재사용 — 없는 · 삭제 상품 404 `PRODUCT_001`, 버전 충돌 409 `PRODUCT_010`, `version` 필드 `PRODUCT_EDIT_101`, 경로 양수 `PRODUCT_105`,
  깨진 JSON · 소수 · 모르는 통화 키 `PRODUCT_100`. 같은 통화 · SKU 키 중복은 JSON 객체라 표현할 수 없고 파서는 마지막 값을 쓴다.
- **트랜잭션** — 외부 I/O 없는 단일 TX(5초)다. 상품 버전 CAS 가 모든 가격 쓰기보다 먼저이고, 기준통화 포함(`002`)은 CAS 전에, 소속(`003`) · 0개(`004`) ·
  규칙(`005`)은 CAS 뒤에 판정해 버전까지 전체 롤백한다. 기준통화 행이 빠진 이행 전 상품은 `LEGACY` 에서 같은 TX 로 보완하고 `PRICE_BOOK` 에서는 500 으로 거절한다.
- **기존 API 호환** — 어드민 상세 · `PUT /pricing` · `PUT /skus` · 옵션 · SKU 추가와 internal은 기존 계약을 사용한다. 고객 상세 · 목록 · 전시 · 룩도 통화 생략 시 기존 기준통화 응답을 사용한다.
  추가 통화 행을 표시하는 고객 요청은 `?currency=`를 지정한 상세 · 목록 · 전시 · 룩(C1 · C2a · C2b, §2-7)이다.
  **예외 하나(플래그와 무관)**: 추가 통화 행이 있는 상품에서 그 통화 추가금 0 인 마지막 판매중 SKU 를 `PUT /skus` 로 판매 중지하거나 옵션 은퇴로 멈추면
  그 통화의 "판매중 지원 SKU 중 추가금 0" 조건이 깨져 400 `SKU_ADMIN_004` 다(같은 요청이 추가 통화 없는 상품에서는 200). 규칙은 유지한다 —
  먼저 이 PATCH 로 그 통화 가격을 고치거나(다른 판매중 SKU 추가금을 0 으로) `"<통화>": null` 로 통화를 지운 뒤 다시 보낸다.
  그래서 추가 통화 행이 있는 상품이 있는 동안에는 플래그를 켜 둔다. 끄면 이 PATCH 도 409 `PRODUCT_PRICE_001` 이라 거절을 풀 길이 없다([usd-pricing-guide.md](usd-pricing-guide.md) §4-1).

#### 어드민 상품 카테고리 수정 API (#9 후속)

`PUT /api/v1/admin/products/{productId}/categories` 는 `AdminAuthority.CATALOG_MANAGE` 이며 대표 · 진열 카테고리를 전체 교체한다.
요청은 `{version: 0, categoryId: 100, categoryIds: [100, 200]}` 다. version은 필수인 0 이상 정수,
version 누락 · 음수는 400 `PRODUCT_EDIT_101`이다(PRODUCT 검증 1xx 소진으로 편집 검증 접두어를 분리한다).
categoryId는 필수 양수, categoryIds는 필수 배열(최대 20개, 원소는 null 아닌 양수)이다.
빈 배열도 허용하며 중복 제거 후 대표 카테고리를 자동 포함한다. 대표가 별도로 추가되면 최종 연결은 최대 21개다.
입력 배열 순서는 카테고리 안 상품 진열 순서가 아니다. 유지된 연결의 아이디 · 생성 시각 · display_order는 보존하고 새 연결의 display_order는 0이다.

성공은 200과 기존 편집용 `ProductDetailAdminResponse`다. 식별자는 문자열이고 categoryIds는 대표를 포함해 오름차순이다.
대표가 같고 연결만 바뀌거나 요청이 완전히 같아도 최신 version을 보내면 버전이 1 증가한다. 오래된 버전은 409 `PRODUCT_010`,
없는 · 삭제된 상품은 404 `PRODUCT_001`, 없는 카테고리는 400 `PRODUCT_012`, 카테고리 잠금 시간 초과는 409 `PRODUCT_045`다.
카테고리 등록 · 삭제와 같은 트리 잠금을 먼저 얻고, 상품 버전 CAS와 연결 차집합을 한 DB 트랜잭션으로 저장한다.
동시 기본 정보 수정 · 삭제로 버전이 바뀌면 저장 전체를 롤백한다. 기본 · 영문 정보와 가격 · 옵션 · SKU · 이미지 · 재고는 보존한다.
감사는 `PRODUCT_CATEGORIES_REPLACE`를 사용한다. FE는 반환 상세의 version을 다음 편집에 사용한다(검토자 `seonghoho`).


#### 기존 옵션 이름·노출 순서 편집 API (#9)

`AdminAuthority.CATALOG_MANAGE` `PUT /api/v1/admin/products/{productId}/options`는 `{version, optionGroups:[{optionGroupId,name,nameEn?,values:[{optionValueId,name,nameEn?}]}]}`를 받는다.
그룹·값의 선택적 영문명 `nameEn`은 각각 30자·50자 이하의 plain text이며 raw 길이·제어/서식 문자 검증 후 strip 한다(`PRODUCT_EDIT_113`, `PRODUCT_EDIT_114`).
미지정/null은 기존 번역 유지, 빈 문자열·유효한 공백만 입력하면 DB null로 삭제한다. 영문명은 중복을 허용하며 기존 FE의 한국어 편집 요청도 번역을 보존한다.
등록·값 추가 입력은 그대로이고 신규 행의 번역은 null이다. 어드민 GET/PUT 상세는 locale과 무관하게 한국어 `name`과 nullable 저장 원문 `nameEn`을 함께 반환한다.
은퇴 행까지 저장된 전체 그룹 ID와 각 그룹의 전체 값 ID가 정확히 일치해야 한다. 누락·중복·새 ID·다른 상품 ID·그룹 이동·정규화 후 이름 중복은 400 `PRODUCT_013`이다.
누락을 은퇴로 해석하지 않는다. 옵션 없는 상품의 빈 배열과 기존 값 없는 그룹의 빈 값 배열은 허용한다. 그룹 최대 5개·이름 30자, 그룹당 값 최대 50개·이름 50자로 등록과 같다.
이름은 strip 후 비교하고 제어·서식 문자를 거절한다. 배열 순서가 0부터 시작하는 displayOrder다. version은 필수 0 이상(`PRODUCT_EDIT_101`), 그룹 ID와 값 ID는 필수 양수(`PRODUCT_EDIT_102`, `PRODUCT_EDIT_103`)다.
숨김 상품도 편집하며 없거나 삭제된 상품은 404 `PRODUCT_001`, 오래된 버전은 동일 값이어도 409 `PRODUCT_010`이다. 보존·삭제를 반영한 이름·영문명·순서가 같으면 쓰기와 버전 증가를 생략한다.
실제 변경은 부모 버전 CAS를 자식 쓰기 전에 실행한다. DB 유니크 이름 교환은 현재·최종·예약 이름과 충돌하지 않는 임시명으로 주차 후 부분 UPDATE하여 같은 5초 트랜잭션에서 처리한다.
ID·FK·createdAt·retiredAt과 SKU 조합 키·가격·판매 상태·무게·HS 코드·원가·재고·선점은 유지한다. 옵션 추가·조합 변경·은퇴 처리는 범위 밖이다.
기존 편집 상세를 반환하며 은퇴 옵션은 어드민에 포함하고 고객에서는 계속 제외한다. internal SKU 조회는 수정된 현재 옵션명을 사용하며 이미 저장된 주문 항목 스냅숏은 바뀌지 않는다.
감사 행위는 `PRODUCT_OPTIONS_REPLACE`이고 식별자·결과만 기록한다. FE 계약 검토자는 `seonghoho`다.
고객 상세는 기존 `Accept-Language`/`Vary` 정책으로 그룹·값 각각 en 번역을 선택하며, 번역이 null/blank이면 해당 한국어 이름으로 대체한다.
공개 DTO의 필드는 그대로이며 `nameEn` 원문은 노출하지 않는다. internal SKU 옵션명은 한국어를 유지한다. FE 번역 입력 UI는 후속 범위다.

#### 옵션 값 · 새 조합 SKU 추가 API (#9 PR-C1)

`AdminAuthority.CATALOG_MANAGE` `POST /api/v1/admin/products/{productId}/skus` 는 `{version, newOptionValues?:[{optionGroupId, name}], skus:[{optionValues[], additionalPrice{amount,currency}, saleStatus,
weightGrams?, hsCode?, initialStock?{stockManaged, quantity}}]}` 를 받고 201 과 편집용 상세를 돌려준다. 기존 옵션 · SKU · 재고 · 선점 · 원가 · 주문 스냅숏은 바꾸지 않고 새 행만 넣는다.

- **새 옵션(그룹)은 받지 않는다** — 그룹이 늘면 기존 SKU 조합이 모두 맞지 않는다. 구조를 바꾸려면 새 상품으로 등록한다(#9 PR-C 권장안).
- **옵션 값** — 기존 그룹 끝에 배열 순서로 붙는다. 없는 · 다른 상품의 그룹, 그룹 안에서 이미 쓴 이름(은퇴한 값 포함 — 이름 고유 제약이 은퇴 행을 포함한다), 그룹당 50개 초과는 400 `SKU_ADMIN_007` 이다.
- **조합** — SKU 마다 옵션 노출 순서대로 값 이름을 하나씩 고른다(새 값은 이번 요청의 이름). 값 수가 다르거나 없는 · 은퇴한 값, 옵션 없는 상품,
  은퇴한 옵션이 있는 상품은 400 `SKU_ADMIN_008`, 이미 있는 조합(판매 종료 포함)이나 요청 안에서 겹친 조합은 400 `SKU_ADMIN_009`, 상품당 100개 초과는 400 `SKU_ADMIN_010` 이다.
- **가격** — 기본 판매가 = 판매중 SKU 최저가 불변식과 통화를 기존 + 새 SKU 전체로 본다(400 `SKU_ADMIN_004`).
- **처음 재고** — 등록(E1)과 같은 경로다. `initialStock` 을 준 SKU 는 재고 행과 입고(`RESTOCK`) 이력 1건(메모 "SKU 추가 초기 재고", 관리자 = 토큰 주체)을 같은 트랜잭션에서 만들고,
  주지 않은 SKU 는 재고 행 없이 품절로 생긴다. 선점 · 만료 경로는 건드리지 않는다.
- **동시성 · 멱등** — 상품 버전 CAS 가 모든 쓰기보다 먼저다. 오래된 버전은 409 `SKU_ADMIN_002` 이고 아무것도 쓰지 않는다. 같은 요청을 다시 보내면 두 번째는 버전이 달라 409 다(중복 생성 없음).
- **필드 검증** — `version` `SKU_ADMIN_101`, 그룹 아이디 `103`, 추가금 `104` · `108` · `109`, 판매 상태 `105`, 무게 `106`, HS 코드 `107`, 값 0~50개 `111`, 값 이름 1~50자 `112`,
  SKU 1~100개 `113`, 옵션 값 이름 1~5개 `114`, 처음 재고 `115`.
- 감사 행위는 `PRODUCT_SKUS_ADD`(대상 `product:<id>`)이고 값 · 가격은 싣지 않는다. 기존 SKU 판매 종료는 `PUT /skus` 의 `saleStatus` 로 한다(#573). 운영 DDL 은 없다.

#### 맞춤 제작 설정 전체 교체 API (#9 PR-B)

`AdminAuthority.CATALOG_MANAGE` `PUT /api/v1/admin/products/{productId}/custom-order` 는 `{version, enabled, notice?, leadTimeDays?, fields:[{fieldKey, label, inputType, unit?, required, minValue?, maxValue?, stepValue?, helpText?}]}` 를 받고
편집용 상세를 돌려준다. 등록 본문의 `customOrder` 도 `version` 을 뺀 같은 모양 · 같은 규칙이다(생략하면 맞춤 제작 꺼짐 · 항목 없음).

- **항목은 키로 구분한다** — 주문 · 장바구니는 맞춤 입력을 `fieldKey` 와 값으로만 남긴다(`order_item_custom_option`, `order-flow-guide.md` §2-2 4번).
  그래서 같은 키는 같은 항목(아이디 유지)으로 고치고, 빠진 키는 지우고, 새 키는 더한다. 키 이름을 바꾸는 편집은 없다(지우고 새로 더한다).
  이미 받은 주문의 입력값은 주문 쪽 스냅숏이라 그대로이고, 장바구니에 담긴 입력은 주문할 때 지금 정의로 다시 확인한다(지운 키는 `ORDER_133`, 꺼진 맞춤 제작은 `ORDER_004`).
- **주문이 받을 수 있는 정의만 저장한다** — 같은 키 두 번, 숫자의 최소 > 최대 · 0 이하 증분 · 소수 셋째 자리 · 1억 이상, 글자의 최소값 · 증분 지정 ·
  1~500 정수가 아닌 최대 글자 수(주문 입력 칸이 500자)는 400 `PRODUCT_011` 이다. 숫자의 최소 · 최대 · 증분은 비워도 된다(주문이 그 검사를 건너뛴다).
- **필드 검증** — `version` `PRODUCT_EDIT_101`, `enabled` `104`, 안내 문구 500자 · 줄바꿈 외 제어 문자 `105`, 소요일 1~365 `106`, 항목 0~20개 `107`,
  키(영문 소문자로 시작, 소문자 · 숫자 · 밑줄 30자) `108`, 이름 1~50자 `109`, `inputType` `110`, 단위 10자 · 도움말 200자 `111`, `required` `112`.
  문구는 앞뒤 공백을 빼고 빈 문구는 null 이다. 모르는 `inputType` 은 400 `PRODUCT_100` 이다.
- **맞춤 제작을 꺼도 항목은 남는다** — 다시 켤 때 그대로 쓴다. 꺼진 상품은 고객 상세 · 내부 SKU 조회에서 항목이 빈 목록이다.
  `store.features.custom-order` 가 꺼진 스토어도 저장은 되지만 고객 · 주문에는 나타나지 않는다.
- **동시성** — 오래된 버전은 409 `PRODUCT_010` 이고 아무것도 쓰지 않는다. 바뀐 것이 없으면(숫자는 크기로 비교 — 60 과 60.00 은 같다) 쓰지 않고 버전을 유지한다.
  사용 여부 · 안내 · 소요일이 바뀌면 상품 merge 가, 항목만 바뀌면 버전 CAS 가 자식 쓰기보다 먼저 동시 편집을 막는다. 숨김 상품도 편집하고 지운 상품은 404 `PRODUCT_001` 이다.
- 감사 행위는 `PRODUCT_CUSTOM_ORDER_REPLACE`(대상 `product:<id>`)이고 입력 항목 내용은 싣지 않는다. 운영 DDL 은 없다(기존 `product_custom_order_field` · 상품 칸을 쓴다).

#### 옵션 · 옵션 값 은퇴 API (#9 PR-C2)

`AdminAuthority.CATALOG_MANAGE` `POST /api/v1/admin/products/{productId}/option-retirements` 는 `{version, optionGroupIds?[], optionValueIds?[]}`(아이디는 숫자 또는 십진수 문자열)를 받고 200 과 편집용 상세를 돌려준다.

- **은퇴는 지우기가 아니다** — `retired_at` 만 채운다. 옵션 · SKU · 재고 · 선점 · 원가 행과 지난 주문 · 장바구니의 옵션명은 남는다. 은퇴 되돌리기는 v1 에 없다(#9 PR-C 권장안).
- **판매 종료가 함께 간다** — 은퇴한 값(은퇴한 옵션의 값 포함)을 하나라도 쓰는 판매중 SKU 는 같은 트랜잭션에서 `STOP_SELLING` 이 된다. 옵션(그룹)을 은퇴하면 모든 SKU 가 그 옵션의 값을 쓰므로
  상품의 SKU 전부가 판매 종료된다. 고객 상세는 은퇴 값과 그 SKU 를 빼고, 서비스 간 SKU 조회는 `purchasable=false` 로 낸다(주문 · 재고 선점이 막힌다).
  은퇴 전에 이미 잡힌 재고 선점은 그대로 확정 · 해제된다 — 결제 중인 주문을 깨지 않는다(새 선점만 막힌다).
- **가격 규칙** — 남는 판매중 SKU 로 "기본 판매가 = 판매중 최저가" 가 서야 한다. 남는 판매중 SKU 에 추가금 0 이 없으면 400 `SKU_ADMIN_004` 이고 아무것도 쓰지 않는다
  (`PUT /pricing` 이나 `PUT /skus` 로 먼저 맞춘다). 판매중 SKU 가 하나도 남지 않으면 따지지 않는다.
- **멱등 · 동시성** — 이미 은퇴한 대상만 보내면 아무것도 쓰지 않고 버전을 유지한다. 바꾸는 것이 있으면 상품 버전 CAS 가 모든 쓰기보다 먼저다(오래된 버전 409 `SKU_ADMIN_002`).
- **오류** — 이 상품의 옵션 · 값이 아니면 400 `SKU_ADMIN_011`, 대상 없음 · 각 50개 초과 400 `SKU_ADMIN_116`, 아이디 0 · 음수 400 `SKU_ADMIN_103`, 삭제 상품 404 `SKU_ADMIN_001`.
- 감사 행위는 `PRODUCT_OPTIONS_RETIRE`(대상 `product:<id>`)이다. 기존 SKU 하나만 판매 종료하는 것은 `PUT /skus` 의 `saleStatus` 다(#573). 운영 DDL 은 없다.

상품 삭제는 행을 지우지 않는다. `product.deleted_at` 을 채우고 **숨김(`visible=false`) · 판매 종료(`STOP_SELLING`)로 함께** 바꾼다 — check
`ck_product_deleted_hidden`(`deleted_at is null or (visible = false and sale_status = 'STOP_SELLING')`)이 DB 에서 고정한다. SKU · 재고 · 옵션 · 이미지 행은 남긴다
(주문 · 장바구니가 계속 읽는다). **v1 에는 복구 기능이 없다** — 되살리려면 운영 SQL 이다. 삭제는 위의 DELETE API(`CATALOG_MANAGE`)로 처리한다.

| 경로 | 삭제 상품 |
|------|-----------|
| 고객 상세 `GET /api/v1/products/{productId}` | 404 `PRODUCT_001` — 숨김과 같다(존재를 드러내지 않는다, §2-2) |
| 고객 목록 `GET /api/v1/products` | 뺀다 |
| 어드민 목록 `GET /api/v1/admin/products` | 늘 뺀다 — 필터 없음(§2-6) |
| 어드민 상세 `GET /api/v1/admin/products/{productId}` | 404 `PRODUCT_001` (§2-6). 숨김 상품은 조회 가능 |
| 서비스 간 SKU 조회 `GET /internal/v1/skus` | **행을 그대로 낸다** — `purchasable=false`, `saleStatus=STOP_SELLING`. "없는 SKU" 로 빼지 않는다 — order-service 는 숨김 · 판매 종료와 같은 줄로 다룬다(`order-flow-guide.md` §2-1 · §2-3) |
| 재고 선점 `POST /internal/v1/stock-reservations` | 409 `PRODUCT_022` (`order-flow-guide.md` §3) |
| 어드민 카테고리 삭제의 연결 상품 판정 | 세지 않는다(§2-5) |
| 사이즈표 템플릿 삭제 · 구조 변경의 사용 판정 | 세지 않는다. 남은 사이즈표를 함께 지운다 — 그 뒤 운영 SQL 로 상품을 되살려도 사이즈표는 돌아오지 않아 다시 저장한다(#1909) |
| 고객 전시 · 룩 · 사이즈표 · 어드민 전시 미리보기의 상품 카드 · 상품 확인 | 뺀다 / 404 — 상품 컨텍스트의 고객 조회(`ProductListProcessor#summarizeVisible` · `ProductDetailProcessor#getVisibleProduct`)를 쓰므로 같은 노출 조건이 걸린다(§2-9 · §2-10 · §2-11) |
| 어드민 룩 상품 확인(`ProductLookupProcessor#findAllIncludingHidden`) | 조회 결과에는 삭제 상품도 포함한다. 새 룩 구성에서는 `Product.isDeleted()` 로 거절(`LOOK_009`)하고, 기존 구성은 `deleted=true` 로 표시한다(§2-11) |
| 어드민 전시 · 사이즈표 상품 확인(`ProductLookupProcessor#findAllIncludingHidden`) | 조회 결과에는 삭제 상품도 포함한다. 각 기능의 연결 정책은 해당 절을 따른다 |

- **판정은 한 곳이다** — 서비스 간 SKU 의 `purchasable` 과 재고 선점의 판매 불가는 `SaleAvailability.isOpenForSale`(삭제 안 됨 · 노출 · 상품 판매중 · SKU 판매중)이 정한다.
  두 경로가 상품을 읽는 `ProductRepositoryPort#findAllByIdsIncludingHidden` 은 숨김 · 삭제 상품을 거르지 않는다. 고객 조회는 check 에 기대지 않고 삭제 조건을 명시한다
  (`ProductCustomRepositoryImpl#visibleToCustomer`).
- **옵션 은퇴** — 옵션 그룹 · 값에 `retired_at` 이 있다(쓰기는 `POST /option-retirements`, #9 PR-C2). 고객 상세는 은퇴한 그룹 · 값과, 은퇴 값(은퇴 그룹의 값 포함)을 하나라도 쓰는 SKU 를 빼고
  상단 가격 · 판매 상태도 남은 SKU 로 계산한다. 살아 있는 값만 쓰는 판매 종료 SKU 는 그대로 보인다. 서비스 간 SKU 조회는 은퇴 값의 이름을 그대로 낸다 —
  order-service 는 `optionName` 이 비면 줄을 끊는다. 고객 목록의 SKU 집계는 은퇴를 보지 않는다 — "은퇴 값을 쓰는 SKU 는 판매 종료" 를 쓰기(은퇴 API 가 같은 트랜잭션에서 판매 종료로 바꾸고, `PUT /skus` 가 은퇴 옵션 SKU 의 판매중 전환을 `SKU_ADMIN_006` 으로 막는다)가 보장한다.
- **버전** — `product.version`(`@Version`)은 어드민 수정의 낙관적 락이다(#9 PR-E2). 고객 응답에는 버전 · 삭제 · 은퇴 칸을 싣지 않는다 —
  고객 응답 칸은 `ProductWebResponseComponentsTest` 가 허용 목록으로 고정한다(`architecture-guide.md` §2).
- **등록자** — `product.created_by_member_id`(null 허용, 외부 FK: auth-service `member.id`)는 운영자 온보딩(#357)의 "상품 1건 등록" 판정용이다. 값은 등록 API(#9 PR-E1)가
  인증 주체의 회원 아이디로 채우고 수정 · 삭제로 바꾸지 않는다. 이관(#19) · 시드 상품은 null 이다 — 등록 증거가 없는 것으로 본다. 고객 응답에 싣지 않는다.

### 2-14. AI 상품 초안 (product-service, #359)

운영자가 올린 사진과 직접 입력한 사실로 한국어 상품 문구 초안을 만들고, **검토한 값만** 상품 등록(#9)에 적용한다. 초안은 상품을 만들거나 바꾸거나 공개하지 않는다.
컨텍스트는 `domainlayer/productdraft` 이고 어드민 진입만 있다. AI 호출은 operations 작업 핸들러가 하고(`bootstrap-conventions.md` AI 절), 초안 · 적용은 product 가 갖는다.
응답은 운영자 언어만 쓴다 — 모델 · 프롬프트 · 토큰 · 비용 · 작업 내부 정보를 내지 않는다(§2-8). 초안은 `CATALOG_READ` 가 있는 운영자 모두가 보고, 만든 · 거절한 어드민은 토큰의 memberId 로만 남긴다.

| 경로 | 권한 | 성공 | 주요 오류 |
|------|------|------|-----------|
| `POST /api/v1/admin/product-drafts` | `CATALOG_MANAGE` | 201 초안 — 생성 시작 성공이면 `GENERATING`, 시작 실패 · 플래그 닫힘이면 `REQUESTED` | 400 `PRODUCT_DRAFT_030` · `031` · `033` · `034` · `035` · `036` · `037` · `101~126` · `PRODUCT_100` · 503 `PRODUCT_DRAFT_032` · `501` |
| `GET /api/v1/admin/product-drafts/{draftId}` | `CATALOG_READ` | 200 초안 | 404 `PRODUCT_DRAFT_001` · 400 `PRODUCT_DRAFT_127` |
| `POST /api/v1/admin/product-drafts/{draftId}/reject` | `CATALOG_MANAGE` | 200 초안 — 거절(`REJECTED`). 이미 거절했으면 그대로 200 | 404 `PRODUCT_DRAFT_001` · 409 `PRODUCT_DRAFT_020`(적용함) · `022`(만료) · `025`(동시 변경) · 400 `PRODUCT_DRAFT_127` |
| `POST /api/v1/admin/product-drafts/{draftId}/generate` | `CATALOG_MANAGE` | 200 초안 — 생성 시작 · 같은 회차 등록 재시도. 이미 생성 중이면 그대로 200 | 400 `PRODUCT_DRAFT_037` · `050` · `127` · 404 `001` · 409 `022` · `025` · `051` · `052` · `053` · 502 `504` · 503 `502` |
| `POST /api/v1/admin/product-drafts/{draftId}/refresh` | `CATALOG_MANAGE` | 200 초안 — 작업 결과를 현재 회차에 반영 | 400 `PRODUCT_DRAFT_050` · `127` · 404 `001` · 409 `022` · `025` · 502 `504` · 503 `502` |
| `POST /api/v1/admin/product-drafts/{draftId}/regenerate` | `CATALOG_MANAGE` | 200 초안 — 본문 `{generationNo}`(화면의 지금 회차). 다음 회차 시작. 이미 다음 회차를 시작했으면 그대로 200 | 400 `PRODUCT_DRAFT_037` · `050` · `127~129` · 404 `001` · 409 `022` · `025` · `051` · `052` · `053` · `054` · `055` · 502 `504` · 503 `502` |
| `POST /api/v1/admin/product-drafts/{draftId}/apply` | `CATALOG_MANAGE` | 200 상품 등록 응답 `{product, descriptionHtmlSanitized}` — 검토한 회차와 값으로 새 상품. 같은 본문 재시도는 같은 상품 | 400 `PRODUCT_DRAFT_050` · `062` · `063` · `128` · `129` · `PRODUCT_017` · `100` · 상품 등록 검증 오류 · 404 `PRODUCT_DRAFT_001` · 409 `PRODUCT_DRAFT_022` · `025` · `060` · `061` · `064` · `PRODUCT_015` · `045` · 503 `PRODUCT_035` · `036` |
| `POST /api/v1/admin/product-drafts/{draftId}/apply-to-product` | `CATALOG_MANAGE` | 200 상품 기본 정보 수정 응답 `{product, descriptionHtmlSanitized}` — 검토한 국문 상품명 · 요약 · 상세설명만 기존 상품에. 같은 본문 재시도는 상품을 다시 바꾸지 않는다 | 400 `PRODUCT_DRAFT_050` · `062` · `PRODUCT_017` · 상품 문구 검증 오류 · 404 `PRODUCT_DRAFT_001` · `PRODUCT_001` · 409 `PRODUCT_DRAFT_022` · `025` · `060` · `061` · `PRODUCT_010` |

- **본문(생성)**: `{nameHint?, categoryId?, materials?[], careNotes?[], measurementsNote?, origin?, certifications?[], tone?, mustInclude?[], mustAvoid?[], images?[{url, imageType, width?, height?}]}`.
  모든 칸이 선택이다. 문구는 앞뒤 공백을 빼고 빈 문구는 null 이다. 한 줄 문구는 제어 문자를, 치수 메모는 개행 · 탭 외 제어 문자를 받지 않는다(입력은 AI 프롬프트의 데이터 칸으로만 쓰인다).
  목록 칸은 최대 10개 · 원소 1~100자, 이미지는 최대 8장이다. **여기 적은 값만 사실이다** — 소재 · 세탁 · 치수 · 원산지 · 인증을 AI 가 이미지로 정하지 않는다. 고객 정보를 적지 않는다.
- **이미지**: 스토어 미디어 저장소의 공개 주소 아래만 받는다(`MediaUrlPolicy`, 밖이면 `030`, 저장소 미설정은 503 `032`). 유형은 `THUMBNAIL`(대표, 한 장까지 — 넘으면 `034`) ·
  `GALLERY` 뿐이다 — 영상 등 다른 값은 본문 오류 `PRODUCT_100` 이다(초안 전용 유형 `ProductDraftImageType`, 상품 이미지 유형과 이름이 같고 적용 때 옮긴다).
  같은 주소 두 번은 `035` 다. 판정 순서는 `034` → `035` → `032` → `030` → `031` → (저장소) `033` · `036` · `501`.
  **키 · ETag 고정 (#359 PR-2a, D3 · D11)** — 주소를 `MediaUrlPolicy.keyOf` 로 관리 키로 바꾸고(퍼센트 인코딩 · 저장소 공개 주소 불일치면 키가 없다) 키가
  미디어 업로드 확정(#9, [display-media-upload-guide.md](display-media-upload-guide.md))이 만든 `products/media/{actorId}/{UUID}/{SHA-256}.{jpg|png|webp}` 모양이어야 한다 —
  아니면 `031`(업로드 확정 전 원본 `uploads/...` · 상품별 키 `products/{id}/...` · 이관 이미지 포함). 그 뒤 장마다 저장소 HEAD 로 있는지(`033`), 크기 1B~5MiB ·
  저장 형식 JPEG · PNG · WebP · 키 확장자와 같은 형식인지(`036`) 보고, 키 · ETag · 크기 · 형식을 초안 입력(`input_json`)에 고정한다. 저장소 꺼짐 · 장애는 503 `501`(다시 시도).
  상한은 ai-core `AiImage`(장당 5MiB · 8장)와 요청 상한 8장 중 작은 값이다. HEAD 는 DB 트랜잭션 밖에서 하고 저장만 짧은 쓰기 트랜잭션이다.
  고정은 생성 플래그와 상관없이 늘 한다 — 저장되는 초안이 늘 생성할 수 있는 모양이 되게. 응답의 `images` 에는 키 · ETag 를 싣지 않는다(주소 그대로).
  원본 크기 합계는 20MiB 이하여야 한다(`037`). 생성 연결 전 저장한 초안도 첫 claim 에서 같은 상한을 확인하므로 초과하면 회차를 소모하지 않는다.
  이 경우 같은 초안의 `/generate` 재시도로는 해결되지 않으므로 더 적거나 작은 이미지로 새 초안을 만든다.
  상품 이미지 아이디 입력은 받지 않는다(D10 — 이관 이미지가 관리 키를 갖게 된 #678 뒤에 연다).
- **이미지 경계 · 개인정보 (D3 · D12)**: product 는 외부 주소를 내려받지 않고 operations 도 공개 주소를 HTTP 로 내려받지 않는다 — operations 는 아래 internal 로 고정한 키의 바이트만 받는다
  (사이즈표 IMAGE 와 같은 경계, [ai-size-chart-guide.md](ai-size-chart-guide.md) §4). 사이즈표와 달리 해시 승인 · 개인정보 제거 확인을 요구하지 않는다 — 근거는 입력이 운영자가
  상품 등록용으로 직접 올린 상품 사진(이미 공개 확정한 `products/media` 객체)이고, 초안 결과가 운영자 검토를 거쳐서만 상품에 들어가기 때문이다.
  대신 **사진에 고객 정보(이름 · 연락처 · 주소 · 주문 화면 · 송장)를 넣지 않는다** — 이미지 안의 글자는 마스킹되지 않고 AI 에 그대로 간다. 어드민 화면은 업로드 칸에 이 안내를 둔다.
- **응답**: `{draftId, status{code,name,description}, facts{...입력 그대로}, images[{url, imageType, width, height}], missingRequiredInputs[{code,name,description}],
  requestedByMemberId, requestedAt, expiresAt, rejectedAt, result?, failureNotice?, generationNo, regenerationAvailable, appliedProductId}`.
  `appliedProductId` 는 적용한 상품 아이디(문자열)이며 적용 전에는 null 이다.
  `generationNo` 는 지금 회차(0 = 시작 전, 최대 3)이고 `regenerationAvailable` 은 지금 '다시 생성'을 할 수 있는지다(B3 — 아래 재생성 문단). `missingRequiredInputs` 는 서버가 운영자 입력으로 계산한다(AI 출력이 아니다) — `PRODUCT_NAME` → `CATEGORY` →
  `THUMBNAIL_IMAGE` 순이고, 가격 · 옵션 · 재고는 초안이 담지 않아 적용 단계에서 입력한다. 카테고리 존재는 적용 때 상품 등록 검증이 본다.
- **상태**: `REQUESTED`(생성 대기) → `GENERATING`(생성 중) → `READY`(검토 대기) / `FAILED`(생성 실패) → `APPLIED`(적용 완료) / `REJECTED`(거절). 끝나지 않은 초안
  (`REQUESTED` · `GENERATING` · `READY` · `FAILED`)이 보관 기간(`product-draft.ttl`, 7일)을 넘으면 저장 값과 상관없이 `EXPIRED`(기간 만료)로 보이고 적용 · 거절할 수 없다 —
  읽을 때 판정하고 정리 작업은 두지 않는다. 상태는 domain 메서드로만 바뀌고 행의 `@Version` 이 동시 변경을 막는다 — 같은 거절이 **동시에** 겹치면
  늦은 쪽은 409 `025` 다(다시 조회하면 `REJECTED`). 차례로 다시 보낸 거절만 200 이다.
- **생성 연결(B1)**: 플래그 `product-draft.generation-enabled` 가 열려 있으면 일반 어드민 요청에서 저장 커밋 뒤 1회차 등록을 자동 시도한다. 실패해도 저장은 201 이며 반환한 `draftId` 의
  `/generate` 로 같은 회차를 재시도한다. create 를 다시 보내면 다른 초안이 생길 수 있다. 상위 트랜잭션에서 저장했으면 자동 등록 없이 `REQUESTED` 를 돌려주고,
  커밋 뒤 `/generate` 를 명시적으로 부른다. 롤백되면 등록할 초안도 없다. 명시적 `/generate` 는 트랜잭션 밖에서만 원격 등록한다. claim · bind 는 별도의 짧은 트랜잭션이다.
  operations 영수증은 `(draftId, generationNo)` 와 고정한 hash · 요청자 · 만료 시각으로 재생한다. 등록 응답과 같은 초안 · 회차 · hash 인지 검증한 뒤 jobId 를 붙인다.
  등록과 bind 사이에 거절되면 거절 상태를 유지한 채 jobId 만 기록한다. 등록 응답이 유실된 뒤 거절됐으면 추가 작업을 만들지 않으려고 `/generate` 를 막는다;
  operations 에 남은 작업은 거절된 입력 조회에서 실패하며 product 는 바뀌지 않는다.
  플래그 기본값은 false 이며 상품 적용(C2)과 운영 검증 전까지 열지 않는다.
- **결과 반영(B2b)** — 상세 GET은 저장 값만 읽는다. refresh는 JWT 행위자로 감사(`PRODUCT_DRAFT_REFRESH`)를 한 번 남기며 두 응답 모두 `Cache-Control: no-store`다.
  refresh는 기한이 남은 `GENERATING` 초안과 연결된 작업을 대상으로 하고 이 경우 기존 생성 플래그가 닫혀 있으면 400 `050`이다. 다른 상태는 저장 값을 반환하며 초안 만료는 409 `022`다.
  operations 결과 조회(§7-3)는 트랜잭션 밖에서 한 번 실행한다. 새 저장 트랜잭션에서 초안 · 회차 · 작업 · 입력 해시와 현재 만료 · 상태를 다시 검사한다.
  `PENDING`은 저장하지 않는다. `SUCCEEDED`는 정제된 제안과 `READY`, 실패 · 취소 · 확인된 작업 결과 보관 만료는 고정 실패 사유와 `FAILED`를 같이 저장한다.
  응답 계약 위반(502 `504`)과 조회·DB 장애(503 `502`)는 초안을 바꾸지 않는다. 낙관적 락 충돌은 같은 원격 결과를 새 트랜잭션에서 한 번 재판정한다.
  같은 회차가 먼저 확정되었거나 거절되었으면 그 상태를 반환한다. 회차가 바뀌거나 다시 충돌하면 409 `025`, 보관 기한이 지났으면 409 `022`다.
  `READY`의 `result`는 `{suggestion{name,description,searchTags,seoTitle,seoDescription,imageAlts[{index,altText}]},unconfirmedFacts[{code,name,description}],warnings[{code,name,description,index}]}`다.
  경고 순번은 `mustInclude` 또는 `mustAvoid`의 순번이며 정제된 제안과 정규화한 표현을 비교해 계산한다. `FAILED`는 `failureNotice`로 안내한다. 그 외 상태는 두 칸 모두 null이다.
  사실·이미지는 기존 저장 값이며 작업 ID·입력 해시·원격 실패 코드·AI 원문은 응답과 감사에 싣지 않는다. 상품 적용은 후속 단계다.
- **재생성 (B3)** — `POST /{draftId}/regenerate` 는 검토 대기(`READY`)나 다시 만들 수 있는 실패(`FAILED`)의 다음 회차를 시작한다. 첫 생성을 포함해 3회차까지이고
  실패한 회차도 센다(소진 409 `054`). 본문 `generationNo` 는 화면에 보이는 지금 회차다 — 지금 회차와 같으면 다음 회차를 시작하고, 이미 하나 더 올라가
  생성 대기(시작함) · 생성 중이면 같은 요청의 재시도로 보고 그대로 200 이다(작업이 없으면 저장한 값으로 다시 등록해 operations 영수증을 재생한다).
  그 밖의 회차 차이는 409 `025` 다. 새 초안이 필요한 실패(이미지 변경 · 입력 만료 · 결과 보관 만료 · 입력 거절 · 이미지 합계 초과)는 같은 입력으로 다시 만들어도
  같아서 409 `055` 다. 생성 중 · 적용 · 거절은 `051`, 생성 플래그가 닫혀 있으면 400 `050` 이다. 새 회차는 상태를 `REQUESTED` 로 되돌리고 이전 회차의 제안 ·
  실패 사유를 지운다 — 그래서 generation-input internal 의 상태 판정(생성 대기 · 생성 중만)은 바꾸지 않는다. 회차 · 시작한 어드민 · 시각은 새 회차 값이고
  입력 hash 는 같은 입력이라 같다. 감사는 `PRODUCT_DRAFT_REGENERATE`(회차 · 작업은 싣지 않는다)다. 실패 안내(`failureNotice`)는 다시 만들 수 있으면 '다시 생성'을 권한다.
- **매장 전체 동시 생성 3건 (B3, D13)** — 새 회차를 여는 claim(저장 뒤 자동 1회차 · `/generate` 의 1회차 · `/regenerate`)은 같은 짧은 쓰기 트랜잭션에서 단일 게이트 행
  `product.product_draft_generation_gate`(id=1)을 쓰기 잠근 뒤(대기 2초, 넘으면 409 `025`) 자리를 센다. 자리는 회차를 시작한 생성 대기 · 생성 중 초안 중
  보관 기간 안이고 회차를 시작한 지 `product-draft.generation-slot-ttl`(기본 30분)이 안 된 것이다 — 3건이면 409 `053` 이고 초안은 그대로다.
  시작한 지 오래된 초안을 빼는 것은 결과 반영이 운영자 refresh 로만 일어나 방치된 초안이 보관 기간 내내 자리를 막지 않게 하려는 것이다. 실제 AI 동시 호출 상한은
  operations 핸들러(동시 1)가 지키고 게이트는 몰려드는 요청을 막는다. 이미 시작한 회차의 재등록은 게이트를 지나지 않는다 — 그래서 시작한 지 자리 시간이 지나
자리를 놓은 "시작함 · 작업 없음" 초안을 `/generate` 로 다시 등록하면 그 순간 진행 중 생성이 3건을 넘을 수 있다(알려진 한계, 실제 AI 호출은 operations 동시 1 로 막힌다). 저장 뒤 자동 시작이 `053` 이어도 저장은 201
  `REQUESTED` 이고 `/generate` 로 다시 시도한다. 게이트 행이 없으면(아래 운영 DDL 의 insert 누락) 503 `502` 다.
- **사이즈표** — 상품 초안은 사이즈표를 만들거나 적용하지 않는다. 사이즈표는 #217 사이즈표 AI 초안의 기존 적용 경로를 따로 쓴다.
- **상품 적용 (C2)** — `POST /{draftId}/apply` 본문은 `{generationNo, product: <상품 등록 본문 — images 없이>, imageAltTexts[], confirmedFacts[]}` 이다.
  운영자가 검토한 최종 값으로 등록한다. 응답은 상품 등록과 같은 모양(200)이고 초안 응답에는 `appliedProductId` 가 생긴다.
  - **검토한 회차 (#850)** — `generationNo` 는 검토한 초안 응답의 회차다(필수, 1~3). 현재 회차와 다르면 409 `PRODUCT_DRAFT_064` 이며 적용 기록과 상품을 만들지 않는다.
    사전 판정과 등록 트랜잭션의 첫 쓰기 직전에 확인한다. 어드민 검토 화면(#360)은 화면에 표시한 회차를 본문에 보내고 `064` 에서 최신 초안을 읽어 다시 검토하도록 안내한다.
  - **컨텍스트** — 상품을 만드는 쓰기라 product 컨텍스트(`ProductDraftApplyAdminController` · `ProductAdminFacade#applyDraft`)가 받는다. 경로만 초안 자원 아래다.
    의존은 product → productdraft 한 방향이고, product Facade 가 초안의 `ProductDraftApplyProcessor` 를 부르며 초안은 domain model 로만 받는다(`architecture-guide.md` §3).
  - **검증** — 상품 등록(#9 E1 · F2)과 같은 판정 · 정제 · 가격행(#20) · 카테고리 잠금 · 이미지 복사 · 보상을 그대로 거친다(`ProductWriteProcessor` · `ProductRegistrationProcessor`).
    `product.images` 는 보내지 않는다(400 `PRODUCT_017`) — 초안 이미지를 그 순서 · 유형으로 서버가 붙이고(D15, C1 의 고정 원본 복사), `imageAltTexts` 는 초안 이미지마다
    하나(없으면 null)다. 수가 다르면 400 `PRODUCT_DRAFT_063`. 제안의 확인이 필요한 속성(`result.unconfirmedFacts`)은 모두 `confirmedFacts` 에 있어야 한다(400 `062`) —
    미확인 사실을 운영자 확인 없이 확정하지 않는다. 경고는 표시만 하고 막지 않는다. 생성 플래그가 닫혀 있으면 400 `050` 이다.
  - **전이 · 멱등** — 검토 대기(`READY`)만 적용된다(그 밖 409 `060`, 만료 `022`). 상품 등록 트랜잭션의 첫 쓰기가 초안 `READY` → `APPLIED` 와 적용 기록
    (만든 상품 · 적용한 어드민 · 시각 · 요청 hash)이라 상품 INSERT 와 함께 커밋 · 롤백된다. 요청 hash 는 검토 값(만든 어드민 제외) · 대체 텍스트 · 정렬한 확인 속성의
    정규 JSON SHA-256 이다. 회차는 별도로 확인해 종전 적용 기록의 hash 를 그대로 쓴다. `APPLIED` 는 회차를 다시 시작할 수 없다.
    적용한 회차와 hash 가 같으면 보관 기간이 지나도 만든 상품을 돌려주고, 같은 회차에서 hash 가 다르면 409 `061` 이다.
    동시 적용은 초안 행 `@Version` 으로 하나만 커밋된다. 진 쪽은 롤백(복사한 이미지 보상) 뒤 다시 읽어 회차가 같을 때만 같은 규칙으로 재시도를 판정한다.
    어떤 회차 · 작업의 제안이었는지는 초안의 생성 회차 · 작업 아이디로 남는다(모델 · 프롬프트 버전은 operations 작업이 갖는다).
  - **이미지 변경** — 초안 이미지가 고정 뒤 없어졌거나 바뀌었으면 첨부가 `PRODUCT_032` 로 거절하고, 적용은 이를 운영자 문구 409 `PRODUCT_015`("새 초안을 만들어 주세요")로
    바꾼다. 업로드 키로 붙이는 상품 등록 · 이미지 편집의 `032`("업로드한 이미지를 찾을 수 없음") 의미는 그대로다 — `015` 는 적용에서만 나온다.
  - **감사** — `PRODUCT_DRAFT_APPLY`(대상 `product-draft:<id>`, 같은 값 재생도 `SUCCESS`). 상품 등록 감사 `PRODUCT_CREATE` 는 따로 남기지 않는다.
- **기존 상품 적용 (#797)** — `POST /{draftId}/apply-to-product` 본문은 `{productId, version, name, summary?, descriptionHtml?, confirmedFacts[]}` 이다.
  운영자가 검토한 **국문 상품명 · 요약 · 상세설명만** 이미 등록된 상품에 덮어쓴다. 응답은 상품 기본 정보 수정(`PUT /products/{productId}/header`)과 같은 모양
  `{product, descriptionHtmlSanitized}`(200)이다.
  - **바꾸지 않는 것** — 판매 상태 · 공개 여부 · 영문 문구 · 가격(가격행 #20 경로) · 재고 수량 · 옵션 · SKU · 카테고리 · 맞춤 제작 · 예약 설정 · 이미지 · 대체 텍스트.
    판매 상태 · 공개 여부 · 영문 칸은 같은 트랜잭션에서 읽은 상품 값을 그대로 실어 저장한다. 읽은 뒤 다른 수정이 끼어들면 저장의 `@Version` 조건이 막아 409 `PRODUCT_010` 이다.
    이미지 대체 텍스트 제안은 초안 이미지 순서에 묶여 기존 상품 이미지와 짝이 맞는다는 보장이 없어 옮기지 않는다 — 기존 이미지 수정 화면에서 고친다.
  - **검증** — 문구 검증 · 상세설명 정제는 상품 기본 정보 수정과 같다(`ProductHeaderUpdateProcessor#replaceText`). `version` 은 운영자가 보고 있던 상품 상세의 버전이고
    다르면 409 `PRODUCT_010`, 상품이 없거나 삭제됐으면 404 `PRODUCT_001` 이다. 확인이 필요한 속성 · 생성 플래그 판정은 새 상품 적용과 같다(400 `062` · `050`).
    이미지를 옮기지 않으므로 대체 텍스트 수(`063`) · 이미지 고정(`052`)은 보지 않는다.
  - **전이 · 멱등** — 새 상품 적용(C2)의 `READY` → `APPLIED` 전이와 적용 기록 칸을 그대로 쓴다 — `applied_product_id` 는 덮어쓴 대상 상품이다(DDL 없음).
    한 트랜잭션(5초)의 첫 쓰기가 초안 전이이고 그다음 버전 검사 · 상품 수정이라, 버전 충돌이면 초안도 검토 대기로 남는다. 잠금 순서는 초안 행 → 상품 행이다.
    요청 hash 는 `["product-draft-apply-to-product/v1", 대상 상품, 버전, 상품명, 요약, 상세설명, 정렬한 확인 속성]` 의 정규 JSON SHA-256 이다 —
    같은 hash 면 상품을 다시 바꾸지 않고 지금 상품을 돌려주고, 다른 상품 · 다른 값 · 이미 새 상품으로 적용한 초안은 409 `061` 이다.
    동시 적용은 초안 행 `@Version` 으로 하나만 커밋되고, 진 쪽은 롤백 뒤 다시 읽어 같은 규칙으로 답한다.
  - **감사** — `PRODUCT_DRAFT_APPLY_TO_PRODUCT`(대상 `product-draft:<id>`, 같은 값 재생도 `SUCCESS`). 상품 수정 감사 `PRODUCT_UPDATE` 는 따로 남기지 않는다.
    대상 상품 · 검토 값 · 상세설명 원문은 감사 · 로그에 싣지 않는다(정본은 초안의 적용 기록). 어떤 회차 · 작업의 제안이었는지는 초안 행에 남는다.
  - **후속 후보** — 기존 이미지마다 대체 텍스트를 지정해 같이 적용하는 일(이미지 교체 경로의 같은 버전 재사용)은 범위 밖이다.
- **문구 검증(프롬프트 안전)**: 한 줄 칸은 유니코드 제어 문자(C0 · DEL · C1 — U+0085 포함) · 짝 없는 서로게이트 · 줄/문단 구분자(U+2028 · U+2029) ·
  방향 제어 문자(U+200E · U+200F · U+202A~202E · U+2066~2069) · 태그 문자(U+E0000~E007F)를 받지 않는다. 치수 메모는 여기에 `\n` · `\r` · 탭만 더 받는다.
  보이지 않는 지시 · 줄 나눔으로 프롬프트 데이터 칸 경계를 흉내 내지 못하게 하고, 검토 화면에 보이는 값과 저장 값이 같게 한다. 이모지용 ZWJ · 변형 선택자는 받는다.
- **생성 입력 internal (#359 PR-2a, operations 전용)** — 허용 호출자는 `SERVICE_operations-service` 뿐이다(그 밖의 서비스 토큰 · 사용자 403, 토큰 없음 401).
  플래그 `product-draft.generation-enabled`(기본 `false`)가 닫혀 있으면 둘 다 400 `PRODUCT_DRAFT_040` 이다(중단 스위치 — 이미 만든 초안의 바이트도 내보내지 않는다).
  응답은 `Cache-Control: no-store` 이고, 오류는 `Accept` 와 상관없이 JSON 봉투(`ProductDraftInternalExceptionHandler`)다.

  | 경로 | 성공 | 오류 |
  |------|------|------|
  | `GET /internal/v1/product-drafts/{draftId}/generation-input` | 200 `{draftId, status, expiresAt, facts{nameHint, materials, careNotes, measurementsNote, origin, certifications, tone, mustInclude, mustAvoid}, imageCount, images[{index, imageType, contentType, byteLength, width, height}]}` | 404 `001`(없음 · draftId ≤ 0) · 409 `022`(만료) · `041`(거절) · `042`(검토 대기 · 실패 · 적용) · `043`(원본 미고정 — PR-2a 이전 초안) · 400 `040` |
  | `GET /internal/v1/product-drafts/{draftId}/generation-images/{index}` | 200 바이트(`application/octet-stream`, `nosniff`, 봉투 없음) | 위 사유 + 404 `045`(index 음수 · 범위 밖) · 410 `044`(고정한 이미지가 없어졌거나 바뀜 — 재시도 불가) · 503 `501`(저장소 장애 — 재시도) |

  생성 대기 · 생성 중(`REQUESTED` · `GENERATING`)만 읽힌다 — 생성 대기도 받는 것은 등록 응답 유실로 상태가 아직 안 바뀌었을 수 있어서다. 스토리지 키 · ETag · 공개 주소 ·
  만든 어드민 · 카테고리 아이디는 싣지 않는다. 바이트는 고정한 ETag 조건 · 5MiB 상한으로 읽고 magic bytes 를 다시 판별해 크기 · 형식이 고정 값과 다르면 `044` 다.
- **단계** — 초안 저장 · 조회 · 거절, 생성 입력 internal, operations 작업과 등록 API, product 등록 연결(B1), 결과 반영(B2 — 상품명 · 설명 · 검색 태그 · SEO ·
  대체 텍스트 · 확인이 필요한 속성), 재생성 · 매장 전체 동시 3건 게이트(B3), 이미지 첨부 준비(C1 — 상품 등록이 초안에 고정한 관리 원본을 ETag 조건으로 복사한다,
  §2-6 "고정한 상품 미디어 원본"), 상품 적용(C2 — 위 "상품 적용")까지 있다. 기존 상품 적용은 #797 이다.
- 오류 코드: 업무 `PRODUCT_DRAFT_001`(없음 404) · `020`(적용한 초안 거절 409) · `022`(만료 409) · `025`(동시 변경 409) · `030`(이미지 주소 400) · `032`(저장소 미설정 503) ·
  `034`(대표 두 장 400) · `035`(같은 이미지 400) · `031`(업로드 확정 미디어 키 아님 400) · `033`(저장소에 없음 400) · `036`(크기 · 형식 400) · `037`(이미지 합계 초과 400) · `501`(이미지 저장소 장애 503).
  생성 연결 `050`(기능 닫힘 400) · `051`(시작 불가 상태 409) · `052`(원본 미고정 409) · `053`(매장 동시 생성 3건 409) · `054`(재생성 횟수 소진 409) ·
  `055`(새 초안 필요 — 재생성 불가 실패 409) · `502`(등록 불가 · 게이트 행 없음 503) · `504`(등록 응답 계약 위반 502).
  상품 적용 `060`(검토 대기 아님 409) · `061`(다른 값으로 이미 적용 409) · `062`(확인 안 한 속성 400) · `063`(대체 텍스트 수 400) · `064`(검토 회차 불일치 409) — 적용의 상품 쪽 코드는 `PRODUCT_015` · `017`.
  internal 전용 `040`(생성 기능 닫힘 400) · `041`(거절 409) · `042`(생성할 수 없는 상태 409) · `043`(원본 미고정 409) · `044`(이미지 바뀜 410) · `045`(이미지 순번 없음 404).
  필드 검증 `PRODUCT_DRAFT_101~126`, 경로 draftId 양수 `127`, 재생성 · 새 상품 적용 본문 `generationNo` 필수 `128` · 1~3 `129`(`ProductDraftValidationMessage`와 새 상품 적용의 `ProductValidationMessage`).
  `PRODUCT_1xx` 검증 대역이 차서 컨텍스트 접두어 `PRODUCT_DRAFT_` 를 새로 열었다(§2-11 · §2-12 와 같다). 깨진 JSON · 타입 불일치(`imageType` 오타 포함)는 서비스 공용 `PRODUCT_100` · `198` 이다.
- **게이트웨이**: 새 접두어 `/api/v1/admin/product-drafts/**` 는 §1-2 와 `ServiceRoute.PRODUCT` 에 함께 있다.

#### #359 B1 운영 DDL

`ProductSchemaSnapshotTest` 의 PostgreSQL 17 생성본에서 `product_draft` 증분과 단일 게이트 테이블을 옮겼다. 운영자가 DDL 적용 계정으로 먼저 적용하고
product 배포 뒤에도 생성 플래그는 상품 적용(C2) 전까지 닫아 둔다. 기존 초안은 `generation_no=0` 이다. 게이트 행(아래 `insert`)은 B3 배포 전에 반드시 있어야 한다 —
B3 는 새 DDL 이 없고 이 행을 잠가 동시 생성을 센다. 없으면 생성 시작 · 재생성이 503 `502` 다(`select count(*) from product.product_draft_generation_gate` = 1 확인).

```sql
set client_encoding = 'UTF8';
begin;
set local lock_timeout = '5s';

alter table product.product_draft
    add column failure_code varchar(64),
    add column generation_no integer default 0 not null,
    add column generation_requested_at timestamp(6) with time zone,
    add column generation_requested_by_member_id bigint,
    add column input_hash varchar(64),
    add column job_id bigint,
    add column result_json text;

alter table product.product_draft
    add constraint uk_product_draft_job_id unique (job_id),
    add constraint ck_product_draft_generation_no check (generation_no between 0 and 3),
    add constraint ck_product_draft_generation_fields check ((generation_no = 0 and generation_requested_by_member_id is null and generation_requested_at is null and input_hash is null and job_id is null) or (generation_no > 0 and generation_requested_by_member_id is not null and generation_requested_at is not null and input_hash is not null)),
    add constraint ck_product_draft_generating_job check (status <> 'GENERATING' or job_id is not null),
    add constraint ck_product_draft_ready_result check (status <> 'READY' or result_json is not null),
    add constraint ck_product_draft_result_json_length check (char_length(result_json) <= 32768);

create index idx_product_draft_status_expires_at
    on product.product_draft (status, expires_at);

create table product.product_draft_generation_gate (
    id integer not null,
    primary key (id),
    constraint ck_product_draft_generation_gate_singleton check (id = 1)
);

insert into product.product_draft_generation_gate (id) values (1);

comment on column product.product_draft.failure_code is '생성 실패 코드 (operations 결과의 고정 코드). 실패 전에는 null';
comment on column product.product_draft.generation_no is '시작한 AI 생성 회차 (0 = 시작 전, 1~3)';
comment on column product.product_draft.generation_requested_at is '현재 회차 생성을 시작한 시각. 시작 전에는 null';
comment on column product.product_draft.generation_requested_by_member_id is '현재 회차 생성을 시작한 어드민 회원 아이디 (외부 FK: auth-service member.id). 시작 전에는 null';
comment on column product.product_draft.input_hash is '생성 입력 정규 JSON 의 SHA-256 (소문자 hex 64자). 첫 회차를 시작할 때 정하고 재시도는 이 값을 보낸다';
comment on column product.product_draft.job_id is '현재 회차 생성 작업 아이디 (외부 FK: operations-service job.id). 등록 응답 반영 전에는 null';
comment on column product.product_draft.result_json is 'AI 생성 결과 JSON — 32768자 이하, 결과 반영 전에는 null';
comment on table product.product_draft_generation_gate is 'AI 상품 초안 매장 전체 생성 게이트';
comment on column product.product_draft_generation_gate.id is '단일 게이트 행 (항상 1)';

commit;
```

#### #359 C2 운영 DDL

`product_draft` 에 적용 기록 칸 넷과 CHECK 를 더한다(추가만 한다). 적용 API 가 없던 동안 `APPLIED` 행은 생길 수 없으므로 CHECK 는 기존 행을 깨지 않는다 —
적용 전에 `select count(*) from product.product_draft where status = 'APPLIED'` 가 0 인지 확인한다. DDL 을 먼저 적용하고 product 를 배포한다.

```sql
set client_encoding = 'UTF8';
begin;
set local lock_timeout = '5s';

alter table product.product_draft
    add column applied_at timestamp(6) with time zone,
    add column applied_by_member_id bigint,
    add column applied_product_id bigint,
    add column apply_request_hash varchar(64),
    add constraint ck_product_draft_applied check ((status = 'APPLIED') = (applied_product_id is not null and applied_by_member_id is not null and applied_at is not null and apply_request_hash is not null));

comment on column product.product_draft.applied_at is '적용 시각. 적용 전에는 null';
comment on column product.product_draft.applied_by_member_id is '적용한 어드민 회원 아이디 (외부 FK: auth-service member.id). 적용 전에는 null';
comment on column product.product_draft.applied_product_id is '적용으로 만든 상품 아이디 (#359 C2). 적용 전에는 null';
comment on column product.product_draft.apply_request_hash is '적용 요청(검토 값) 정규 JSON 의 SHA-256 (소문자 hex 64자) — 같은 값의 재시도는 같은 상품을 돌려준다';

commit;
```

### 2-15. 결제 준비 · 승인 · 조회 (payment-service, #14)

고객 전용(`hasRole('CUSTOMER')`, ADMIN 403). 회원은 토큰 주체이고 요청에 memberId 를 받지 않는다. 흐름 · 상태 · 오류 코드 전체의 정본은
[payment-guide.md](payment-guide.md) §3-4 다 — 여기는 계약 요약이다.

| API | 성공 | 주요 오류 |
|-----|------|-----------|
| `POST /api/v1/payments` `{orderId}` | 새 결제 시도 201 · 이미 있는 활성 시도 200 — `PaymentPrepareResponse`(아래 칸 + `paymentDueAt`) | 404 `PAYMENT_002` · 409 `PAYMENT_003`(결제 대기 아님) · `PAYMENT_004`(기한 임박) · `PAYMENT_005`(KRW 아님) · `PAYMENT_012` · 503 `PAYMENT_011` · `PAYMENT_015`(결제 게이트 닫힘) |
| `POST /api/v1/payments/confirm` + `Idempotency-Key`(UUID, 필수) `{paymentKey, pgOrderId, amount{amount, currency}}` | 200 — DONE · FAILED · UNKNOWN | 400 `PAYMENT_008`(금액) · `PAYMENT_009`(결제키) · `PAYMENT_113`(키 없음) · `PAYMENT_114`(UUID 아님) · 404 `PAYMENT_001` · 409 `PAYMENT_006` · `PAYMENT_007`(처리 중) · `PAYMENT_014`(키 재사용) · 500 `PAYMENT_013` · 503 `PAYMENT_010` + `Retry-After` · `PAYMENT_015` · 승인 직전 주문 재확인의 404 `PAYMENT_002` · 409 `PAYMENT_003` · `PAYMENT_004` · `PAYMENT_012` |
| `GET /api/v1/payments/{paymentId}` | 200 | 404 `PAYMENT_001`(없음 · 남의 결제) |

- 응답 칸: `paymentId` · `orderId` · `pgOrderId`(문자열), `status`(metadata), `amount`(§2-3), `orderName`, `method`(metadata | null), `easyPayProvider` | null,
  `approvedAt` | null, `failure{code, message}` | null(FAILED 만). 결제키 · 미확정 이유 · 주문 반영 여부 · 승인 시작 시각은 내리지 않는다.
- 결제 준비는 `Idempotency-Key` 를 받지 않는다 — 업무 키(주문 아이디 + 주문당 활성 결제 시도 하나, DB 유니크 키)로 멱등이다(§6 의 internal 업무 키와 같은 방식).
- 결제 승인의 멱등은 §6 그대로다 — `(memberId, Idempotency-Key)` 를 결제 행에 기록하고, 같은 키의 재요청은 처음 결과(현재 상태)를 저장 없이 돌려준다. 처리 중이면 409 `PAYMENT_007`.
  503 `PAYMENT_010` 은 청구가 없었다는 뜻이다 — 같은 본문으로 다시 보낸다(키는 같아도 새로 만들어도 된다). UNKNOWN · 504 · 500 `PAYMENT_013` 은 상태 조회로 확인한다.
- 결제 준비 · 승인은 운영 결제 게이트(`payment.enabled`, 기본 false — #308 · #15 뒤에 운영에서 켠다)가 닫혀 있으면 503 `PAYMENT_015` 다. 상태 조회는 막지 않는다.

#### 어드민 결제 목록 (#15, 읽기 범위)

`GET /api/v1/admin/payments` — `AdminAuthority.SETTLEMENT_READ`(ADMIN · OWNER — MANAGER · STAFF 는 403 `SECURITY_005`, `security-guide.md` §3-1), `PageResponse<PaymentAdminItem>`. 고객 · internal DTO 와 분리한다.

| 파라미터 | 규칙 | 오류 |
|---|---|---|
| `status` | `PaymentStatus` 10개 상태 또는 조회 전용 `REFUND_FAILED`(취소거절 이력) · `EXTERNAL_REFUNDED`(외부 확인 환불 이력, #693). 미지정이면 전체 | 변환 실패 400 `PAYMENT_198` |
| `orderId` | 선택적 양의 주문 아이디. 다른 서비스는 호출하지 않고 저장된 아이디만 비교 | 400 `PAYMENT_102` · `198` |
| `orderSynced` | 선택적 boolean. 저장된 주문 성공 회신 수신 여부로 거른다 | 변환 실패 400 `PAYMENT_198` |
| `page` · `size` | 0부터 · 기본 20, size 1~100. 고정 결제 아이디 내림차순 | 400 `PAYMENT_116` · `117` |

- 필터는 AND 이다. 없는 주문이나 조건에 맞는 결제가 없으면 200 빈 `contents`이며, 뒤쪽 빈 페이지도 필터 전체의 정확한 `totalElements`를 보존한다.
- 항목은 `paymentId`, `orderId`, `status`, `amount`, `method`, `unknownReason`, `orderSynced`, `orderSyncFailureCode`,
  `createdAt`, `updatedAt`, `approvalStartedAt`, `approvedAt`, `externalRefund` 이다. 아이디는 문자열, 금액은 `{amount, currency}`, 상태 · 수단 · 미확정 이유는 metadata,
  시각은 UTC ISO 이다. 수단 · 미확정 이유 · 주문 회신 거절 코드 · 승인 시작/완료 시각 · `externalRefund` 는 null 일 수 있다.
  `unknownReason`은 DONE/FAILED에도 과거 원인으로 남을 수 있어 지우지 않는다.
- `amount`는 서버에 저장된 **결제 시도 원금**이다. 환불 차감 잔액 · 실제 수납액 · PG 대사 결과로 해석하지 않는다.
- `orderSynced=false`는 READY 등 미승인 상태에도 있다. DONE 중 성공 회신 미확인을 보려면 `status=DONE&orderSynced=false`로 조회한다.
  그중 `orderSyncFailureCode=null`은 회신 미확인, 코드가 있으면 거절 회신이다. 어느 쪽도 자동 재전송 대상으로 보지 않는다 (`payment-guide.md` §6).
- 결제키 · 고객 승인 멱등 키 · PG 원문 메시지 · 회원 개인정보는 projection과 응답에서 제외한다. 목록은 외부 호출 · 쓰기 · PG 재조회 · 재승인을 하지 않는다.
- `PaymentAdminFacade`의 읽기 전용 REPEATABLE_READ에서 목록/count를 같은 조건으로 읽고, 비어 있지 않은 페이지면 외부 확인 환불 집계를 한 번 더 읽어 최대 3회 질의다
  (#693, 아래). N+1과 스키마 변경은 없다.
  주문 조건은 `idx_payment_order_id`, 상태+회신 조건은 `idx_payment_status_order_synced_id`, 전체 최신순은 PK를 활용할 수 있다.
  상태만 거르면 중간 회신 컬럼 때문에 별도 정렬이 필요할 수 있으며 초기 운영자 조회 규모에서 수용한다.
- `status=REFUND_FAILED`는 조회 전용 **취소거절 이력** 필터다. 해당 결제의 `payment_cancel.status=REJECTED` 원장이 하나 이상 존재하면 포함한다.
  PENDING 미확정 · SUCCEEDED만 있는 결제는 제외하며, 다른 클레임의 후속 성공 뒤에도 거절 이력이 있으면 포함한다. 현재 미처리 환불/재시도 필요 여부를 판정하지 않는다.
  응답 `status`는 실제 PaymentStatus metadata(DONE · CANCELED 등)를 유지한다. 거절 원장이 여러 개여도 결제는 한 번만 나오며 `orderId` · `orderSynced`와 AND로 조합한다.
  기존 페이지 · ID 내림차순 · 목록/count 동일 조건을 유지하고, 알 수 없는 상태 입력은 계속 400 `PAYMENT_198`이다. 새 상태 · 엔티티 · DDL · PG 호출은 없다.
  FE는 선택 항목을 "취소거절 이력"으로 표시하고 실제 응답 상태를 사용한다(계약 검토자 `seonghoho`). 웹훅 · 자동 복구 · 알림은 #15 후속 범위다.
  **예외(#693)** — 거절 원장이 외부 확인 환불(`EXTERNAL_PG_REFUNDED` · `OFF_PG_REFUNDED`)로 바뀌면 그 행은 더 이상 `REJECTED` 가 아니므로 이 필터에서 저절로 빠진다.
  같은 결제에 다른 거절 행이 남아 있으면 계속 포함하고 `EXTERNAL_REFUNDED` 에도 나온다.
- `status=EXTERNAL_REFUNDED`(#693)는 조회 전용 **외부 확인 환불 이력** 필터다. `payment_cancel.status` 가 `EXTERNAL_PG_REFUNDED` · `OFF_PG_REFUNDED` 인 원장이
  하나 이상 있는 결제를 포함한다. `REFUND_FAILED` 와 같은 상관 EXISTS · 목록/count 동일 조건 · AND 조합 · 결제 한 번만 반환 규칙을 따르고, 응답 `status` 는 실제
  결제 상태다(PG 밖 환불만 있는 결제는 DONE 그대로). FE 표시 문구 제안은 "외부 환불 확인".
- `externalRefund`(#693) = `{pgAmount: {amount, currency}, offPgAmount: {amount, currency}, unreconciledOffPgAmount: {amount, currency}}`, 외부 확인 환불 원장이 없으면 null. 필터와 무관하게 모든 항목에 싣는다.
  `pgAmount` 는 `EXTERNAL_PG_REFUNDED` 합(PG 상점관리자 등 — PG 잔액이 줄었다), `offPgAmount` 는 `OFF_PG_REFUNDED` 합(계좌 송금 등 — PG 잔액 · 결제 상태 무관)이며
  모두 결제 통화, 없는 채널은 `amount: 0` 이다. `unreconciledOffPgAmount`(#879)는 결제사 대조 없이 근거로 기록한 몫이고 **`offPgAmount` 에 이미 들어 있으므로 더하지 않는다** —
  0 보다 크면 FE 는 "결제사 대조 없음"을 함께 표시한다. 우리 PG 취소 성공(`SUCCEEDED`)은 넣지 않으며 `amount`(결제 시도 원금)에서 빼지 않는다.
  집계는 페이지의 결제 아이디로 `payment_id IN (...)` + 상태 · 통화별 GROUP BY 한 문장이다(`idx_payment_cancel_payment_id`, `payment-guide.md` "어드민 결제 목록").

#### 어드민 정산 요약 · 불일치 목록 · 불일치 직접 해소 (#219 PR3a 읽기 · PR3b 직접 해소)

payment-service `settlement` 컨텍스트의 어드민 진입(`adapter/in/admin`)이다. 조회 두 경로는 `AdminAuthority.SETTLEMENT_READ`(ADMIN · OWNER — MANAGER · STAFF 는 403 `SECURITY_005`,
`security-guide.md` §3-1)이고, 직접 해소(아래)는 `SETTLEMENT_MANAGE`(ADMIN · OWNER)다. 응답은 모두 `Cache-Control: no-store` 다. 재대사 진입은 PR3c 이며 이번 범위가 아니다.

`GET /api/v1/admin/settlements?from=yyyy-MM-dd&to=yyyy-MM-dd` — PG 매출일별 원화(KRW) 정산 요약. `Response<List<SettlementDayAdminItem>>`, 페이지 없음(최대 92행).

| 파라미터 | 규칙 | 오류 |
|---|---|---|
| `from` · `to` | 필수. 매출일(한국 시간) `yyyy-MM-dd`, 양 끝 포함 | 누락 400 `SETTLEMENT_103` · `105`, 형식 오류(없는 날짜 포함) 400 `104` · `106` |
| 기간 | 시작 ≤ 끝, 시작 · 끝 포함 **92일 이하**(대사 허용 90일 + 여유 2일), 끝은 **어제(KST)까지**(오늘 이후는 거절 — 오늘은 PG 자료가 일부라 수집하지 않는다) | 400 `SETTLEMENT_111`(순서 · 길이), `112`(오늘 이후) |

- 정렬은 매출일 내림차순이다. **기간 안에 행이 없는 날짜는 채우지 않는다** — FE 가 빈 날을 "아직 수집하지 않음"으로 표시한다(수집 실패는 `FAILED` 행이 따로 있다).
- 항목: `soldDate`(`yyyy-MM-dd`), `status`(metadata — `COLLECTING` 수집 중 · `COLLECTED` 수집 완료 · `RECONCILED` 대사 완료 · `FAILED` 실행 실패), `itemCount`,
  `pgAmountTotal` · `feeTotal` · `payOutTotal`(금액 `{amount, currency}`, 마지막 수집의 값 — 승인 +, 취소 − 라 **음수일 수 있다**), `mismatchCount`(마지막 대사가 본 결제들의 미해결 수),
  `collectedAt` · `reconciledAt`(UTC ISO, 한 번도 수집 · 대사하지 않았으면 null). 실행 아이디 · 실행 시작 시각 · 내부 아이디는 내리지 않는다.
- **지급 예정일 관측 (#221)** — 각 행에 nullable `payoutSchedule` 을 추가한다. `dates` 는 토스 정산 거래에 저장된 지급 예정일(`yyyy-MM-dd`)의 중복 없는 오름차순 배열이다.
  기간 조건은 매출일에만 적용하므로 지급 예정일은 기간 밖일 수 있다. `undatedItemCount` 는 지급 예정일 값이 없는 거래 수, `source` 는 `TOSS_SETTLEMENT`,
  `observedAt` 은 해당 행의 마지막 수집 성공 시각(`collectedAt`, UTC ISO)이다. 날짜는 PG가 알려 준 예정이며 실제 입금 확인과 별개다.
- 한 번도 수집에 성공하지 않은 행(`collectedAt=null`)의 `payoutSchedule` 은 null이다. 성공 거래가 0건이면 `dates=[]` · `undatedItemCount=0` 이고, 날짜가 없는 거래만 있으면
  `dates=[]` · `undatedItemCount>0` 이다. 최신 실행이 `FAILED` · `COLLECTING` 이어도 마지막 수집에 성공한 값은 제공한다. 저장 거래 수가 요약의 `itemCount` 와 다르면 지급 예정일
  관측만 null이고 기존 행과 금액·시각은 제공한다. DB 조회 실패는 기존 서버 오류 응답으로 처리한다.
- `settlement_day` 의 `uk_settlement_day_sold_date_currency` 로 범위를 조회하고, 수집 성공일이 있을 때만 그 매출일과 통화에 해당하는 거래를 지급 예정일별로 한 번 집계한다.
  두 질의는 `Facade` 의 `REPEATABLE_READ` 읽기 전용 트랜잭션에서 같은 스냅숏을 본다. 추가 인덱스는 없다.
- FE 영향 — 기존 목록에 선택적으로 사용할 중첩 필드가 추가된다. `payoutSchedule=null`, 날짜 없는 거래, 수집에 성공한 0건을 구분한다. FE 계약 리뷰어는 `seonghoho` 다.

`GET /api/v1/admin/settlements/mismatches?status=&type=&from=&to=&page=&size=` — 결제 기록과 PG 정산 내역이 어긋난 건. `Response<PageResponse<SettlementMismatchAdminItem>>`.

| 파라미터 | 규칙 | 오류 |
|---|---|---|
| `status` | 선택. `OPEN`(미해결) · `RESOLVED`(해결). 미지정이면 전체 | 값 오류 400 `SETTLEMENT_109` |
| `type` | 선택. `AMOUNT` · `STATUS` · `MISSING_IN_PG` · `MISSING_IN_LEDGER` · `CANCEL_TOTAL`. 미지정이면 전체 | 값 오류 400 `SETTLEMENT_110` |
| `from` · `to` | 선택이지만 **둘 다 있거나 둘 다 없어야** 한다. **처음 발견한 매출일**(`sold_date`) 기준이며 기간 규칙은 요약과 같다(92일 · 어제까지) | 하나만 400 `SETTLEMENT_113`, 형식 `104` · `106`, 기간 `111` · `112` |
| `page` · `size` | 0부터 · 기본 20, size 1~100 | 400 `SETTLEMENT_107` · `108` |

- 필터는 AND 이다. 정렬은 발견 시각(`detectedAt`) 내림차순, 같으면 불일치 아이디 내림차순이다. 조건에 맞는 건이 없으면 200 빈 `contents` 이고 뒤쪽 빈 페이지도 전체 `totalElements` 를 보존한다.
- 항목: `mismatchId`(문자열), `soldDate`(처음 발견한 대사의 매출일 — 다시 발견해도 바뀌지 않는다), `paymentKey`(**앞 8자 + `***` 로 가림** — 원문은 응답에 없다), `paymentId`(문자열, 결제 기록 누락이면 null —
  어드민 결제 목록의 `paymentId` 와 맞춰 보는 용도), `type` · `status` · `resolution`(metadata, `resolution` 은 미해결이면 null), `expected`(우리 결제 기록 쪽) · `actual`(PG 쪽)(금액 `{amount, currency}`,
  `actual` 은 취소분이 섞이면 음수일 수 있다 — 종류마다 비교 대상이 다르다), `detectedAt`(마지막으로 발견한 시각) · `resolvedAt`(UTC ISO, 미해결이면 null),
  `resolutionNote`(PR3b — `resolution` 이 `MANUAL`(직접 확인 후 해소)일 때 운영자가 적은 사유, 그 밖에는 null). 해소한 관리자 아이디는 내리지 않는다(이름은 auth 소관 — 감사 로그로 추적한다).
- **주문번호(PG 주문 번호) · 고객 정보는 응답에 없다.** 결제키 원문은 DB 에만 있고 projection 에서 Processor 가 가려 Info 로 넘긴다.
- 쿼리는 QueryDSL 한 건 + count 한 건(같은 `REPEATABLE_READ` 읽기 스냅숏)이다. 인덱스는 `idx_settlement_mismatch_status_detected_at`(`status`, `detected_at`) 하나를 더했다 —
  종류 · 매출일 필터는 상태로 좁힌 뒤 거른다(불일치는 운영자가 닫아 가는 소수 행이다). 운영 DDL 은 PR 본문에만 적는다(`create index concurrently`, `begin`/`commit` 밖).
- 예외 처리는 settlement 패키지 핸들러(`SettlementExceptionHandler`, 범위 `domainlayer.settlement`)가 어드민 진입까지 덮는다. 폴백은 서비스 공용 `PAYMENT_198`(형식) · `PAYMENT_199`(필수)다.

`POST /api/v1/admin/settlements/mismatches/{mismatchId}/resolve` `{reason}` — 운영자가 직접 확인한 불일치를 "직접 확인 후 해소"(`MANUAL`)로 닫는다(#219 PR3b).
권한 `AdminAuthority.SETTLEMENT_MANAGE`(ADMIN · OWNER — MANAGER · STAFF 는 403 `SECURITY_005`, 고객 403, 무토큰 401), 감사 `SETTLEMENT_MISMATCH_RESOLVE`(`security-guide.md` §11-4).
성공 200 `Response<SettlementMismatchAdminItem>` — 닫힌 뒤의 불일치 한 건(위 목록 항목과 같은 모양, `status` = `RESOLVED` · `resolution` = `MANUAL` · `resolutionNote` · `resolvedAt`)이다.

| 입력 | 규칙 | 오류 |
|---|---|---|
| `mismatchId`(경로) | 양수 아이디. 목록의 `mismatchId` 문자열을 그대로 쓴다 | 양수가 아님 400 `SETTLEMENT_114`, 숫자가 아니거나 범위 밖 400 `PAYMENT_198` |
| `reason`(본문) | 필수. **앞뒤 공백(전각 공백 포함)을 뺀 뒤 1~500자**이고 줄바꿈 · 탭 · 서식 문자는 쓸 수 없다. 고객 개인정보 · 주문번호 · 계좌번호는 적지 않는다 | 없음 · 공백만 400 `SETTLEMENT_115`, 500자 초과 400 `SETTLEMENT_116`, 제어 · 서식 문자 400 `SETTLEMENT_117`, 깨진 JSON 400 `PAYMENT_100` |
| 대상 | 없는 불일치 | 404 `SETTLEMENT_005` |
| 상태 | 이미 해결된 불일치(자동 해소 · 직접 해소 모두) — 사유를 덮어쓰지 않는다 | 409 `SETTLEMENT_006` |
| 동시성 | 읽은 뒤 재대사(또는 다른 운영자)가 같은 행을 먼저 바꿨다(낙관적 락) — 아무것도 쓰지 않는다 | 409 `SETTLEMENT_007` |

- **사유는 저장하고 응답(`resolutionNote`)에 싣지만 로그 · 감사 줄에는 넣지 않는다** — 자유 입력이라 주문번호 · 개인정보가 섞일 수 있다. 감사 줄은 `action · actorMemberId · target(settlement-mismatch:<아이디>) · result` 뿐이고
  실패(404 · 409 포함)도 한 줄 남긴다. 관리자 아이디는 토큰의 memberId 로만 남기고 본문으로 받지 않는다.
- **재대사와의 관계** — 직접 닫은 불일치는 다음 대사가 같은 기대 · 실제 금액을 다시 찾아도 다시 열지 않는다(금액이 바뀌면 다시 연다). 닫을 때마다 해소 이력(누가 · 언제 · 어떤 금액을 보고 · 어떤 사유로)이
  `payment.settlement_mismatch_resolution` 에 쌓이고 다시 열어도 지우지 않는다. **이력 조회 API 는 후속이다** — 이번 범위가 아니다(`payment-guide.md` §10).
- 새 FE 계약: 항목에 `resolutionNote` 가 더해졌고(기존 필드 변경 없음), 해소 API 를 호출한다. 응답 안의 `resolution.name` 은 "직접 확인 후 해소"다. FE 계약 리뷰어는 `seonghoho` 다.

#### 어드민 정산 재대사 등록 (#219 PR3c, operations-service)

`POST /api/v1/admin/settlement-reconcile-jobs` `{from, to}` — 지난 기간의 PG 정산 대사를 다시 돌리는 **작업을 등록**한다. 처음 켠 직후의 90일 백필과 어긋난 날의 재대사에 쓴다.
권한 `AdminAuthority.SETTLEMENT_MANAGE`(ADMIN · OWNER — MANAGER · STAFF · 고객은 403 `SECURITY_005`, 무토큰 401), 감사 `SETTLEMENT_RECONCILE_REQUEST`(`security-guide.md` §11-4).
소유는 operations-service 의 `settlementreconcile` 컨텍스트이고 게이트웨이는 `/api/v1/admin/settlement-reconcile-jobs/**` 를 operations 로 보낸다(§1-2).

- **요청** — `from` · `to` 는 `yyyy-MM-dd`(PG 매출일, KST, 둘 다 포함)이다.
- **응답 202** `Response<SettlementReconcileJobsResponse>`(no-store) — `jobs: [{ jobId(String), from, to }]`(**최신 묶음이 먼저**) · `dayCount`(요청 기간 전체 일수).
  진행 · 결과는 FE 가 각 `jobId` 로 기존 `GET /api/v1/admin/jobs/{jobId}` 를 읽어 본다 — 작업 이름 "정산 대사", 작업 종류 조회 권한 `SETTLEMENT_READ`. 결과 요약 문구는
  "n일 중 m일 확인, 새로 맞지 않는 거래 k건"(건너뛴 날이 있으면 ", 기간이 지나 건너뜀 s일")이고 결과 JSON 에는 `totalDays` · `confirmedDays` · `skippedDays` · `newMismatchCount` · `summary` 가 있다.
- **7일 묶음** — 기간을 종료일부터 과거로 **7일씩 끊어 묶음 하나가 작업 하나**가 된다(90일이면 13개 — 7일 12개 + 6일 1개). 한 작업의 실행 시간 상한(2시간)이 날짜당 최악 약 15분 × 7일 기준이고,
  실패 · 재시도 범위를 작게 하려는 것이다. 요청 하나는 한 트랜잭션이라 중간에 실패하면 앞서 등록한 작업도 함께 취소된다.
- **더블 클릭 · 재요청 안전** — 같은 묶음(`settlement-reconcile:<from>:<to>`)의 진행 중 작업이 있으면 새로 만들지 않고 그 작업을 돌려준다(같은 요청을 두 번 보내면 같은 `jobId`).
  끝난 작업의 키는 다시 쓸 수 있어 재대사를 다시 요청할 수 있다. 날짜별 대사는 멱등이라 겹쳐 돌려도 안전하다.
- **일부 묶음만 실패했을 때** — 묶음(작업)은 서로 독립이라 하나가 실패해도 다른 묶음은 계속 돈다. FE 는 `jobs[]` 마다 작업 상태를 따로 보여 준다
  (예: 13개 중 12개 `SUCCEEDED`, 1개 `FAILED`).
  - 한 묶음 안에서 일부 날짜만 payment 가 바쁘거나(409 `SETTLEMENT_002`) 잠시 실패(503 · 연결 오류)하면, 그 날짜만 미완료로 두고 나머지 날짜는 끝까지 확인한다.
    작업은 재시도(최대 3회)하고, 소진되면 `FAILED` 다. 결과 요약은 "7일 중 5일 확인, …" 처럼 확인한 날 수를 남긴다.
  - 정산 대사가 꺼졌거나(payment 409 `SETTLEMENT_001`) 요청 계약이 어긋나면 재시도 없이 바로 `FAILED` 다. 실패 안내는 작업 상세의 운영자 문구로 본다.
  - 새 불일치 알림은 실패한 묶음이라도 이미 확인한 날짜의 건수로 나간다.
  - 복구: 실패한 묶음의 `from` · `to` 로 이 API 를 다시 부르면 그 묶음만 새 작업으로 등록된다. 같은 전체 기간을 다시 보내도 된다 — 아직 도는 묶음은 같은 작업을 돌려받고,
    끝난 묶음은 다시 돌지만 멱등이라 안전하다(시간만 든다).

| 입력 · 상태 | 규칙 | 오류 |
|---|---|---|
| `from` · `to` | 둘 다 필수 | 시작일 없음 400 `SETTLEMENT_RECONCILE_101`, 종료일 없음 400 `SETTLEMENT_RECONCILE_102` |
| 형식 | `yyyy-MM-dd` 가 아니거나 없는 날짜(2026-02-30) · 깨진 JSON | 400 `SETTLEMENT_RECONCILE_100` (필드 이름은 `fieldErrors`) |
| 순서 | `from` ≤ `to` | 400 `SETTLEMENT_RECONCILE_103` |
| 종료일 | 어제(KST) 이전 — 오늘 · 미래는 PG 정산 자료가 일부라 오탐을 만든다 | 400 `SETTLEMENT_RECONCILE_104` |
| 시작일 | 오늘(KST) − 90일 이후 — payment 대사 허용 범위(`SettlementCalendar#reconcilable`)와 같은 경계 | 400 `SETTLEMENT_RECONCILE_105` |
| 기능 플래그 | `operations.settlement-reconcile.enabled`(env `SETTLEMENT_RECONCILE_ENABLED`) 꺼짐 — 등록하지 않는다. 문구 "정산 대사가 꺼져 있습니다." | 409 `SETTLEMENT_RECONCILE_001` |
| 동시 등록 | 같은 묶음이 동시에 등록돼 겹쳤다(다시 누르면 먼저 만든 작업을 받는다) | 409 `SETTLEMENT_RECONCILE_002` |
| 등록 실패 | 작업 엔진 일시 오류 | 503 `SETTLEMENT_RECONCILE_501` |

- 검증 순서는 본문 필수 · 형식 → 기간 규칙(순서 → 종료일 → 시작일) → 기능 플래그다. 400 은 등록하지 않는다. 문구는 운영자가 읽는 말이다.
- **작업 쪽 방어** — 작업 핸들러가 실행 시점에 같은 규칙을 다시 본다. 형식 오류 · 7일 초과 · 종료일이 오늘 이후면 재시도 없는 실패다. 등록 뒤 날이 바뀌어 **오늘 − 90일보다 앞선 날짜는 실패시키지 않고
  건너뛰며** 요약에 일수를 남긴다. payload 가 `{}` 인 정기 실행(플래너)은 그대로 어제부터 7일 전이다.
- 새 FE 계약: 정산 화면에서 기간을 골라 이 API 를 호출하고, 응답의 `jobs[].jobId` 로 작업 상세(`/admin/jobs/{id}`)를 보여 준다. FE 계약 리뷰어는 `seonghoho` 다.

### 2-16. 어드민 주문 관리 (order-service, #17 PR-1)

| API | 권한 | 응답 | 오류 |
|-----|------|------|------|
| `GET /api/v1/admin/orders?status=&from=&to=&page=0&size=20` | `AdminAuthority.ORDER_READ` | 200 `PageResponse<{orderId, memberId, status, orderName, totalAmount, currency, recipientName, createdAt, paymentDueAt}>` — 최신순(주문 시각 · 아이디 내림차순) | 400 `ORDER_144`(page) · `145`(size 1~100) · `146`(from ≥ to) · `198`(모르는 상태 · 시각 형식) |
| `GET /api/v1/admin/orders/{orderId}` | `AdminAuthority.ORDER_READ` | 200 `{orderId, memberId, status, nextStatuses[], currency, items[], amounts{itemsAmount, shippingFee, totalAmount}, shippingAddress, histories[], paymentDueAt, createdAt}` — 어드민 전용 DTO(고객 응답과 나눈다). `items[]` 는 `{skuId, productId, productName, optionName, unitPrice, quantity, canceledQuantity, lineAmount, customOrder, customOptions[]}` | 400 `ORDER_141` · 404 `ORDER_001` |
| `PATCH /api/v1/admin/orders/{orderId}/status` `{status, reason?}` | `AdminAuthority.ORDER_MANAGE` | 200 바뀐 상세(위와 같은 모양). 이미 그 상태면 바꾸지 않고 200 | 400 `ORDER_147`(status) · `148`(사유 200자) · `151`(사유 제어 문자 · 깨진 문자) · `027`(배송 완료 사유 없음) · 404 `ORDER_001` · 409 `ORDER_020`(표 밖 · 출고 보류 취소가 있는 주문의 제작 중 · 상품 준비중 전환 — "환불 확인 필요", #695) · `023` · `024` · `025` |
| `POST /api/v1/admin/orders/status-changes` `{orderIds[], status, reason?}` | `AdminAuthority.ORDER_MANAGE` | 200 `{changedCount, unchangedCount, failedCount, results[{orderId, result, errorCode, message}]}` — 요청 순서 | 400 `ORDER_147` · `148` · `149`(1~100개) · `150`(중복) · `151` · `152`(숫자 문자열 · long 범위) · `153`(배송 완료는 일괄 불가) |

- **어드민이 직접 바꾸는 전이**(`AdminStatusChangePolicy`): 결제 완료 → 제작 중(맞춤 제작 항목이 있을 때만) · 상품 준비중, 제작 중 → 상품 준비중, 배송 중 → 배송 완료.
  전이 표(`order-flow-guide.md` §1) 밖은 `ORDER_020`, 표 안이지만 다른 흐름이 바꾸는 전이(결제 완료 #14 · 만료 #96 · 출고=송장 등록 #18 · 취소 · 반품 #15 · #16 · 구매 확정)는
  `ORDER_023`, 맞춤 제작 항목 없이 제작 중은 `ORDER_024` 다(취소 요청 → 결제 완료 · 제작 중 · 상품 준비중은 부분 취소 정리 · 취소 거절 #17 A4 의 몫이라
  `ORDER_023`). 어드민이라고 아무 상태로나 바꾸지 않는다. 상세의 `nextStatuses` 가 지금 누를 수 있는 버튼이다.
- **출고 보류 (#695 PR-1)** — 목표가 제작 중 · 상품 준비중인데 그 주문에 출고 보류 취소(열린 취소 · 환불은 나갔는데 주문을 정리하지 못한 취소)가 있으면 주문 상태와 무관하게
  409 `ORDER_020` 이고 `message` 는 "현재 주문 상태(환불 확인 필요)에서는 할 수 없는 요청입니다." 다. 일괄 변경도 같은 판정이라 그 주문만 `FAILED` · `ORDER_020` 이다.
  배송 중 → 배송 완료는 막지 않는다. 정책 판정(020 표 밖 · 023 · 024 · 027) 뒤에 보고, 이미 목표 상태(200 그대로)면 보지 않는다. **`nextStatuses` 는 보류를 보지 않는다**
  — 버튼이 보여도 409 일 수 있다(FE 는 020 의 `message` 를 그대로 보인다). 수습은 어드민 주문 정리 API(`GET`·`POST /api/v1/admin/claims/{claimId}/order-settlement`)로 한다(`order-flow-guide.md` §1-1 · §5).
- **배송 완료** — 고객의 반품 · 구매 확정 기간이 여기서 시작하므로 사유(배송을 확인한 근거)가 있어야 하고(없으면 400 `ORDER_027`), 한 건씩만 바꾼다(일괄은 400 `ORDER_153`).
  정상 경로는 delivery-service 의 배송 완료 반영(§2-18)이고 이 버튼은 예외 처리용이다. 수동 완료도 `delivered_at`(자동 구매 확정 기준)을 지금 시각으로 채운다 (#18).
- **동시성** — 주문마다 새 트랜잭션에서 읽고 바꾸며, 저장은 `@Version` 비교다. 읽은 뒤 고객 취소 · 결제 · 다른 운영자가 먼저 커밋했으면 409 `ORDER_025` 이고 아무것도 쓰지 않는다
  (둘 중 하나만 성공). 새로고침한 상세의 `nextStatuses` 로 다시 판단한다. 다시 읽어 이미 목표 상태면(다른 운영자가 같은 목표로 먼저 바꿈) 실패가 아니라 그대로 둔 것(`UNCHANGED` · 200)이다.
- **일괄 변경** — 주문마다 따로 바꿔 한 건의 실패가 다른 건을 되돌리지 않는다. `result` 는 `CHANGED` · `UNCHANGED`(이미 그 상태) · `FAILED`(`errorCode` · `message` 는
  단건과 같은 업무 오류. 예상 못 한 저장 오류는 원인을 싣지 않은 `ORDER_026`). 실패한 주문만 다시 보내면 된다. 주문 아이디는 JS 정밀도 때문에 숫자 문자열로 받는다.
- **취소된 수량** (#684 PR-3) — 상세 · 상태 변경 응답의 `items[].canceledQuantity`(정수, 0 이상)는 결제 뒤 일부 취소로 빠진 수량이다. 환불 처리 중 · 환불 실패 취소도
  넣고(거절된 취소는 뺀다) 없으면 0 이다. `quantity` 는 주문 수량 그대로이고 남은 수량은 `quantity − canceledQuantity` 다. 줄 금액(`lineAmount`) · `amounts` 는 주문 시점
  값 그대로다 — **FE 는 이 값으로 남은 금액 · 환불액을 계산하지 않는다**(일부 취소는 배송비 재부과 · 환불이 있어 단가 × 남은 수량과 다르다, #684 PR-3 결제 검토 LOW).
  환불액은 클레임 상세의 `expectedRefund` 다. 목록(`GET /api/v1/admin/orders`)에는 싣지 않는다. 결제 후 전체 취소 주문(처리 중부터 전 수량)과 고객 일부 취소
  (#684 PR-4b, §2-17 "고객 일부 취소")가 이 값을 채운다. FE 계약 리뷰어는 `seonghoho` 다.
- **이력** — 바꾼 관리자는 access 토큰의 memberId 로만 남긴다(본문으로 받지 않는다). `histories[]` 는 `{fromStatus, toStatus, changedBy{code, name, description}, changedById, reason, reasonCode, changedAt}`
  이고 `changedBy` 는 고객 · 관리자 · 자동 처리 · 연동 처리다(§2-8 업무 언어). 주문 접수 줄은 `fromStatus` 가 null 이다.
  `reason` 은 화면에 그대로 그리는 문구다 — 운영자가 적은 사유(`changedBy=ADMIN`)는 그대로, 자동 · 연동 · 고객 동작이 남긴 사유 코드(`PAYMENT_TIMEOUT` 등,
  `OrderStatusHistoryReason` · 고객 취소 사유 `OrderCancelReason`)는 업무 문구로 바꿔 싣고 `reasonCode{code, name, description}` 을 함께 싣는다(#883).
  저장 값은 코드 그대로다. 운영자 사유 · 사유 없음 · 모르는 코드면 `reasonCode` 는 null 이고 `reason` 은 저장된 문자열이다.
- **개인정보** — 목록의 받는 분과 상세 배송지의 받는 분 · 연락처는 가리고(홍*동 · 010****5678), 상세 주소 · 배송 요청 사항은 있으면 `****` 다. 기본 주소 · 도시 · 주 · 우편번호는
  지역 정보라 그대로 둔다. 맞춤 제작 입력값(치수 등)도 제작에 필요해 그대로 보인다. 원문은 송장 출력(#18)처럼 꼭 필요한 경로가 감사와 함께 다룬다. 사유 · 배송지는 로그에 남기지 않는다.
- **감사** — 목록 · 상세 열람과 상태 변경(성공 · 실패, 일괄은 주문마다)을 `admin.audit` 한 줄로 남긴다(`security-guide.md` §11-4 — `ORDER_SEARCH` · `ORDER_VIEW` · `ORDER_STATUS_CHANGE`).
- **목록** — 기간은 주문 시각 `[from, to)` (UTC)이고 비면 그쪽 끝이 열려 있다. 정렬은 주문 시각 → 아이디 내림차순이고 `idx_orders_status_created_at_id` · `idx_orders_created_at_id` 범위로 읽는다(건수 쿼리도). 첫 상품명 · 항목 수 · 받는 분은 그 페이지 주문만 묶어 읽는다(항목 1번 · 배송지 1번).
  결제수단 필터는 order 에 결제 정보가 없어 결제 연동(#14) 뒤에 더한다. 클레임 조회 · 수습(다시 시도 · 수동 환불 확정 · 복원 생략 종결) · 반품 승인 · 거절 ·
  결제 후 취소 거절은 아래 계약이다.

#### 어드민 수동 환불 대사 목록 (#910 B)

`GET /api/v1/admin/claims/manual-refund-reconciliations`는 `SETTLEMENT_READ` 권한이 있는 대표만 호출한다.
`page` 기본 0, `size` 기본 20(1~100), `page × size` 범위 초과는 `ORDER_167`이다.
클레임 아이디 내림차순의 `PageResponse`와 `Cache-Control: no-store`를 반환한다. 항목은 문자열 `claimId`, `paymentId`, `orderId`(연결 미확인 시 null),
`reason`(코드·이름·설명), `firstObservedAt`, `lastObservedAt`이다. `reason.code`는 `PENDING`, `PERMANENT_DIVERGENCE`, `RESTORATION_FAILED`,
`ORDER_CLEANUP_FAILED`, `CORRELATION_ERROR`다. 목록 읽기 실패는 503 `ORDER_064`다. 성공 조회는 `CLAIM_REFUND_RECONCILIATION_SEARCH`로 감사한다.
목록은 공개할 수 있는 저장 관측을 보여주므로 초기 및 수집 중단 시점에는 최신 원장과 차이가 있을 수 있다. 어드민 화면과 operations 알림은 후속이다.

#### 어드민 클레임 조회 · 결제 후 취소 다시 시도 · 수동 환불 확정 · 복원 생략 종결 · 반품 승인 · 거절 · 결제 후 취소 거절 (#17) · 주문 정리 (#695) · '환불 없음' 수동 확정 (#795)

조회 두 경로는 `AdminAuthority.ORDER_READ`(ADMIN · OWNER · MANAGER · STAFF), 다시 시도 · 반품 승인 · 거절은 `AdminAuthority.ORDER_MANAGE`(ADMIN · OWNER · MANAGER),
수동 환불 확정 · 복원 생략 종결 · 결제 후 취소 거절 · '환불 없음' 수동 확정 · 주문 정리 실행은 `AdminAuthority.SETTLEMENT_MANAGE`(ADMIN · OWNER — 대표만,
`security-guide.md` §3-1)다.
주문 정리 미리보기는 돈 대조 금액을 보이는 정산 조회라 `AdminAuthority.SETTLEMENT_READ`(ADMIN · OWNER — MANAGER · STAFF 403)다.
CUSTOMER는 403, 무토큰은 401이며 기존 order-service Gateway 경로와 어드민 Swagger 그룹에 포함된다.

| API | 응답 | 검증/오류 |
|-----|------|-----------|
| `GET /api/v1/admin/claims?orderId=&type=&status=&page=0&size=20` | 200 `PageResponse<{claimId,orderId,type,status,expectedRefund,requestedAt}>` | page 0 이상 `ORDER_144`, size 1~100 `ORDER_145`, orderId 양수 `ORDER_141`, page×size가 JPA offset 한도 초과 `ORDER_167`, 타입·범위 오류 `ORDER_198` (400) |
| `GET /api/v1/admin/claims/{claimId}` | 200 `{claimId,orderId,type,status,expectedRefund,requestedAt,items:[{orderItemId,quantity,reason}],recovery:{situation,nextAutomaticAttemptAt,retryable,refundConfirmable,completable,cancellationRejectable,lastDecision:{reason,decidedAt}\|null,version},returnApproval:{fault,restock,deduction,approvedAt}\|null,returnDecision:{approvable,rejectable,reason\|null,defaultFault,refundByFault:[{fault,amount}]}\|null,decisionHistory:[{kind,reason,decidedAt}]}` | claimId 양수 `ORDER_166` (400), 없음 `ORDER_032` (404), 타입·범위 오류 `ORDER_198` (400) |
| `POST /api/v1/admin/claims/{claimId}/retries` `{expectedVersion}` (#17 A2b) | 200 다시 읽은 상세(위와 같은 모양) | expectedVersion 없음 · 음수 `ORDER_169` · claimId `ORDER_166` (400), 없음 `ORDER_032` (404), 버전 불일치 · 동시 변경 `ORDER_037` · 다시 시도할 수 없음(처리 완료 · 승인 전 · 거절된 반품 · 주문 상태 이상) `ORDER_038` · 자동 처리 중(lease 안) `ORDER_039` (409), 결제 취소 결과 미반영 `ORDER_036` · 재시도 스케줄러 꺼짐 `ORDER_040` (503) |
| `POST /api/v1/admin/claims/{claimId}/refund-confirmation` `{expectedVersion,reason,channel,refundedOn?,transferReference?}` (#17 A3 · #693 · #879) | 200 다시 읽은 상세(위와 같은 모양) + `refundConfirmation:{outcome,channel\|null,pgReconciled\|null}`(이 응답에만, 상세 조회 · 다른 동작은 null) | expectedVersion 없음 · 음수 `ORDER_169` · 사유 없음 · 공백 `ORDER_170` · 200자 초과 `ORDER_148` · 제어 문자 `ORDER_151` · channel 없음 · `PG`/`OFF_PG` 정확 일치가 아님 `ORDER_175` · refundedOn 만 빠짐 · `YYYY-MM-DD` 실제 날짜가 아님 `ORDER_180` · transferReference 만 빠짐 · 영문 숫자 하이픈 1~50자가 아님 · 하이픈만 `ORDER_181` · claimId `ORDER_166` (400), 없음 `ORDER_032` (404), 버전 불일치 · 동시 변경(같은 주문 잠금 경합 포함) `ORDER_037` · 환불 실패가 아님 · 결과 미확인 · 막힘인데 다시 시도 기한 안 · 주문이 취소 요청 · 취소 완료(반품은 반품 요청)가 아님 · 취소 · 반품 정리 판정 불가 `ORDER_041` · 결제 기록에서 환불을 확인하지 못함(메시지가 묶음별 할 일을 안내, 근거 없는 가상계좌 · USD · 결제키 없는 결제 포함) `ORDER_062` (409), 재시도 스케줄러 꺼짐 `ORDER_040` · 결제 기록 확인 불가(결제 쪽에는 기록됐을 수 있음 — 같은 동작을 다시) `ORDER_063` (503) |
| `POST /api/v1/admin/claims/{claimId}/completion` `{expectedVersion,reason}` (#17 A3) | 200 다시 읽은 상세(위와 같은 모양) | 본문 검증은 위와 같다(`ORDER_169` · `170` · `148` · `151`, 400), 없음 `ORDER_032` (404), 버전 불일치 · 동시 변경 `ORDER_037` · 종결 후보가 아님(복원 결과 미확인 · 주문 상태 이상 · 다른 상태) · 주문 전 수량 취소인데 주문이 취소 완료가 아님 `ORDER_041` (409) |
| `POST /api/v1/admin/claims/{claimId}/return-approval` `{expectedVersion,fault?,restock,deductionAmount:{amount,currency},expectedRefundAmount:{amount,currency}}` (#17 B2c-2) | 200 다시 읽은 상세(위와 같은 모양 — 같은 요청에서 환불 · 복원을 이어 `status` 가 `COMPLETED` 등으로 나아가 있을 수 있다) | expectedVersion `ORDER_169` · restock 없음 `ORDER_171` · deductionAmount 없음 · 음수 · 통화 없음 `ORDER_172` · expectedRefundAmount 없음 · 0 이하 · 통화 없음 `ORDER_173` · 모르는 귀책 · 통화 `ORDER_100` · claimId `ORDER_166` (400), 없음 `ORDER_032` (404), 버전 불일치 · 동시 변경(같은 주문 잠금 경합 포함) `ORDER_037` · 결정할 수 없는 반품 `ORDER_042` · 다른 반품 환불 진행 중 `ORDER_043` · 환불액 0 이하 `ORDER_044` · 환불액 계산 불가 `ORDER_045` · 환불액 · 통화가 화면과 다름 `ORDER_046` (409), 재시도 스케줄러 꺼짐 `ORDER_040` · 결제 취소 결과 미반영 `ORDER_036` (503) |
| `POST /api/v1/admin/claims/{claimId}/return-rejection` `{expectedVersion,reason}` (#17 B2c-2) | 200 다시 읽은 상세(위와 같은 모양) | 본문 검증은 확정 · 종결과 같다(`ORDER_169` · `170` · `148` · `151`, 400), claimId `ORDER_166` (400), 없음 `ORDER_032` (404), 버전 불일치 · 동시 변경(같은 주문 잠금 경합 포함) `ORDER_037` · 결정할 수 없는 반품 `ORDER_042` (409) |
| `POST /api/v1/admin/claims/{claimId}/cancellation-rejection` `{expectedVersion,reason}` (#17 A4) | 200 다시 읽은 상세(위와 같은 모양 — `status` `REJECTED`, `recovery.lastDecision` 에 사유) | 본문 검증은 확정 · 종결과 같다(`ORDER_169` · `170` · `148` · `151`, 400), claimId `ORDER_166` (400), 없음 `ORDER_032` (404), 버전 불일치 · 동시 변경(같은 주문 잠금 경합 · 저장 경합 포함) `ORDER_037` · 거절할 수 없는 접수(결제사 거절 환불 실패가 아님 · 결과 미확인 · 주문이 취소 요청이 아님 · 같은 주문의 다른 취소 진행 중 · 되돌릴 상태를 이력에서 확인 못 함 · 결제 기록 불일치) `ORDER_041` · 결제사에서 이미 환불됨 `ORDER_052` · 결제사에서 환불 없음을 확인 못 함 `ORDER_053` · 결제사 조회로 확인할 수 없는 결제 `ORDER_078`('환불 없음' 수동 확정이 켜져 있을 때만, 꺼져 있으면 `ORDER_053`) (409), 결제사 확인 불가 `ORDER_054` (503) |
| `POST /api/v1/admin/claims/{claimId}/no-refund-confirmation` `{expectedVersion,reason,evidenceSource,irreversibleAcknowledged}` (#795) | 200 다시 읽은 상세(위와 같은 모양 — `status` `REJECTED`, `recovery.lastDecision` 에 메모, 결정 이력 종류는 취소 거절과 같은 `CANCELLATION_REJECTION`) | expectedVersion `ORDER_169` · 메모 `ORDER_170` · `148` · `151` · evidenceSource 없음 · `PG_CONSOLE` 정확 일치가 아님 `ORDER_178` · irreversibleAcknowledged 없음 · false `ORDER_179` · claimId `ORDER_166` (400), 없음 `ORDER_032` (404), 버전 불일치 · 동시 변경 `ORDER_037` · 거절할 수 없는 접수 `ORDER_041` · 결제사에서 이미 환불됨 `ORDER_052` · '환불 없음'으로 확정하지 못함 `ORDER_079`(묶음별 안내) (409), 결과 확인 불가 `ORDER_080` · 기능 꺼짐 `ORDER_081` (503) |
| `GET /api/v1/admin/claims/{claimId}/order-settlement` (#695 PR-3 · 반품 PR-4) | 200 `{claimId,orderId,version,action\|null,blocker\|null,settleable,orderStatus\|null,nextOrderStatus\|null,restoresStock,refundCheck:{paid\|null,settledRefund\|null,returnDeduction\|null,expectedSettledRefund\|null,matched},notices:[{code,name,description}]}` · `Cache-Control: no-store` — 잠그지 않고 아무것도 바꾸지 않는다. 대상이 아니어도 막힌 이유와 함께 200 | claimId `ORDER_166` (400), 없음 `ORDER_032` (404) |
| `POST /api/v1/admin/claims/{claimId}/order-settlement` `{expectedVersion,expectedOrderStatus,expectedAction,reason}` (#695 PR-3 · 반품 PR-4) | 200 다시 읽은 상세(위와 같은 모양 — 재고를 되돌리는 정리는 같은 요청에서 복원을 이어 `status` 가 `COMPLETED` · `RESTORATION_FAILED` · `REFUNDED`(복원 미확인) 중 하나, 출고 뒤 종결 · 재고로 되돌리지 않는 반품은 `COMPLETED`) | expectedVersion `ORDER_169` · expectedOrderStatus 없음 · `OrderStatus` 이름 정확 일치가 아님 `ORDER_176` · expectedAction 없음 · `CANCEL_ORDER`/`RESUME_ORDER`/`KEEP_ORDER`/`CLOSE_WITHOUT_RESTOCK`/`COMPLETE_RETURN`/`RESUME_DELIVERED` 정확 일치가 아님 `ORDER_177` · 사유 `ORDER_170` · `148` · `151` · claimId `ORDER_166` (400), 없음 `ORDER_032` (404), 버전 불일치 · 동시 변경(같은 주문 잠금 경합 포함) `ORDER_037` · 정리 대상 아님 `ORDER_041` · 정리 방법을 정할 수 없음 · 다른 취소 진행 중 · 배송 완료 주문의 다른 반품 진행 중 `ORDER_074` · 환불 합계 불일치 `ORDER_075` · 정리 방법 · 주문 상태가 미리보기와 다름 `ORDER_076` (409), 재시도 스케줄러 꺼짐 `ORDER_040` · 주문 정리 꺼짐 · 운영 DDL 미적용 `ORDER_077` (503) |

- **결제 후 취소 거절 (#17 A4, `cancellation-rejection`)** — 결제사가 환불을 거절해 멈춘 결제 후 취소(`recovery.situation` `REFUND_REJECTED`)를 대표가 끝내고 주문을
  취소 요청 전 상태(결제 완료 · 제작 중 · 상품 준비중 — 주문 이력의 직전 상태)로 되돌린다. 환불 · 재고 복원은 하지 않는다. 누르면 서버가 **결제사에 이 취소의 환불이
  없었는지 한 번 확인**하고(payment 무환불 판정, `payment-guide.md` §8-1) 없었음이 확인된 경우에만 거절한다 — 이미 환불됐으면 409 `ORDER_052`(결제 관리 화면에서 환불을
  확인하고 "환불 완료로 확정"), 확인하지 못했으면 409 `ORDER_053`(잠시 뒤 다시, 계속되면 결제 관리 화면 확인), 확인 자체가 안 되면 503 `ORDER_054`(잠시 뒤 다시)다.
  세 경우 모두 클레임 · 주문은 그대로다. `cancellationRejectable` 은 클레임만 본 후보(결제사가 거절한 환불 실패 · 자동 처리 중 아님)이고 상세 조회는 결제사에 묻지 않는다 —
  주문 상태 · 같은 주문의 다른 취소 · 이력 · 결제 기록이 맞지 않으면 실행 때 409 `ORDER_041` 이다. 결과 미확인(`REFUND_UNCONFIRMED`)은 돈이 나갔을 수 있어 후보가 아니다.
  재시도 스케줄러 게이트(`ORDER_040`)는 걸지 않는다(이어지는 자동 단계가 없다). 같은 화면으로 다시 보내면 409 `ORDER_037`, 거절된 접수는 다시 시도 `ORDER_038` · 확정 · 거절
  `ORDER_041` 이다. 사유는 클레임 결정 칸(`recovery.lastDecision`)과 주문 이력(`ADMIN`)에 남고, 고객 화면에는 상태 "거절"만 보인다(사유 · 알림 없음).
  감사 `CLAIM_CANCELLATION_REJECT`(성공 · 실패). 거절된 주문의 고객 재취소는 409 `ORDER_055` 이고 고객 상세 · 내역의 `cancelable` 은 false 다(§2-17, #17 PR-3).
  가상계좌 · USD · 결제키 없는 결제는 결제사 대조 대상이 아니라 일반 거절로 닫을 수 없다 — '환불 없음' 수동 확정이 켜져 있으면 409 `ORDER_078`(수동 확정 안내),
  꺼져 있으면 기존 409 `ORDER_053` 이다. **근거 없는 수동 환불 확정도 같은 이유로 409 `ORDER_062`(대조 불가)로 막힌다**(#693, payment 가 `PG_CHECK_UNSUPPORTED` 로 기록하지 않는다).
  이 결제들의 "환불 없음" 출구는 아래 '환불 없음' 수동 확정(#795), 결제사 밖 "환불함" 출구는 근거를 붙인 수동 환불 확정(#879)이고, 켜기 전에는 운영 개방 게이트에서
  막는다(`deploy-guide.md` 게이트 ⑧).
- **'환불 없음' 수동 확정 (#795, `no-refund-confirmation`)** — `ORDER_078` 을 받은 결제(결제사 조회로 무환불을 확인할 수 없는 결제)의 취소를, 대표가 결제사 관리자 화면에서
  이 취소의 환불이 없었음을 확인하고 거절로 닫는다. 서버는 payment 에 확인 근거(JWT 관리자 · `PG_CONSOLE` · 메모)와 함께 **되돌릴 수 없는 '환불 없음' 봉인**을 한 번
  요청하고, 확정된 경우에만 일반 취소 거절과 같은 기록(클레임 `REJECTED` · 주문 직전 상태 · `ADMIN` 이력)을 남긴다. 본문은
  `{expectedVersion, reason, evidenceSource: "PG_CONSOLE", irreversibleAcknowledged: true}` 이고 실행자 칸은 없다(JWT 에서만).
  - **FE 는 `reason`(메모)을 다듬지 않고 그대로 보낸다** — payment 가 같은 클레임의 재요청을 최초 메모와 글자 단위로 대조한다. 재시도 때는 같은 대표가 같은 메모를
    그대로 보낸다 — 보낸 메모를 클레임별로 보관해(새로고침에도 남게) `ORDER_080` 뿐 아니라 `ORDER_037` · 500 뒤에도 다시 채운다. 봉인 뒤 거절 기록(tx2)이 업무 밖
    이유로 실패하면 일반 500 으로 오기 때문이다. 메모에 고객 개인정보 · 계좌번호 · 결제키를 적지 않는다.
  - `ORDER_079` 는 안내 묶음별 문구를 `%s` 에 담는다(환불 진행 중 — 잠시 뒤 같은 메모로 · 결제사 조회가 되는 결제 — 일반 취소 거절을 쓴다 · 결제 쪽 기록과 요청이 다름 —
    처음 확정한 대표가 같은 메모로, 그래도 안 되면 시스템 관리자 · 요청 거절 · 결제 기록 이상 — 시스템 관리자). payment 가 `sealed=true` 로 답하면 "결제 쪽에 이 취소의 환불
    재요청을 막는 기록(결제사 거절 또는 봉인)이 있다"를 덧붙인다. 사유 코드는 응답에 싣지 않는다. FE 는 서버 문구를 그대로 보인다.
  - `ORDER_080`(503)은 "결제 쪽에는 기록됐을 수 있으니 메모를 바꾸지 말고 같은 내용으로 다시"다. `ORDER_081`(503)은 기능 플래그
    `order.claim.manual-no-refund.enabled` 가 꺼진 상태다(기본 꺼짐, payment 를 부르지 않는다).
  - 같은 화면으로 다시 보내면(성공 뒤) 409 `ORDER_037` 이고 payment 를 다시 부르지 않는다. 감사 `CLAIM_NO_REFUND_CONFIRM`(성공 · 실패, 메모 원문 없음).
    흐름 · 실패 표 정본은 `order-flow-guide.md` §5 "'환불 없음' 수동 확정" 이다.
- **주문 정리 (#695 PR-3 · 반품 PR-4, `order-settlement`)** — 환불은 기록됐는데 주문 상태가 맞지 않아 멈춘 결제 후 취소 · 승인된 반품(`recovery.situation`
  `ORDER_STATUS_MISMATCH`, 클레임 `RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)`)을 대표가 사유와 함께 정리한다. **결제사에 환불을 다시 요청하지 않는다** — 결제 관리 화면에서 환불을 확인한 뒤에만 누른다.
  규칙 정본은 `order-flow-guide.md` §5 "주문 정리" 다. 재고를 손으로 조정 · SQL 보정한 건에는 쓰지 않는다(재고를 되돌리는 정리는 이 취소 · 반품의 수량을 재고로 한 번 더 되돌린다).
  **FE 는 미리보기의 `version` · `orderStatus.code` · `action.code` 를 그대로 `expectedVersion` · `expectedOrderStatus` · `expectedAction` 으로 보낸다** — 서버가 주문 →
  클레임을 잠근 뒤 같은 판정을 다시 해 버전이 다르면 409 `ORDER_037`, 잠근 주문 상태나 판정한 정리 방법이 다르면 409 `ORDER_076`(미리보기를 다시 본다)이다.
  미리보기 `blocker` 는 실행 오류와 짝이다 — `FEATURE_OFF` 503 `ORDER_077` · `NOT_TARGET` 409 `ORDER_041` · `ORDER_NOT_SETTLEABLE` · `OTHER_CANCELLATION_OPEN` 409 `ORDER_074` ·
  `REFUND_TOTAL_MISMATCH` 409 `ORDER_075` · `AUTO_PROCESSING_OFF` 503 `ORDER_040`. 막힌 이유의 우선순위는 기능 꺼짐 → 데이터 이유 → 자동 처리 꺼짐(재고를 되돌리는 정리에서만)이고,
  설정 이유로만 막혔으면 `action` · `nextOrderStatus` · `notices` 를 참고용으로 그대로 싣는다(데이터 이유면 `action` null). `settleable` 은 `blocker` 가 null 일 때만 true 다.
  정리 방법(`action`, metadata)은 `CANCEL_ORDER`(취소 완료) · `RESUME_ORDER`(취소 요청 → 결제 완료) · `KEEP_ORDER`(그대로) — 취소에서는 셋 다 이 취소의 수량을 재고로 되돌린다 —
  과 `CLOSE_WITHOUT_RESTOCK`(출고된 주문, 재고 복원 없이 `COMPLETED`)이다. 반품(PR-4)은 `COMPLETE_RETURN`(반품 완료) · `RESUME_DELIVERED`(반품 요청 → 배송 완료) ·
  `KEEP_ORDER`(그대로)이고 재고 복원 여부는 방법이 아니라 반품 승인 기록(`restock`)을 따른다 — 화면은 `restoresStock` 으로 보인다(취소 · 반품 모두 이 값이 정본).
  `notices` 는 `RETRIEVE_SHIPPED_GOODS` · `REMAINING_QUANTITY_SHIPS`(취소), `MANUAL_RESTOCK_CHECK`(재고로 되돌리는 반품 — 손으로 이미 재고에 넣은 수량이 없는지 확인) ·
  `RETURN_NOT_RESTOCKED` · `OTHER_RETURN_OPEN` · `PURCHASE_CONFIRMED_KEPT`(반품)와 `OTHER_UNSETTLED_CANCELLATION` · `OTHER_UNSETTLED_RETURN`(같은 주문에 정리할 취소 · 반품이
  더 있음 — 대상 유형과 무관하게 붙는다)이다. 안내는 표시 전용이다 — 실행 요청에 보내지 않고 409 `ORDER_076` 재대조에도 들지 않는다. 새 `blocker` 값은 없다.
  `refundCheck` 는 저장된 값만 본 돈 대조(결제 총액 `paid`, 기록된 환불 합 `settledRefund` = 정산된 취소 + 반품 환불, 정산된 반품 차감액 합 `returnDeduction`(정산된 반품이 없으면 null),
  기대 환불 합 `expectedSettledRefund`, 넷 다 `MoneyItem` · 계산할 수 없으면 null)이다. `expectedSettledRefund` 는 반품이 없으면 주문서 총액 − 남은 수량 금액, 남은 수량이 모두
  반품됐으면 주문서 총액 − `returnDeduction`, 일부만 반품됐으면 null(서버는 `settledRefund` + `returnDeduction` ≤ `paid` 만 본다)이다. `blocker` 가 `REFUND_TOTAL_MISMATCH` 면 `matched` 는 false 지만 반대는 성립하지 않는다 — 다른 이유로 먼저 막혔거나 계산할 수 없어도
  false 다. 막힌 이유는 `blocker` 로만 판단한다. 미리보기는 표시용이다 — 실행이 같은 판정을 다시 한다.
  실행은 한 커밋에서 클레임 · 누적 결정 이력(`ORDER_SETTLEMENT`) · 주문 이력(주문이 바뀌면 `ADMIN` · 사유)을 남기고, 재고를 되돌리는 정리면 커밋 뒤 다시 시도와 같은 재고 복원을
  잇는다(복원이 끊겨도 200 — 클레임은 `REFUNDED` + lease 로 남아 스케줄러가 잇는다). 헤더 멱등 키는 없다 — 같은 화면으로 다시 보내면 409 `ORDER_037` 이다.
  감사 `CLAIM_ORDER_SETTLEMENT_VIEW`(미리보기) · `CLAIM_ORDER_SETTLE`(실행), 둘 다 성공 · 실패이고 사유 원문 · 판정 결과는 넣지 않는다.
  기능 플래그 `order.claim.order-settlement.enabled`(기본 false)와 운영 DDL 순서는 `deploy-guide.md` "주문 정리 켜기" 다.
- **반품 승인 · 거절 (#17 B2c-2)** — 권한 `ORDER_MANAGE`. 승인 본문의 `fault` 가 없으면 상세의 `defaultFault` 다. `expectedRefundAmount` 는 화면에서 본
  "고른 귀책의 `refundByFault` 금액 − 차감액"이다 — 서버가 주문을 잠그고 미리보기와 **같은 판정 · 산식**으로 다시 계산해 금액 · 통화가 다르면 409 `ORDER_046`(차감액 통화가
  주문 통화와 다를 때도), 0 이하면 `ORDER_044` 다. 판정 409 는 미리보기 `reason` 과 짝이다 — `NOT_DECIDABLE` `ORDER_042` · `RETURN_IN_FLIGHT` `ORDER_043` ·
  `NOT_CALCULABLE` `ORDER_045`. 승인은 재시도 스케줄러가 켜져 있어야 받는다(503 `ORDER_040`, 다시 시도와 같은 게이트). 200 이어도 결제사가 환불을 거절했을 수 있으니
  `status` · `recovery.situation` 을 다시 읽는다. 거절은 진행 중 반품 · 결제 대조를 보지 않고(환불이 없다), 열린 반품이 남지 않으면 주문이 배송 완료(정산한 반품이 전량이면
  반품 완료)로 돌아가며 사유가 클레임 결정 칸(`recovery.lastDecision`)과 주문 이력에 남는다.
- **반품 결정 미리보기 `returnDecision` · 승인 기록 `returnApproval` (#17 B2c)** — 상세에서 접수(`REQUESTED`) 반품에만 `returnDecision` 이 있고 그 밖은 null 이다.
  `approvable` 은 지금 승인할 수 있는지(`reason` 이 null), `rejectable` 은 지금 거절할 수 있는지다 — 거절은 반품 접수 + 주문 반품 요청만 보므로 `reason` 이
  `NOT_DECIDABLE` 일 때만 false 다. `reason`(metadata, 승인 가능이면 null)은 `NOT_DECIDABLE`(반품 접수가 아님 — 읽는 사이 승인 · 거절된 경우 포함 · 주문이 없거나 반품 요청이 아님)
  · `RETURN_IN_FLIGHT`(같은 주문의 다른 반품 환불 진행 중) · `NOT_CALCULABLE`(결제 기록 없음 · 결제 금액과 주문 총액 불일치 등 데이터 이상)
  · `REFUND_NOT_OPEN`(데이터 판정은 모두 통과했지만 재시도 스케줄러 `order.cancellation.retry.enabled` 가 꺼져 승인이 503 `ORDER_040` 인 상태 — 데이터 이유가 있으면
  그쪽이 먼저 보인다)이다. 주문이 없으면 거절도
  주문을 정리할 수 없어 B2c-2 부터 `NOT_DECIDABLE` 이다(B2c-1 은 `NOT_CALCULABLE`). `defaultFault`(metadata `CUSTOMER` ·
  `SELLER`)는 항목 사유로 정한 기본 귀책, `refundByFault` 는 승인 가능하거나 `REFUND_NOT_OPEN`(표시용)일 때만 `CUSTOMER` · `SELLER` 순으로 정책 금액(차감 전, `MoneyItem`)을 준다 — **0 이하일 수 있다**
  (재부과액이 반품 상품 금액보다 크면 승인할 수 없다). 미리보기는 잠그지 않으므로 표시용이고, 승인 API 가 같은 판정 · 산식을 다시 한다.
  승인된 반품에는 `returnApproval`(운영자가 고른 귀책 `fault` metadata · `restock` · 차감액 `deduction` · 승인 시각)이 있고 승인자 아이디는 내지 않는다.
  결정 대기 반품 상세는 미리보기를 위해 주문(주문이 반품 요청이면 같은 주문 클레임 목록 · 결제 기록까지)을 더 읽는다 — 항목 수와 무관한 고정 횟수다.
- **처리 상황 `recovery` (#17 A2b)** — 운영자는 비개발자라 원시 오류 코드(`PAYMENT_*` · `PRODUCT_*`) · 시도 횟수 · 결제 아이디를 내지 않는다.
  `situation` 은 `{code,name,description}` metadata 이고 `NO_ACTION`(처리 끝 · 승인 전 · 거절된 반품 · 거절된 취소) · `AUTO_PROCESSING`(환불 대기 · 복원 대기) · `REFUND_UNCONFIRMED` ·
  `REFUND_WAITING`(취소 · 반품 — 같은 결제의 다른 환불에 막힘, #17 B2b · 취소는 #684 PR-4a) · `REFUND_REJECTED` · `RESTORATION_UNCONFIRMED` · `RESTORATION_REJECTED` ·
  `ORDER_STATUS_MISMATCH` 다(도메인 `ClaimRecoverySituation`). 화면은 name · description 을 그대로 보인다. 승인된 반품(#17 B2b)도 취소와 같은 처리 상황 · 버튼 플래그 · 수습 API 를 쓴다.
  **#684 PR-4a 부터 결제 후 취소의 실패 코드 `PAYMENT_016` 도 `REFUND_REJECTED` 가 아니라 `REFUND_WAITING`** 이다 — 아래 반품 막힘과 같게 `retryable=true`, 수동 환불 확정
  (`refundConfirmable`)은 다시 시도 기한(접수 + 14일)이 닫힌 뒤에만 true 다(부분 취소로 한 결제에 취소가 여럿이 됐다 — `order-flow-guide.md` §1-4). 취소 거절
  (`cancellationRejectable`)은 그대로 true 다 — 결제사 진짜 거절도 016 이라 겹침과 가르지 못하고, 거절 실행은 payment 무환불 판정을 요구한다.
- **반품 수습 (#17 B2b)** — 다시 시도는 반품 환불 실패를 `APPROVED`(환불 대기)로, 복원 실패를 `REFUNDED` 로 다시 연다. 결제 취소 키 기한 기준은 **승인 시각** + 14일이다.
  **반품의 `REFUND_WAITING`(실패 코드 `PAYMENT_016`)은 결제사 거절이 아니다** — 같은 결제의 다른 반품 환불이 아직 처리 중이면 payment 가 이 반품의 결제 취소를 만들지 않고
  016 을 준다. **돈이 나가지 않았을 수 있으므로** 다시 시도가 열려 있고(`retryable=true`), 수동 환불 확정은 결과 미확인과 같이 다시 시도 기한이 닫힌 뒤에만 열린다.
  반품 수동 확정은 주문이 반품 요청일 때만 받고, 같은 커밋에서 주문을 정리한다(전량 환불 → 반품 완료, 열린 반품 없이 일부 → 배송 완료, 열린 반품 있음 → 그대로).
  주문 상태가 바뀌면 주문 이력에 `ADMIN` · 사유를 남긴다. 재고로 되돌리지 않는 반품은 확정과 함께 `COMPLETED` 다. 같은 주문의 다른 반품 처리와 겹치면 409 `ORDER_037` 이다.
  반품 복원 생략 종결은 주문 상태를 보지 않는다(반품 복원은 주문이 구매 확정으로 갔어도 진행한다). 반품의 `ORDER_STATUS_MISMATCH` 는 취소와 같이 다시 시도 · 확정 · 종결 대상이
  아니고 주문 정리(`order-settlement`, #695 PR-4)로 수습한다.
  `nextAutomaticAttemptAt` 은 대기 상태일 때 자동 처리가 다시 확인할 시각, 아니면 null 이다. `retryable` 은 다시 시도 버튼을 보일지이며 선점 조건과 같은 판정이다.
  `version` 은 다시 시도 · 확정 · 종결 요청의 `expectedVersion` 으로 그대로 보내는 화면 버전(0 이상 정수)이다.
- **다시 시도 (#17 A2b)** — 결과 미확인 환불 실패(`REFUND_UNCONFIRMED`) · 재고 복원 실패(`RESTORATION_FAILED`)는 그 단계의 대기 상태로 다시 열고,
  lease 가 끝난 대기 상태는 그대로 선점한다. **결제사가 거절한 환불(`REFUND_REJECTED`)은 다시 시도하지 않는다(409 `ORDER_038`, `retryable=false`)** —
  payment 는 같은 claimId 의 거절 원장 때문에 늘 `PAYMENT_016` 을 돌려주므로 다시 보내도 진짜 거절 사유만 지워진다. 그 건은 대표 관리자의 수동 확정(A3) 몫이다.
  환불 단계는 결제 취소 키 기한(접수 + 14일, 지나면 payment 가 `PAYMENT_018`)이 lease 안에 끝나면 409 `ORDER_038` 이고, 다시 열 때는 남은 자동 재시도
  (회당 최대 `max-backoff`)가 기한 안에 끝나도록 시작 횟수를 올린다 — 다시 연 건이 며칠씩 "자동 처리 중"에 묻히지 않는다.
  선점 커밋 뒤 트랜잭션 밖에서 고객 취소 · 재시도 스케줄러와 같은 환불 → 복원 경로를 돌린다. 같은 클레임 아이디 · 저장된 결제 · 금액으로 보내므로 원격은 멱등이다.
  **200 은 "다시 보냈다"는 뜻이지 성공이 아니다** — 결과가 또 미확인이면 `status=REQUESTED`(자동 처리 중)다. FE 는 응답의 `status` · `recovery.situation` 을 읽는다.
  한계: 확정 환불 미기록 503 `ORDER_036` 은 선점이 커밋됐어도 감사에 `success=false` 로 남는다. `recovery.version` 은 저장 횟수라 자동 시도 횟수를 간접적으로 드러낸다.
  원격 단계가 반영 없이 끊기면 미확정 한 번으로 세고 그 시점 상세 200 을 낸다(클레임은 lease 로 남아 스케줄러가 잇는다). 409 `ORDER_037` 이면 상세를 다시 조회한 뒤 판단한다.
  헤더 멱등 키는 쓰지 않는다 — 화면 버전 대조와 `@Version` 저장이 한 번만 선점되게 한다. 주문 상태가 맞지 않아 닫힌 접수(`ORDER_STATUS_MISMATCH`)는 다시 시도하지 않는다(재고가 늘 수 있다).
- **수동 환불 확정 (#17 A3, `refund-confirmation`)** — 대표가 결제사 관리자 화면 · 계좌 송금 등으로 **실제로 환불한 뒤에만** 누른다. 결제사에 환불을 다시 요청하지 않는다.
  **payment 기록이 먼저다 (#693)** — 서버는 자격(아래 "대상" · 주문 상태 · 정리 판정)을 잠금 없이 먼저 확인하고, 통과하면 본문 `channel`(`PG` 결제사 관리자 화면 ·
  `OFF_PG` 계좌 송금 등)로 payment 에 외부 확인 환불을 한 번 기록한다(결제사 잔액으로 확인, `payment-guide.md` §8 "외부 확인 환불 기록 명령"). payment 가 기록했거나
  (`RECORDED`) 결제사 환불이 이미 있었다고(`ALREADY_REFUNDED`) 답할 때만 order 를 확정한다 — 아니면 클레임 · 주문은 그대로이고 409 `ORDER_062`(메시지가 대기 중 · 다른 환불
  진행 중 · 환불 방법 불일치 · '환불 없음'으로 봉인 · 결제 기록 이상 · 대조 불가 중 할 일을 안내 — 기술 코드는 내지 않는다) 또는 503 `ORDER_063`(결제 기록 확인 불가 —
  시간 초과는 결제 쪽에는 기록됐을 수 있으니 같은 동작을 다시 하면 payment 가 같은 기록으로 답해 끝난다)다. 대기 중은 확정 버튼이 열린 직후(다시 시도 기한 기준 + 14일 − lease)
  에도 나온다 — payment 는 이 클레임의 결제 취소가 처음 만들어진 때(재시도 백오프로 접수보다 늦을 수 있다) + 14일 + 여유 뒤에야 기록하므로 남은 대기 시간은 건마다 다르고,
  안내 문구도 시간을 적지 않고 "대기 기간이 끝난 뒤 다시"라고만 한다. 응답 `refundConfirmation`(이 POST 응답에만 — 저장하지 않아 상세 조회는
  null)의 `channel` 이 결제 기록의 정본이라 이미 기록된 클레임이면 요청과 다를 수 있고, `ALREADY_REFUNDED` 는 `channel` null 로 확정한다 — 두 경우 모두 같은 환불이
  두 번 나갔을 수 있어(결제사 환불이 이미 있었는데 콘솔 · 송금으로 또 돌려줬거나, 앞서 다른 방법으로 기록된 환불을 이번에 또 했다) 서버가 이중 환불 의심 로그를 남기고 대표가
  결제사 관리자 화면 · 송금 내역으로 확인한다. 확정은 그다음 환불 실패(상태 `REFUND_FAILED`)를 환불 완료로 기록한 뒤, 주문이 취소 요청이면 같은 커밋에서 취소를 정리하고(모든 수량이 환불됐으면
  취소 완료, 일부 수량 취소(#684)면 결제 완료로 복귀) 주문 이력에 `ADMIN` · 사유를 남긴다(이미 취소 완료면 클레임만). 정리 판정이 불가능하면 409 `ORDER_041` 이다.
  payment 기록 뒤 확정이 잠금 · 버전에서 지면(동시 두 요청 중 진 쪽 포함) 409 `ORDER_037` 이고, 상세를 다시 읽어 같은 동작을 다시 하면 payment 가 같은 기록으로 답해 끝난다.
  그 뒤 트랜잭션 밖에서 다시 시도와 같은 재고 복원을 잇는다 — 응답 `status` 는 `COMPLETED`(복원 끝) ·
  `RESTORATION_FAILED`(복원 거절 → 아래 종결 또는 다시 시도) · `REFUNDED`(복원 미확인, 자동 처리 중) 중 하나다. 확정이 커밋되면 복원 결과와 무관하게 200 이다.
  재고 복원을 따라갈 스케줄러가 꺼져 있으면 503 `ORDER_040` 이다.
  **대조 불가 결제의 근거 (#879)** — 가상계좌 · 해외 통화 · 결제키 없는 결제를 결제사 밖으로 환불했으면 `refundedOn`(환불일 `YYYY-MM-DD`)과 `transferReference`(이체 확인번호)를
  함께 보낸다. 둘 다 생략(또는 null)하면 지금과 같고, 하나만 · 빈 문자열 · 형식 위반은 `channel` 과 무관하게 400 이다. **서버 플래그가 켜져 있고 `channel` 이 `OFF_PG` 일 때만** 쓰고, 결제사
  잔액으로 확인할 수 있는 결제면 무시한다. FE 는 결제가 대조 불가인지 미리 알 수 없다 — `ORDER_062` 의 메시지가 근거 입력을 안내하면 두 칸을 받는다. 환불일이 결제 승인일보다
  빠르거나 미래면 400 이 아니라 `ORDER_062` 다. 확인번호 형식은 `(?=.*[A-Za-z0-9])[A-Za-z0-9-]{1,50}`(영문 · 숫자 · 하이픈 1~50자, 하이픈만은 400)이다.
  응답 `pgReconciled` 는 true(결제사 잔액으로 대조) · false(근거로 기록) · null(모름, `ALREADY_REFUNDED` 포함)이다.
  - **확정 전 확인 문구 (FE 필수)** — 근거 두 칸을 받는 화면은 확정을 누르기 전에 둘을 보여 준다: ① "결제사 관리자 화면에서 이 취소가 처리되지 않았는지 먼저 확인해 주세요" — 근거로 하는
    확정은 결제사 잔액을 대조하지 않아, 이미 처리된 취소면 이중 환불을 서버가 막지 못한다(처리돼 있으면 확정하지 않고 시스템 관리자에게 문의한다). ② "계좌번호 · 고객 정보는 입력하지
    마세요" — 확인번호 · 사유 칸 모두다. 하이픈이 든 계좌번호는 형식 검증을 통과하고, 사유는 상세 `decisionHistory` 로 스태프에게도 보인다.
  - **이미 다른 근거로 기록된 접수(`ORDER_062`, 근거 불일치)** — 두 번째 송금의 신호다. 메시지("이번에 따로 송금했다면 이중 환불인지 먼저 확인")를 그대로 보여 주고 두 칸을 자동으로
    비우거나 다시 보내지 않는다. 대표가 확인한 뒤 처음 값으로, 또는 두 칸을 비우고 다시 확정하면 끝난다(근거는 고칠 수 없다). 다른 `ORDER_062` 와 코드가 같아 메시지로만 구분된다.
  **대상** — 결제사가 거절한 환불(`REFUND_REJECTED`)은 늘 대상이다(다시 시도는 닫혀 있다). 결과 미확인(`REFUND_UNCONFIRMED`)은 **다시 시도가 결제 취소 키 기한으로 닫힌 뒤**
  (다시 시도와 같은 기준 `now + lease ≥ 접수 + 14일`)에만 대상이다 — 기한 안이면 409 `ORDER_041` · `refundConfirmable=false` 이고 `retryable=true` 라 다시 시도가 PG 결과를
  확인한다. 두 버튼은 같은 순간에 하나만 열린다. FE 는 `ORDER_041` 이면 상세를 다시 읽어 `retryable` 이면 다시 시도를 안내한다.
- **복원 생략 종결 (#17 A3, `completion`)** — 재고 복원이 거절돼 멈춘(`RESTORATION_REJECTED`) 취소를, **재고 조정 화면에서 재고를 먼저 맞춘 뒤**
  복원 없이 `COMPLETED` 로 닫는다. 원격을 부르지 않고 주문은 바꾸지 않는다 — 주문 전 수량 취소인데 주문이 취소 완료가 아니면 409 `ORDER_041` 이다(일부 수량
  취소(#684)는 정리 뒤 주문이 결제 완료 · 출고로 넘어갈 수 있어 주문 상태를 보지 않는다). 복원 결과 미확인(`RESTORATION_UNCONFIRMED`)은
  실제로 복원됐을 수 있어 종결하지 않는다(409 `ORDER_041`, `completable=false` — 다시 시도로 확인한다). 주문 상태가 맞지 않아 닫힌 접수(`ORDER_STATUS_MISMATCH`)도
  종결 후보가 아니다(`completable=false`) — 주문이 취소 완료로 갈 경로가 없어 늘 409 였다. 수습 경로는 #695 다.
  재고를 맞추기 전에 product 쪽 복원 기록을 먼저 확인한다 — 특히 `PRODUCT_029`(같은 선점에 다른 복원 기록이 이미 있음)는 재고가 이미 돌아갔을 수 있어 그대로 조정하면 두 번 늘어난다.
- **버튼 표시 (#17 A3 · A4)** — `refundConfirmable` 은 확정 버튼, `completable` 은 종결 버튼, `cancellationRejectable` 은 취소 거절 버튼을 보일지다. 클레임만 본 판정이라
  주문 상태가 맞지 않으면 실행 때 409 `ORDER_041` 일 수 있다. 결제사 거절 환불 실패에서는 `refundConfirmable` 과 `cancellationRejectable` 이 함께 true 다 — 대표가
  결제 관리 화면을 보고 "환불됨 → 확정" 또는 "환불 없음 → 거절" 중 하나를 고른다.
  네 플래그(`retryable` · `refundConfirmable` · `completable` · `cancellationRejectable`)는 보는 사람 권한과 무관하다 — FE 는 역할(대표 = ADMIN · OWNER)로 확정 · 종결 ·
  취소 거절 버튼을 한 번 더 거른다.
  `lastDecision` 은 마지막 확정 · 종결 · 거절의 사유 · 시각이고 결정자 아이디 · 직전 실패 코드는 내지 않는다. 결정이 없으면 null 이다.
  상세 및 상세를 반환하는 처리 응답에 `decisionHistory` 배열을 추가한다(#694). 각 항목은 `kind`(`REFUND_CONFIRMATION`, `COMPLETION`,
  `CANCELLATION_REJECTION`, `RETURN_REJECTION`, `ORDER_SETTLEMENT`(#695 주문 정리)), `reason`, UTC `decidedAt`이며 먼저 저장된 결정부터 반환한다.
  `ORDER_READ` 범위는 기존 상세와 같다. 결정자 아이디와 원시 실패 코드는 내부 대사에만 쓴다.
  기록이 없으면 `[]`를 반환한다. 배포 전 결정은 `recovery.lastDecision`에서 기존과 같이 확인할 수 있다.
- **확정 · 종결의 멱등 · 경합 (#17 A3)** — 헤더 멱등 키는 쓰지 않는다. 같은 화면 버전으로 두 번 보내면(더블클릭 · 재전송) 첫 요청이 버전을 올리므로 두 번째는 409 `ORDER_037` 이다 —
  FE 는 상세를 다시 읽어 `status` · `lastDecision` 으로 이미 처리됐는지 본다. 스케줄러 · 늦은 환불 결과 · 다른 운영자와 겹치면 `@Version` 저장에서 이긴 한쪽만 커밋하고 진 쪽은 409
  `ORDER_037` 이다. 종결 실패 상태에는 자동 처리 lease 가 없어(다음 시각 없음) 다시 시도의 `ORDER_039` 검사는 하지 않는다.
  수동 확정의 두 번째 요청은 잠금 없는 자격 확인에서 409 `ORDER_037` 이라 payment 를 부르지 않는다. 동시에 온 두 요청이 모두 자격 확인을 지나면 payment 는 둘 다 같은
  기록(`RECORDED`, 기록 1건)으로 답하고 확정의 주문 잠금 · 버전에서 한쪽만 이긴다(진 쪽 `ORDER_037`, #693).
- **한계 (#17 A3 · #693)** — 수동 확정은 payment 원장에 외부 확인 환불(`EXTERNAL_PG_REFUNDED` · `OFF_PG_REFUNDED`)을 먼저 남긴 뒤 order 를 커밋한다 — 둘 사이에서 order 확정이
  지면 payment 에는 기록, order 는 `REFUND_FAILED` 로 남는다(같은 동작을 다시 하면 맞춰진다). 그 사이 다른 대표가 같은 취소를 거절했으면 다시 해도 맞춰지지 않아 결제 관리 화면과
  대조한다(`payment-guide.md` §8 "외부 확인 환불 기록 명령"의 대사). 503 `ORDER_063` 뒤 운영자가 다시 누르지 않아 남는 갈라짐은 지금 수동 대사로만 찾는다 — 주기 대사는
  후속 #910 이다. 감사 `CLAIM_REFUND_CONFIRM` 은 대상 `claim:{id}` 그대로이고 신고 · 원장 경로는 order 로그에만 남는다.
  같은 claimId 로 늦게 온 환불 성공은 이미 환불 이후 단계라 반영하지 않는다(복원 재진입 없음).
  감사(`CLAIM_REFUND_CONFIRM` · `CLAIM_COMPLETE`)에는 사유 원문을 넣지 않는다. 사유는 클레임의 마지막 결정 칸과 누적 이력(`claim_decision`, #694)에 남는다.
  수동 확정으로 주문 상태가 바뀌면 주문 이력에도 사유를 남긴다.
  사유는 클레임 상세를 볼 수 있는 `ORDER_READ`(STAFF 포함)에게 보이므로 고객 개인정보 · 계좌번호를 적지 않는다.
- **사유 검증 (#17 A3)** — 비었음은 도메인 `Claim.Decision`(`String#isBlank`)과 같은 기준이라 전각 공백(U+3000) · 줄 구분자(U+2028)처럼 유니코드 공백만인 사유도 400 `ORDER_170` 이다. `Character#isWhitespace` 가 공백으로 보지 않는 NBSP(U+00A0) · U+2007 · U+202F · 한글 채움 문자(U+3164 · U+115F)만인 사유는 지금 받는다 — 서버 · 도메인 · DB 기준이 같아 정합 문제는 없고, 결정 누적 이력(#694)에도 같은 입력 검증을 사용한다.
  이 본문만 다른 사유 입력보다 금지 문자를 넓혀 서식 문자(Cf, 예: U+200B) · 줄 · 문단 구분자(U+2028 · U+2029)를 섞으면 400 `ORDER_151` 이다.

- 필터는 모두 선택적이고 함께 지정하면 AND다. 지원 값은 `type=RETURN|CANCELLATION`,
  `status=REQUESTED|APPROVED|REFUNDED|COMPLETED|REJECTED|REFUND_FAILED|RESTORATION_FAILED`다 (#16 PR-2a · #17 B1, 도메인 `Claim.Type` · `Claim.Status` 와 같은 집합 ·
  같은 순서). 반품 승인 `APPROVED` · 거절 `REJECTED` 행은 반품 승인 · 거절 API(#17 B2c-2, #787 머지)부터 생기고, 결제 후 취소의 `REJECTED` 는 취소 거절(#17 A4)이
  만든다(metadata `name` 은 "승인" · "거절"). `APPROVED` 는 반품만이다. 결제 후 취소 클레임은 #16 PR-2a-2 부터 생긴다.
  모르는 값은 400 `ORDER_198`이다. 필터에 맞는 접수의 claimId 내림차순으로 정렬하며 임의 정렬 입력은 받지 않는다.
- `page`는 0부터, 기본 크기는 20이다. `page×size`는 2,147,483,647 이하여야 하고 초과 입력은 DB 조회 전에 400으로 거절한다. `totalElements`는 같은 조건의 실제 count이고 빈 페이지에서도 전체 건수를 보존한다. 목록은 헤더와 count만 조회하고 상세만 항목을 읽는다.
- ID는 문자열, type/status/reason은 `{code,name,description}` metadata다. `expectedRefund`는 `{amount,currency}` 또는 미산정 `null`이며 null을 0원으로 표시하지 않는다.
- UUID 멱등키·회원/배송 개인정보·워커 정보는 응답에 포함하지 않는다. 버전은 상세의 `recovery.version`(다시 시도 · 확정 · 종결 · 반품 결정 · 취소 거절의 화면 버전)으로만 낸다(주문 정리 미리보기의 `version` 도 같은 값이다). 조회(주문 정리 미리보기 포함)는 주문/접수 상태·이력·outbox를 변경하지 않고 외부 서비스를 호출하지 않는다.
- 성공한 조회 뒤 `admin.audit`에 `CLAIM_SEARCH` 또는 `CLAIM_VIEW`를 남긴다. 다시 시도 · 수동 환불 확정 · 복원 생략 종결 · 반품 승인 · 거절 · 결제 후 취소 거절 ·
  '환불 없음' 수동 확정 · 주문 정리 미리보기 · 실행은 성공 · 거절 모두 `CLAIM_RETRY` · `CLAIM_REFUND_CONFIRM` · `CLAIM_COMPLETE` · `CLAIM_RETURN_APPROVE` ·
  `CLAIM_RETURN_REJECT` · `CLAIM_CANCELLATION_REJECT` · `CLAIM_NO_REFUND_CONFIRM` · `CLAIM_ORDER_SETTLEMENT_VIEW` · `CLAIM_ORDER_SETTLE`(대상 `claim:{id}`, success true/false)로
  한 줄씩 남긴다. JWT 관리자 ID와 검증된 필터/대상만 기록하며 요청 원문·사유·항목·멱등키는 기록하지 않는다.
- 구현 범위 — 반품 승인 · 거절 API 는 #774 · #787(B2c), 승인된 반품의 다시 시도 · 확정 · 종결은 B2b, 결제 후 취소 거절은 #17 A4 PR-2, 주문 정리는 #695 PR-3(반품은 PR-4), '환불 없음' 수동 확정은 #795 PR-B 로 들어왔다. 승인 전(`REQUESTED`) ·
  거절된 반품은 다시 시도 · 확정 · 종결 대상이 아니다(409 `ORDER_038` · `ORDER_041`). 계약 리뷰어는 `seonghoho`다.

### 2-17. 고객 주문 내역 · 결제 전 취소 · 구매 확정 · 반품 접수 · 결제 후 일부 취소 (order-service, #16 · #684)

고객 전용(`hasRole('CUSTOMER')`, ADMIN 403). 회원은 토큰 주체이고 남의 주문은 없는 주문처럼 404 `ORDER_001` 이다.

| API | 응답 | 오류 |
|-----|------|------|
| `GET /api/v1/orders?page=0&size=20` | 200 `SliceResponse<{orderId, status, orderName, itemCount, totalAmount, cancelable, paymentDueAt, createdAt}>` — 최신순(주문 아이디 내림차순), 전체 건수 없음 | 400 `ORDER_144`(page) · `145`(size 1~100) |
| `GET /api/v1/orders/{orderId}` | 200 `{orderId, status, cancelable, partialCancelable, paymentDueAt, currency, items[], amounts, shipping, shippingAddress, createdAt}` — 주문 생성 응답과 같은 스냅숏 모양. `items[].orderItemId`(문자열, #609)는 반품 접수 · 일부 취소 본문에 그대로 쓴다. `partialCancelable` · `items[].canceledQuantity` 는 #684 PR-4b(아래 "고객 일부 취소") | 400 `ORDER_141` · 404 `ORDER_001` |
| `GET /api/v1/orders/{orderId}/claims` (#609) | 200 `[{claimId, type, status, expectedRefund, requestedAt, items:[{orderItemId, quantity, reason}]}]` — 이 주문의 반품 · 결제 후 취소 접수, 아이디 내림차순 전체(페이지 없음), 없으면 `[]` | 400 `ORDER_141` · 404 `ORDER_001`(없거나 남의 주문) |
| `POST /api/v1/orders/{orderId}/cancellation` `{reason}` | 200 현재 상세 — 결제 대기는 `CANCELED`. 결제 완료 · 상품 준비중(제작 중은 설정)은 환불이 확정되면 `CANCELED`, 미확정 · 거절이면 `CANCEL_REQUESTED`(#16 PR-2). 전체 취소는 남은 수량 전부다(#684 — 앞선 부분 취소가 있으면 남은 금액만 환불). 이미 취소 완료이거나, 전체 취소가 접수돼 취소 요청이면 바꾸지 않고 200 | 400 `ORDER_154`(사유 없음) · `100`(모르는 사유 · 깨진 JSON) · `141` · 404 `ORDER_001` · 409 `ORDER_020`(배송 중 이후 · 만료 · 제작 중 불허 · 부분 취소만 진행 중인 취소 요청 등), `ORDER_025`(동시 변경 뒤 다시 판정 불가 — 상세를 다시 조회한 뒤 필요하면 다시 요청), `ORDER_055`(운영자가 거절한 취소가 있는 주문의 재취소 — 고객센터 안내, #17 A4) · 500 `ORDER_033`(결제 완료 기록 없음) · `ORDER_034`(정산된 취소 환불 합 + 이번 환불액 ≠ 승인 금액, 또는 취소 클레임 데이터 이상) · 503 `ORDER_035`(결제 후 취소가 닫혀 있음 — 재시도 스케줄러 꺼짐, 고객센터 안내) · `ORDER_036`(확정 환불의 주문 DB 반영 미확인, 현재 상태 확인) |
| `PATCH /api/v1/orders/{orderId}/purchase-confirmation` | 200 구매 확정된 상세. 이미 확정됐으면 바꾸지 않고 200 | 400 `ORDER_141` · 404 `ORDER_001` · 409 `ORDER_020`(배송 완료 전 · 반품 등), `ORDER_025`(다른 전이가 먼저 커밋) |

- **취소 범위** — 결제 전(결제 대기 → 취소 완료)은 환불이 없고 잡아 둔 재고는 `order-canceled` 이벤트로 풀린다(`order-flow-guide.md` §1-1 · §3-5).
  결제 뒤(#16 PR-2)는 같은 API 로 전체 취소를 접수하고 전액 환불(배송비 포함) → 재고 복원을 자동으로 잇는다(어드민 승인 없음, `order-flow-guide.md` §5).
  응답은 요청 끝 시점의 상세라 `CANCEL_REQUESTED` 일 수 있다 — 화면은 "취소 처리 중"으로 보이고 다시 조회해 `CANCELED` 를 확인한다. 같은 요청을 다시 보내도 환불을
  다시 부르지 않는다. 결제 후 일부 상품 · 수량 취소는 아래 "고객 일부 취소"(#684)다. 반품 승인 · 환불은 운영자가 어드민 클레임 절(§2-16, #17 B2c)로 한다. 고객 부분 반품 접수는 아래 계약으로 제공한다. 구매 확정은 배송 완료 주문에서 가능하다.
- **거절된 취소 (#17 A4)** — 결제사가 환불을 거절한 결제 후 취소를 대표가 무환불 확인 뒤 거절하면 주문은 취소 요청 전 상태(결제 완료 · 제작 중 · 상품 준비중)로
  돌아가고 클레임 목록(`GET .../claims`)의 그 취소는 `status` "거절"(`REJECTED`)이다 — 거절 사유는 내지 않고 알림도 없다. 같은 주문을 다시 취소하면 409 `ORDER_055` 다
  (주문 상태 판정 뒤, 결제 후 취소 게이트 503 `ORDER_035` 보다 먼저). 그 주문의 상세 · 내역 `cancelable` 은 false 다(#17 PR-3) — 취소 버튼을 숨기고, 낡은 화면에서
  055 를 받으면 고객센터 안내를 보여 준다.
- **확정 환불 미기록(#17 A2a)** — `ORDER_036` 503은 취소 접수 롤백이나 환불 실패가 아니다. FE는 실패로 단정하거나 새 취소를 만들지 말고 현재 주문 상태를 확인한다.
  같은 요청 재전송은 원 claim의 현재 상세를 조회하며 환불을 재실행하지 않는다. 실제 환불 동기화 완료를 보장하는 응답은 아니다.
  기존 `ORDER_035` 게이트 기본값과 그 밖의 Runtime 처리 계약은 유지한다. 어드민 다시 시도 API(A2b)는 위 "어드민 클레임" 절이며 오류 계약 변경 리뷰어는 `seonghoho`다.
- **`cancelable`** — 지금 취소 버튼을 보여 줄지다. 결제 대기면 true. 결제 완료 · 상품 준비중은 결제 후 취소가 열려 있을 때(`order.cancellation.retry.enabled=true`)만 true,
  제작 중은 거기에 `order.cancellation.allow-while-making`(기본 false)까지 켜져야 true 다. 취소 요청 · 취소 완료 · 배송 중 이후 · 만료는 false. 운영자가 거절한
  결제 후 취소가 있는 주문도 false 다(#17 A4 PR-3 — 재취소 409 `ORDER_055` 와 같은 판정, 상세 · 내역 모두). 상태 판정의 정본은
  `OrderStatus#isCancelableByCustomer(allowWhileMaking, paidCancellationOpen)` 이고 결제 후 취소 접수(503 `ORDER_035`)와 같은 게이트를 쓴다. 결제 뒤 true 는 #16 PR-2 에서
  넓어진 뜻이다(FE 확인 필요 — `CANCEL_REQUESTED` 를 "취소 처리 중"으로 보여 준다).
- **사유** — `CHANGE_OF_MIND`(단순 변심) · `ORDER_MISTAKE`(주문 내용 잘못 선택) · `PAYMENT_ISSUE`(결제 문제) · `OTHER`(기타). 자유 입력은 받지 않는다 —
  사유 코드가 주문 이력과 재고 해제 이벤트에 그대로 실린다.
- **동시성** — 취소와 결제 완료 · 만료가 겹치면 `@Version` 비교로 하나만 성공한다. 진 쪽이 같은 취소(더블 클릭)면 200, 결제 완료 · 만료면 409 `ORDER_020` 이다.
  결제창을 연 채, 또는 결제가 `UNKNOWN` · `IN_PROGRESS` 로 남은 채 취소하면 PG 승인이 취소된 주문에 대해 끝날 수 있다 — 결제 → 주문 반영(#308)이 전액 취소한다
  (`order-flow-guide.md` §1-1). 지금 주문 응답에는 결제 상태가 없어 화면이 이를 가릴 수 없다 — 결제 요약이 생기면(#308) 결제 진행 중에는 취소 버튼을 막는다.
- **상한** — 결제 전 취소는 회원별 활성 주문 시도 수(#231, `ORDER_022`)를 돌려주지 않는다(30분 창이 지나야 풀린다). 상품별 수량 상한(#426)은 바로 풀린다.
- **목록** — `idx_orders_member_id_id` 를 거꾸로 읽는다(Snowflake 아이디가 시각 순). 주문 이름 · 항목 수는 그 조각 주문의 항목만 한 번에 읽는다. 결제 · 배송 요약은 #14 · #308 · #18 뒤에 더한다.
- **레이트 리밋** — 취소도 주문 생성과 같은 게이트웨이 `ORDER_WRITE` 버킷(`/api/v1/orders/**` 쓰기)이다. 목록은 페이지 번호(OFFSET)라 회원 주문이 많아지면 커서(마지막 주문 아이디)로 바꾼다.

#### 고객 일부 취소 (결제 후 · 출고 전, #684 PR-4b)

결제 완료(`PAID`) 주문의 일부 상품 · 수량을 고객이 취소하고 그만큼 환불받는다. 판정 순서 · 산식 · 동시성의 정본은 `order-flow-guide.md` §1-4 "접수" · "미리보기"다.
운영 플래그 `order.cancellation.partial-enabled`(기본 꺼짐)와 결제 후 취소 게이트(`order.cancellation.retry.enabled`)가 모두 켜져야 열린다 — 닫혀 있으면 미리보기 · 접수는
503 `ORDER_035`, 상세 `partialCancelable` 은 false 다(켜는 순서는 `deploy-guide.md` "결제 후 부분 취소 켜기"). 경로 · 인증은 전체 취소(`POST .../cancellation`)와 같은 주문 하위 ·
`hasRole('CUSTOMER')` 이다.

| API | 응답 |
|-----|------|
| `POST /api/v1/orders/{orderId}/partial-cancellations/quotes` `{items:[{orderItemId, quantity}]}` | 200 `{orderId, items:[{orderItemId, quantity}], refund}` — 계산만 한다(쓰기 · 잠금 · 이력 없음). 접수와 같은 판정(결제수단 확인 포함) · 같은 산식. 키 헤더는 받지 않는다 |
| `POST /api/v1/orders/{orderId}/partial-cancellations` + `Idempotency-Key` `{reason, items:[{orderItemId, quantity}], expectedRefundAmount?:{amount, currency}}` | 201 새 접수 · 200 같은 키 · 같은 본문 재생 — `{claimId, orderId, orderStatus, status, items:[{orderItemId, quantity, reason}], refund, requestedAt}` |

- **`refund`** — `{itemsAmount, shippingFeeRefund, shippingFeeRecharge, refundAmount}`(모두 `{amount, currency}`, 주문 통화 최소 단위).
  `refundAmount = itemsAmount + shippingFeeRefund − shippingFeeRecharge` 이고 0 보다 크다. 남은 상품 금액이 무료배송 기준 아래로 내려가면 기본 배송비(해외는 + 무게 요금)를 다시 받아(`shippingFeeRecharge`) 그만큼 덜 돌려주고,
  마지막 남은 상품까지 취소하면 처음 낸 배송비를 돌려준다(`shippingFeeRefund`). 둘은 동시에 0 보다 크지 않다.
- **미리보기 금액 = 접수 대조값** — 미리보기의 `refund.refundAmount` 를 접수 `expectedRefundAmount` 로 그대로 보낸다. 두 API 는 같은 Processor 판정 · 산식 메서드를 불러
  같은 시점 · 같은 항목이면 같은 값이다(`OrderPartialCancellationEngineTest` 가 Presenter 응답까지 대조한다). 그 사이 다른 취소가 정산돼 값 · 통화가 달라지면 접수는 409
  `ORDER_051` 이고 화면은 미리보기를 다시 받는다. `expectedRefundAmount` 는 선택이고 없으면 대조하지 않는다. 접수 응답의 `refund` 는 접수 때 값이다(뒤의 정산으로 바뀌지 않는다).
- **`orderStatus` · `status`** — `orderStatus` 는 응답 시점 주문 상태다. 환불이 확정돼 정리되면 `PAID`(남은 수량은 그대로 준비 · 출고) 또는 마지막 수량까지 취소해 `CANCELED`,
  환불 미확정 · 실패면 `CANCEL_REQUESTED`("취소 처리 중" — 그동안 주문 전체 출고가 보류되고 재시도 스케줄러 · 운영자가 잇는다). `status` 는 클레임 상태 metadata 로
  `GET .../claims` 와 같은 뜻이다(`REFUND_FAILED` · `RESTORATION_FAILED` 는 "처리 중" 계열로 보인다).
- **헤더 · 멱등** — `Idempotency-Key` 는 반품 접수와 같다: 완전한 UUID 36자(대소문자 무관, 같은 UUID 로 정규화), 누락 400 `ORDER_199`, 형식 400 `ORDER_198`, 키 범위 (주문, 키).
  같은 키 · 같은 본문(항목 · 수량 — 순서 무관, 사유, 보냈다면 예상 환불액 · 통화)은 다시 처리하지 않고 그 접수를 지금 상태로 200 이다 — 그 뒤 주문 상태가 바뀌거나 운영 게이트가
  닫혀도 재생된다. 같은 키 다른 본문(같은 키의 반품 포함)과 이 주문의 전체 취소 예약 키는 409 `ORDER_049`(새 키). 5xx · 응답 유실 · 409 `ORDER_025` 뒤에는 같은 키 · 같은
  본문으로 다시 보내고, 그 밖의 4xx 뒤에는 새 키를 쓴다. 같은 키 재시도가 판정 · 결제수단 확인에서 `ORDER_020` · `055` · `056` 을 받으면 서버가 같은 키 접수를 한 번 더 찾아
  있으면 200 재생으로 답한다(결제 검토 LOW-1 — 처음 요청이 그 사이 접수 · 환불을 마쳐 주문 · 결제 상태가 바뀐 경우).
- **본문 검증 (400)** — 사유 없음 `ORDER_154` · 모르는 사유 · 모르는 통화 · 깨진 JSON `ORDER_100`, items 없음 `101` · 50개 초과 `102` · null 항목 `103`, orderItemId 없음 `163` ·
  양수 아님 `164`, quantity 없음 `106` · 1~99 밖 `107`, expectedRefundAmount 의 amount 없음 · 1 미만 · currency 없음 `174`(#684 신설), 주문 아이디 `141`. 항목 코드는 반품 접수와
  같다. 항목 오류의 `fieldErrors[].field` 는 `items[i].quantity` 같은 본문 경로이고 헤더 오류와 함께 오면 `requestKey` 도 함께 온다. 미리보기도 항목 검증이 같다.

| 코드 | 상태 | 뜻 · 화면 처리 | 미리보기 | 접수 |
|------|------|----------------|:-:|:-:|
| `ORDER_001` | 404 | 없거나 남의 주문 | ○ | ○ |
| `ORDER_047` | 400 | 항목이 주문에 없음 · 중복 · 1 미만(본문 검증 뒤 주문을 읽고 판정) | ○ | ○ |
| `ORDER_048` | 409 | 이미 취소에 잡힌 수량(처리 중 포함, 거절 제외) + 이번 수량 > 주문 수량 — 상세를 다시 읽어 `quantity − canceledQuantity` 안에서 고른다 | ○ | ○ |
| `ORDER_049` | 409 | 같은 키 다른 본문 · 전체 취소 예약 키 — 새 키 | — | ○ |
| `ORDER_050` | 409 | 돌려줄 금액이 0 이하(다시 받는 배송비 ≥ 취소 금액, 사용자 결정 Q2) — 함께 취소할 상품을 더 고르거나 전체 취소 | ○ | ○ |
| `ORDER_051` | 409 | 예상 환불액 · 통화가 지금 계산과 다르다 — 미리보기를 다시 받는다 | — | ○ |
| `ORDER_056` | 409 | 결제수단이 일부 취소를 받지 않음(모름 포함, fail-closed) · 결제가 승인 · 부분 취소 상태가 아님 — "이 결제수단은 일부 취소가 안 됩니다" 안내 · 전체 취소 · 고객센터 | ○ | ○ |
| `ORDER_020` | 409 | 결제 완료가 아님 — 상품 준비중 · 제작 중은 전체 취소만, 처리 중인 다른 취소가 있으면 취소 요청 상태 | ○ | ○ |
| `ORDER_025` | 409 | 동시 변경(접수의 주문 잠금에서 짐 · 결제 기록이 판정 뒤 달라짐) — 상세를 다시 읽고 같은 키로 다시 | ○ | ○ |
| `ORDER_055` | 409 | 운영자가 거절한 결제 후 취소가 있는 주문 — 고객센터 안내(상세 `cancelable` · `partialCancelable` false) **[열린 결정 ①]** | ○ | ○ |
| `ORDER_033` | 500 | 결제 완료 기록 없음 · payment 에 결제가 없거나 다른 주문 · 회원의 결제(데이터 이상) **[열린 결정 ③]** | ○ | ○ |
| `ORDER_034` | 500 | 취소 수량 · 산식 데이터 이상 | ○ | ○ |
| `ORDER_035` | 503 | 일부 취소가 닫혀 있음(플래그 · 재시도 게이트) 또는 payment 결제 조회 실패(다시 시도) **[열린 결정 ② — 조회 실패]** | ○ | ○ |
| `ORDER_036` | 503 | 환불은 성공했는데 주문 반영을 확인하지 못했다 — 실패가 아니다. 상세를 다시 확인한다 | — | ○ |

- **열린 결정 (사용자 대기 — 지금 설계 유지)** — ① 거절된 전체 취소가 있는 주문의 일부 취소 409 `ORDER_055` ② payment 결제 조회 실패를 일부 취소 닫힘과 같은 503 `ORDER_035` 로
  답함 ③ 결제 없음 · 다른 주문 · 회원의 결제 500 `ORDER_033`. 바꿀 때 고칠 곳: 판정 `OrderPartialCancellationProcessor#requireAcceptable`(①) ·
  `#requirePartiallyCancelablePayment`(② · ③), 같은 키 재확인 대상 `OrderPartialCancellationWebFacade` 의 `REPLAY_ON_REJECTION`(①), 컨트롤러 Swagger 설명, 이 표,
  `order-flow-guide.md` §1-4 "접수". ④(결제 검토 LOW) 운영자가 거절한 **부분** 취소는 다음 부분 취소를 막지 않는다 — 고객이 다시 접수하면 출고 보류 → 거절이
  되풀이될 수 있다(돈 · 기록은 맞다). 막으려면 같은 `#requireAcceptable` 과 상세 `partialCancelable` 판정에 "거절된 부분 취소 있음"을 더한다.
- **주문 상세 칸** — `partialCancelable` 은 일부 취소 버튼을 보여 줄지다: 일부 취소 열림(플래그 + 게이트) AND 결제 완료 AND 거절된 결제 후 취소 없음(`cancelable` 의 055 판정과 같다).
  **결제수단 · 결제 상태는 보지 않는다** — 상세(취소 · 구매 확정 응답 포함)마다 payment 를 부르지 않으려고다(원격 비용 · payment 장애가 상세로 번지지 않게,
  `OrderHistoryProcessor#detail`). 그래서 true 여도 미리보기가 409 `ORDER_056` 일 수 있다 — 화면은 미리보기를 먼저 부르고 056 이면 안내와 전체 취소를 보여 준다. 목록
  (`GET /api/v1/orders`)에는 없다. `items[].canceledQuantity` 는 결제 뒤 취소한 수량(처리 중 · 환불 실패 취소 포함, 거절 제외, 없으면 0)이고 주문 상세 · 취소 · 구매 확정 응답만
  채운다 — 주문 생성 · 주문서 미리보기 응답의 같은 칸은 null 이다. 남은 수량은 `quantity − canceledQuantity` 다. 결제 전 취소(`CANCELED`, 클레임 없음)는 0 이라
  FE 는 주문 상태로 먼저 가른다.
- **금액 칸은 원주문 기준** — `items[].quantity` · `lineAmount` · `amounts` 는 주문 시점 값 그대로다. **FE 는 이 값으로 남은 금액 · 환불액을 계산하지 않는다**(배송비 재부과 ·
  환불이 있어 단가 × 남은 수량과 다르다). 환불액은 미리보기 · 접수 응답의 `refund` 와 클레임 목록의 `expectedRefund` 다. 어드민 상세도 같다(§2-16 "취소된 수량").
- **화면 흐름(권장)** — 상세 `partialCancelable` → 항목 · 수량 고르기(상한 `quantity − canceledQuantity`) → "환불 금액 확인"에서 미리보기 → 확인 → 접수. 키(UUID)는 확인 단계에 들어갈 때 한 번 만들고 더블클릭 · 타임아웃 · 재전송에는
  같은 키를 쓴다 — 클릭마다 새로 만들면 앞 요청이 이미 정산된 뒤 같은 금액의 두 번째 접수가 통과해 의도보다 많이 취소될 수 있다. `expectedRefundAmount` 는 늘 보낸다
  (+ `expectedRefundAmount`) → 201/200 뒤 상세 · 클레임 목록을 다시 읽는다. 미리보기도 쓰기 메서드라 게이트웨이 `ORDER_WRITE` 버킷(`/api/v1/orders/**` 쓰기, 분당 12)을 쓴다 —
  수량을 바꿀 때마다 부르지 말고 확인 단계에서 한 번 부른다(주문서 미리보기의 `ORDER_QUOTE` 버킷과 다르다).
- **처리 중 갇힘** — 환불은 나갔는데 주문을 정리할 수 없는 데이터 이상(클레임 `RESTORATION_FAILED(ORDER_STATUS_UNEXPECTED)`)이면 주문이 `CANCEL_REQUESTED` 에 남아 출고가
  보류된다. 경보(`order-flow-guide.md` §1-4 "정리 불가 경보") 뒤 수습은 [#695](https://github.com/8llow8llowMe/commerce-foundry/issues/695) 다(자동 수습 없음). 고객 화면은
  "취소 처리 중"으로 보인다.
- FE 계약 리뷰어는 `seonghoho` 다.

#### 고객 부분 반품 접수

`POST /api/v1/orders/{orderId}/returns` — CUSTOMER 본인 주문만, 새 접수 201·같은 요청 재생 200. 접수는 승인·환불 보장이 아니다.
필수 `Idempotency-Key`는 완전한 UUID 36자(대소문자 정규화), 본문은 `{items:[{orderItemId,quantity,reason}]}`다.
항목 1~50개·수량 1~99, 사유는 `CHANGE_OF_MIND|DEFECTIVE|WRONG_ITEM`이며 자유 텍스트·금액·통화·회원 ID를 받지 않는다.
클레임 사유 enum 에는 결제 후 취소 사유(`ORDER_MISTAKE|PAYMENT_ISSUE|OTHER`, #16)도 있지만 반품 접수는 받지 않는다 — 400 `ORDER_168`,
`fieldErrors[].field`는 `items[i].returnReason`(항목 제약 이름)이다. enum 에 없는 문자열은 이전과 같은 본문 해석 오류(400)다.
같은 주문의 결제 후 취소 클레임과 같은 키(취소의 결정적 키)를 보내면 반품 재생이 아니라 409 `ORDER_031`이다.
일반 §6의 `(memberId,key)`와 다른 **주문 하위 반품의 예외**로 키 범위는 `(orderId,key)`다. 다른 주문에서 같은 UUID를 사용할 수 있다.
소유 확인 뒤 항목 ID 순으로 정렬한 수량·사유가 같으면 기존 접수를 반환한다. 같은 키의 본문 변경은 409 `ORDER_031`이다.

새 요청은 `DELIVERED|RETURN_REQUESTED`만 허용한다. 첫 접수는 주문을 `RETURN_REQUESTED`로 바꾸고 추가 부분 접수는 같은 상태 이력을 반복하지 않는다.
이미 취소에 잡힌 수량(거절 밖 결제 후 취소, #684 PR-3)과 반품에 잡힌 수량(거절 `REJECTED` 만 뺀 모든 반품 상태, #17 B1), 이번 수량의 합이 주문 스냅숏 수량을 넘으면
409 `ORDER_030`(메시지 "이미 취소했거나 반품을 접수한 수량을 포함하면 …", #684 PR-4b 에서 취소를 넣어 고쳤다), 외부/중복 항목은 400 `ORDER_029`이다.
그 밖의 상태는 409 `ORDER_020`, 잠금·버전 경합은 409 `ORDER_025`, 저장 실패는 500 `ORDER_021`, 헤더 형식/누락은 400 `ORDER_198/199`다.
경합·응답 유실 뒤에는 같은 키와 본문으로 재시도한다. 없는 주문·타인 주문은 404 `ORDER_001`이다.

응답은 `{claimId,orderId,status,items:[{orderItemId,quantity,reason}],expectedRefund,requestedAt}`다. ID는 문자열, status/reason은 metadata다.
`expectedRefund=null`은 미산정이며 0원이 아니다. 접수 시각은 같은 키 재생에서도 동일하다. 환불·배송비 계산·재고 복원은 호출하지 않는다.
구매 확정과 반품은 상태·버전 검사로 한쪽만 성공한다. 기간 제한·맞춤 제작 반품 금지 정책은 신설하지 않는다.
상세 상태·원자성·후속 경계는 [order-return-request-guide.md](order-return-request-guide.md), 흐름은 `order-flow-guide.md` §5를 따른다. FE 리뷰어는 `seonghoho`다.

**반품 본문 만들기 · 접수 확인 (#609)** — `orderItemId` 는 고객 주문 상세(와 주문 생성 응답)의 `items[].orderItemId` 다. 주문이 없는 미리보기
(`POST /api/v1/orders/quotes`)의 같은 칸은 null 이다. 항목별 반품 가능 수량은 응답에 두지 않는다 — FE 는 `quantity` 를 상한으로 쓰고,
이미 접수한 수량을 넘으면 서버가 409 `ORDER_030` 으로 거절한다. 접수한 반품 · 결제 후 취소는 `GET /api/v1/orders/{orderId}/claims` 로 상태와 함께 본다.
이 조회는 결제 아이디 · 실패 코드 · 멱등 키 · 버전을 내지 않는다. `status` 의 `REFUND_FAILED` · `RESTORATION_FAILED` 는 운영자 처리 대기이며 FE 는
"처리 중" 계열로 보여 준다(원인 문구는 어드민 몫). 소유 확인과 클레임 읽기는 한 읽기 트랜잭션이고 항목은 IN 한 번으로 읽는다(쿼리 3번).

### 2-18. 출고 · 배송 완료 반영 internal (order-service, #18 PR-A)

서비스 간 전용(`@Hidden`). 허용 호출자는 `SERVICE_delivery-service` 하나다 — 서비스 토큰 없음 · 사용자 토큰 · `aud` 불일치는 401 `SECURITY_007`, 다른 서비스는 403 `SECURITY_005`
(`security-guide.md` §9-4). 흐름 · 실패 처리의 정본은 `order-flow-guide.md` §4 다.

| API | 응답 | 오류 |
|-----|------|------|
| `POST /internal/v1/orders/{orderId}/shipment` `{deliveryId, shippedAt}` | 200 `{orderId, memberId, status, countryCode}` — 상품 준비중 → 배송 중. 이미 출고된 뒤면 바꾸지 않고 200 | 400 `ORDER_141` · `198`(경로) · `155`(deliveryId 없음) · `156`(숫자 문자열 · long 범위 아님) · `157`(shippedAt 없음) · `100`(시각 형식 · 깨진 JSON) · `159`(shippedAt 범위) · 404 `ORDER_001` · 409 `ORDER_020` · `025` |
| `POST /internal/v1/orders/{orderId}/delivery-completion` `{deliveryId, deliveredAt}` | 200 같은 모양 — 배송 중 → 배송 완료. 이미 배송 완료된 뒤면 바꾸지 않고 200 | 400 `ORDER_141` · `198` · `155` · `156` · `158`(deliveredAt 없음) · `100` · `160`(deliveredAt 범위) · `161`(출고 시각보다 앞섬) · 404 `ORDER_001` · 409 `ORDER_020` · `025` |

- **요청** — `deliveryId` 는 delivery-service 송장 아이디(숫자 문자열)로 order 는 추적 로그에만 남기고 저장하지 않는다. `shippedAt` · `deliveredAt` 은 UTC ISO-8601 이고
  주문의 `shipped_at` · `delivered_at` 으로 마이크로초까지 남는다. `delivered_at` 은 자동 구매 확정 기간의 시작이다.
- **응답** — 아이디는 문자열, `status` 는 반영 뒤 `OrderStatus` 제어 코드(멱등이면 지금 상태 그대로 — 구매 확정 · 반품일 수 있다), `countryCode` 는 주문 배송지 스냅숏 국가다.
  delivery 는 `memberId` · `countryCode` 를 송장에 스냅숏해 고객 배송 조회의 소유 판정 · 국내/해외 구분에 쓴다. 200 이면 `status` 와 상관없이 반영 완료로 본다 — `status` 는 정보다.
- **오류** — 없는 주문 404 `ORDER_001`. 출고 · 완료할 수 없는 상태(출고 전 · 취소 요청 · 취소 · 상품 준비중의 배송 완료 등)는 409 `ORDER_020` 이고 메시지에 현재 상태 이름이 있다.
  **출고는 상품 준비중이어도 출고 보류 취소(열린 취소 · 정리 불가로 닫힌 취소)가 있으면 409 `ORDER_020` 이고 상태 이름 자리가 "환불 확인 필요"다**(#695 PR-1,
  `order-flow-guide.md` §1-1) — 실제로 바꿀 때만 보므로 이미 출고된 뒤의 재요청 200 은 그대로다. delivery 는 기존 020 번역(`DELIVERY_015`, 대기 송장 삭제)으로 받아
  "환불 확인 필요 상태라 출고할 수 없습니다." 를 보인다(delivery 코드 변경 없음). 배송 완료 반영은 보류를 보지 않는다. 읽은 뒤 고객 취소 · 어드민 처리가 먼저 커밋했으면 409 `ORDER_025` 다 — 같은 요청을 다시 보내면 지금 상태로 판정받는다. 409 는 `code` 로 나눈다. 회원 소유는 보지 않는다(운영 흐름의 호출이다).
- **시각 검증** — 주문을 실제로 바꿀 때만 지금 기준 30일 전 ~ 5분 뒤 밖이면 400 `ORDER_159`(shippedAt) · `160`(deliveredAt), 배송 완료 시각이 주문의 출고 시각보다
  앞서면 400 `ORDER_161` 이다(같은 시각은 받는다). `fieldErrors[0].field` 는 그 칸 이름이다. 판정 순서는 404 → 이미 반영(200, 시각을 보지 않는다) → 409 `ORDER_020`
  → `159` · `160` → `161` → 409 `ORDER_025` 다 — 이미 반영된 주문의 재시도가 시간이 흘러 깨지지 않게. 상한의 이유는 `order-flow-guide.md` §4.
- **이력** — 바뀌었을 때만 `SERVICE`(아이디 없음) 이력을 남긴다. 사유는 `SHIPMENT_REGISTERED` · `DELIVERY_COMPLETED` 다. 어드민 상세의 `changedBy` 는 "연동 처리" 다.

### 2-19. 어드민 송장 등록 · 출고 (delivery-service, #18 PR-B1)

`AdminAuthority.FULFILLMENT_MANAGE`(ADMIN · OWNER · MANAGER — STAFF 는 403, `security-guide.md` §3-1). 흐름 · 실패 처리의 정본은 `order-flow-guide.md` §4 다. 감사는 `SHIPMENT_REGISTER`(대상 `order:<id>`, 주문마다 한 줄 — `security-guide.md` §11-4).

| API | 응답 | 오류 |
|-----|------|------|
| `POST /api/v1/admin/deliveries` `{items: [{orderId, carrier, trackingNumber}]}` | 200 `{registeredCount, alreadyRegisteredCount, failedCount, results[{orderId, deliveryId, result, errorCode, message}]}` — 요청 순서, 일부가 실패해도 200 | 400 `DELIVERY_140`(items 1~20) · `141`(null 원소) · `142`(orderId 숫자 문자열 · long 범위) · `143`(같은 주문 중복) · `144`(carrier 없음) · `145`(송장 번호 영문 · 숫자 · 하이픈 1~50자) · `100`(모르는 택배사 · 깨진 JSON) |

- **단건도 같은 API** — 1건짜리 목록으로 보낸다. 주문마다 따로 등록하고 order-service 에 출고를 반영한다(`POST /internal/v1/orders/{orderId}/shipment`, §2-18).
  한 건의 실패가 다른 건을 막거나 되돌리지 않는다.
- **택배사(`carrier`)** — `CJ_LOGISTICS` · `KOREA_POST` · `LOTTE` · `HANJIN` · `LOGEN` · `EMS` · `DHL` · `FEDEX` · `UPS` · `OTHER`(목록에 없는 택배사). 송장 번호는 대소문자까지 그대로 저장한다.
- **`result`** — `REGISTERED`(등록 · 출고 반영) · `ALREADY_REGISTERED`(같은 택배사 · 송장 번호로 이미 출고됨 — 아무것도 바꾸지 않음) · `FAILED`. `deliveryId` 는 송장 아이디(문자열)이고
  실패여도 송장이 주문 반영 전으로 남은 건(다시 보낼 건)에는 있다. 행을 만들지 못했거나 지운 실패는 null 이다.
- **건별 실패 코드(`errorCode`)**

  | 코드 | 뜻 | 송장 | 다시 보내면 |
  |------|-----|------|-------------|
  | `DELIVERY_014` | 없는 주문 (order 404 `ORDER_001`) | 지움 | 같은 결과 |
  | `DELIVERY_015` | 출고할 수 없는 주문 상태 (order 409 `ORDER_020`) — "`<상태 이름>` 상태라 출고할 수 없습니다." (이름을 못 읽으면 "현재 주문 상태라 …"). 출고 보류 취소가 있는 주문(#695 PR-1)은 "환불 확인 필요 상태라 출고할 수 없습니다." | 지움 | 주문 상태가 바뀌면 등록된다. 환불 확인 필요는 클레임 수습(#695) 뒤에 등록된다 |
  | `DELIVERY_016` | 출고 시각이 order 범위 밖 (order 400 `ORDER_159` · `160` · `161`) — 서비스 간 시계 차이, 또는 반영 전 송장을 30일 지나 재시도 | 지움 | 시계 차이면 고친 뒤, 30일 지난 재시도면 새 송장으로 등록된다 |
  | `DELIVERY_017` | 그 사이 주문이 바뀜 (order 409 `ORDER_025`) | 남김 | 지금 주문 상태로 판정받는다 |
  | `DELIVERY_018` | 주문 서비스 응답 없음 · 결과 모름 (타임아웃 · 5xx · 서킷 · 모르는 응답) | 남김 | order 멱등으로 수렴한다 |
  | `DELIVERY_019` | 다른 송장으로 이미 출고된 주문 (동시에 겹친 다른 요청의 송장으로 반영된 경우 포함 — 주문은 출고됐고 이번 송장 번호는 남지 않았다) | 그대로 | 같은 결과 — 출고된 송장은 바꾸지 않는다 |
  | `DELIVERY_020` | 같은 주문의 송장이 동시에 등록됨(유일 키 · 버전 충돌) | 그대로 | 남은 송장 기준으로 판정받는다 |
  | `DELIVERY_021` | 저장 실패(DB 장애 등, 원인 미노출) | 그대로 | 다시 시도 |
  | `DELIVERY_022` | 요청 처리 마감(8초)을 넘겨 이 건은 시작하지 않음 — "시간 안에 처리하지 못했습니다. 다시 보내 주세요." | 만들지 않음(order 도 부르지 않음) | 처음 등록으로 처리된다 |

- **재시도** — 주문 반영 전(`order_synced=false`)으로 남은 송장은 같은 주문을 다시 보내면 **이번 요청의 택배사 · 송장 번호로 바뀌어** 같은 송장 아이디로 다시 반영된다. 자동 재전송은 없다.
  **출고 시각은 처음 값 그대로 보낸다** — order 가 처음 요청을 이미 커밋했다면 그 값이 정본이다. 반영 전 송장은 어드민 목록 `?synced=false` 로 찾는다(아래 PR-B2).
- **시간 · 상한** — 게이트웨이 `response-timeout` 이 10초다(`cloud/api-gateway` `application.yml`) — 넘기면 운영자는 504 만 받고 처리한 건의 결과를 잃는다. 그래서 한 요청은 **1~20건**이고,
  delivery 는 요청 시작 + **8초**(서버 `Clock`)가 지나면 남은 건을 시작하지 않고 `DELIVERY_022` 로 낸다(송장 행을 만들지 않는다). 마감은 건을 시작하기 전에만 본다 —
  진행 중인 건은 끝까지 간다. 건마다 order-service 를 한 번씩 부른다(connect 2초 · read timeout 3초). order 장애면 서킷이 열려 남은 건은 바로 `DELIVERY_018` 이다.
  화면은 응답을 기다리는 동안 다시 누르지 못하게 막고, `DELIVERY_022` · `018` 건만 모아 다시 보낸다.
- **FE 영향** — 새 API 다. 어드민 주문 상세 · 목록의 "송장 등록" 버튼과 일괄 등록 화면이 쓴다. 배송 상태 변경 · 송장 조회 · 고객 배송 조회는 아래 PR-B2 다.

#### 배송 상태 변경 · 송장 조회 · 고객 배송 조회 (#18 PR-B2)

흐름 · 실패 처리의 정본은 `order-flow-guide.md` §4 "배송 완료" 다. 아이디는 문자열, 코드 값(`carrier` · `status` · `changedBy`)은 `{code, name, description}` 이다.

| API | 권한 | 응답 | 오류 |
|-----|------|------|------|
| `GET /api/v1/admin/deliveries?orderId=&status=&synced=&page=0&size=20` | `AdminAuthority.FULFILLMENT_READ` | 200 `PageResponse<{deliveryId, orderId, carrier, trackingNumber, status, orderSynced, completionPending, shippedAt, deliveredAt}>` — 최신순(송장 아이디 내림차순) | 400 `DELIVERY_142`(orderId 1 이상) · `137`(page) · `149`(size 1~100) · `198`(숫자 · 상태 · true/false 형식) |
| `GET /api/v1/admin/deliveries/{deliveryId}` | `AdminAuthority.FULFILLMENT_READ` | 200 상세 `{deliveryId, orderId, carrier, trackingNumber, status, orderSynced, completionPending, shippedAt, deliveredAt, histories[{fromStatus, toStatus, changedBy, changedById, reason, changedAt}]}` — 이력 시간순 | 400 `DELIVERY_198`(숫자 아님) · 404 `DELIVERY_023` |
| `PATCH /api/v1/admin/deliveries/{deliveryId}/status` `{status: IN_TRANSIT\|DELIVERED, reason?}` | `AdminAuthority.FULFILLMENT_MANAGE` | 200 바뀐 상세(위와 같은 모양). 이미 그 상태면 바꾸지 않고 200 | 400 `DELIVERY_146`(status) · `147`(사유 200자) · `148`(사유 제어 문자) · `100`(모르는 상태 · 깨진 JSON) · `198` · 404 `DELIVERY_023` · 409 `024` · `025` · `026` · 배송 완료 반영 실패(아래 표) |
| `GET /api/v1/deliveries?orderId=` | `hasRole('CUSTOMER')`(ADMIN 403) | 200 `{deliveryId, orderId, carrier, trackingNumber, status, shippedAt, deliveredAt}` 또는 `dataBody: null` | 400 `DELIVERY_199`(orderId 없음) · `198` · `142` |

- **조회 경로를 나눈 이유** — 한 경로가 쿼리에 따라 단건 · 페이지 두 모양으로 답하지 않게 한다. 주문의 송장은 목록 `?orderId=`(주문당 1건이라 0~1건)로 찾고, 이력이 필요하면
  아이디 상세를 부른다. 아이디로 지정한 상세가 없으면 404(§2-2). "주문의 배송" 하위 리소스(`/admin/orders/{orderId}/delivery`)는 order-service 경로라 두지 않는다.
- **`synced`** — `false` 는 지금 상태가 주문에 반영되지 않은 송장 = 출고 반영 전(`orderSynced=false`, 같은 송장으로 등록을 다시 보낸다) 또는 배송 완료 반영 대기
  (`completionPending=true`, 배송 완료를 다시 보낸다). `true` 는 그 밖이다. **자동 재전송은 없다** — 이 목록이 반영 대기를 찾는 유일한 화면이라 송장 관리 화면이 따로 보여 준다
  (오래 남은 대기의 운영 확인 · 후속 스윕은 `order-flow-guide.md` §4 "자동 재전송하지 않는다").
- **전이** — 출고 완료 → 배송 중 · 배송 완료, 배송 중 → 배송 완료. 배송 중은 배송 정보만 바꾸고, 배송 완료는 주문을 배송 완료로 반영한다(배송 완료 시각 = 서버 지금, 반품 · 구매 확정 기간의 시작).
  출고가 주문에 반영되지 않은 송장(`orderSynced=false`)은 409 `DELIVERY_025` — 등록을 다시 보내 출고부터 반영한다. 이력의 관리자는 토큰의 memberId, 사유는 본문 값이다
  (앞뒤 공백을 자르고, 공백뿐이면 `null`). 배송 완료 반영 대기 송장에 배송 중을 보내면 409 `DELIVERY_024` 다(배송 완료 → 배송 중은 전이 밖).
- **배송 완료 반영 실패 코드**

  | 코드 | 뜻 | 송장 | 다시 보내면 |
  |------|-----|------|-------------|
  | 404 `DELIVERY_014` | 없는 주문 (order 404 `ORDER_001`) | 직전 상태로 되돌림(되돌림 이력 `자동 처리`) | 같은 결과 |
  | 409 `DELIVERY_027` | 배송 완료로 바꿀 수 없는 주문 상태 (order 409 `ORDER_020`) — "`<상태 이름>` 상태라 배송 완료로 바꿀 수 없습니다." | 되돌림 | 주문 상태가 바뀌면 된다 |
  | 500 `DELIVERY_028` | 배송 완료 시각이 order 범위 밖 · 출고 시각보다 앞섬 (order 400 `ORDER_159~161`) — 서비스 간 시계 차이 또는 30일 지난 재시도 | 되돌림 | 그때 시각으로 다시 보낸다 |
  | 409 `DELIVERY_029` | 그 사이 주문이 바뀜 (order 409 `ORDER_025`) | 배송 완료 · 반영 대기 | 처음 배송 완료 시각으로 다시 반영 |
  | 503 `DELIVERY_030` | 주문 서비스 응답 없음 · 결과 모름 | 배송 완료 · 반영 대기 | order 멱등으로 수렴 |
  | 409 `DELIVERY_026` | 그 사이 배송 상태가 바뀜(버전 충돌 — 반영 완료 저장은 한 번 더 다시 읽고도 겹칠 때) | 그대로 · 반영 대기 | 새로고침 뒤 다시 |
  | 500 `DELIVERY_031` | 저장 실패 · 상태 변경 뒤 응답용 다시 읽기 실패(원인 미노출) | 그대로 · 반영 대기 · 바뀐 뒤일 수 있음 | 다시 시도(같은 상태면 바꾸지 않고 상세를 돌려준다) |

- **주문 상태와 다를 수 있다** — 배송 상태는 송장 상태 그대로다. 주문 화면의 수동 배송 완료처럼 배송을 거치지 않은 변경이 있으면 주문은 배송 완료인데 송장은 출고 완료 · 배송 중일 수 있다.
  그때 배송 완료를 보내면 주문은 그대로(멱등 200) 송장만 맞춰진다 — 이때 송장 `deliveredAt` 은 맞춘 시각이라 주문의 배송 완료 시각과 다를 수 있다(효력은 주문 값).
  어드민 응답은 송장 그대로다(`completionPending` 을 함께 싣는다).
- **고객 배송 조회** — 소유는 송장의 회원 스냅숏(출고 반영 응답)과 토큰의 memberId 로 delivery 가 판정한다. 없음 · 남의 주문 · 출고 반영 전 모두 200 + null 이다(§2-2 예외).
  배송 상태는 송장 상태 그대로이되, **배송 완료 반영 대기는 배송 중(`IN_TRANSIT`) · `deliveredAt=null`** 로 보인다 — 주문이 아직 배송 중이라 반품 · 구매 확정을 할 수 없는 것과 맞춘다.
- **감사** — 상태 변경은 `SHIPMENT_STATUS_CHANGE`(대상 `delivery:<id>`). 목록 · 상세는 개인정보(받는 분 · 주소 · 회원)를 싣지 않아 남기지 않는다(`security-guide.md` §11-4).
  `FAILURE` 는 요청이 오류로 끝났다는 뜻이다 — 상태 변경 여부는 배송 이력이 정본이다.
- **FE 영향** — 새 API 넷. 계약 검토자는 `seonghoho` 다.
  - **주문 상세에서 송장 찾기 = 목록 `?orderId=` 의 첫 원소**(주문당 1건, 없으면 빈 목록). 이력이 필요하면 그 `deliveryId` 로 상세를 부른다.
  - 배송 상태 버튼(배송 중 · 배송 완료)은 `PATCH`. **행동 버튼은 주문 상태 기준**으로 보인다(주문 `SHIPPING` 일 때) — 송장 상태는 주문과 갈라질 수 있다.
  - 오류 뒤 화면 — **`DELIVERY_026` · `029` · `030` 은 배송 완료를 다시 누르면 수렴**한다(반영 대기 · 처음 시각으로 다시 보낸다). **`014` · `027` · `028` 은 송장이 되돌아간
    상태**라(직전 상태 · 되돌림 이력) 다시 누르면 새 배송 완료다. 어느 쪽이든 응답 뒤 상세를 다시 읽어 그린다.
  - 반영 대기 · 미반영 송장 화면은 `?synced=false`.
  - 스토어프론트 주문 상세는 `GET /api/v1/deliveries?orderId=` 를 주문 상세와 함께 부르고 null 이면 "출고 전" 으로 그린다. 반영 대기는 배송 중으로 온다.

### 2-20. 어드민 출고 묶음 · 포장 검수 (delivery-service, #363)

기존 게이트웨이의 `/api/v1/admin/deliveries/**` 경로로 연결한다. 아래 경로는 `/api/v1/admin/deliveries/picking-batches`를 기준으로 한다.

| 요청 | 기능 권한 | 성공 응답 |
|------|-----------|-----------|
| `POST` 기준 경로 · `{"orderIds":["123","456"]}` | `FULFILLMENT_MANAGE` | 201 · 상세 · 생성된 상세 경로를 `Location`으로 반환 |
| `GET /{batchId}` | `FULFILLMENT_READ` | 200 · 상세 |
| `GET /holdings?orderIds=123,456` (#742 PR-B2) | `FULFILLMENT_READ` | 200 · 주문별 담긴 열린 묶음 `{holdings:[{orderId, batchId}]}` |
| `POST /{batchId}/orders/{orderId}/checks` · `{"quantities":{"789":2}}` | `FULFILLMENT_MANAGE` | 200 · 검수 결과를 포함한 상세 |
| `POST /{batchId}/closure` · 본문 없음 (#742) | `FULFILLMENT_MANAGE` | 200 · 닫힌 상세(`closedAt` 있음) |

- **대상 판정**은 주문 스냅숏으로 수행한다. 서로 다른 주문 1~20건 중 상품 준비 중(`PREPARING`)인 국내 일반 주문만 담고, 나머지는 `exclusions`에 주문별 사유를 남긴다. 모두 제외되면 409(`DELIVERY_033`)이며 묶음을 저장하지 않는다.
- **주문 점유**(#742)는 한 주문을 묶음 하나만 점유하게 하는 규칙이다(이행 때 최신이 아닌 묶음에 밀린 레거시 대상 행은 점유하지 않는다 — `deploy-guide.md`).
  상태 판정을 통과한 주문을 다른 묶음이 이미 점유했으면 그 주문만 `IN_ANOTHER_BATCH`(다른 출고 묶음에 있음)로 제외하고 나머지로 묶음을 만든다(201).
  남는 대상이 없으면 409(`DELIVERY_041`)이며 묶음을 저장하지 않는다 — 기존 묶음에서 이어서 작업한다. 그래서 같은 생성 요청을 다시 보내도 이미 담긴 주문으로 새 묶음을 만들지 않는다.
  판정 순서는 요청 형식(400) → 주문 상태(`033`, 점유는 조회하지 않음) → 점유(`041`)다. 두 요청이 같은 주문을 동시에 담으면 DB 유일 키(`uk_picking_order_open_order_id`)가
  먼저 커밋한 쪽만 남기고, 진 쪽은 서버가 새 스냅숏으로 다시 판정한다 — 최대 3번 시도하고(처음 포함), 요청 시작 + 8초가 지나면 새 시도를 시작하지 않는다(게이트웨이 10초).
  그래도 지면 409(`DELIVERY_042`)이며 잠시 뒤 다시 보낸다.
  결정 근거는 [출고 묶음 재편입 결정](picking-batch-reentry-decision.md). 주문이 어느 묶음에 담겼는지는 아래 담긴 묶음 조회로 찾는다.
- **담긴 묶음 조회**(#742 PR-B2)는 주문 1~20건마다 그 주문을 점유한 열린 묶음을 한 번의 조회로 돌려준다. `orderIds` 는 쉼표로 잇거나(`orderIds=1,2`)
  파라미터를 되풀이한다(`orderIds=1&orderIds=2`). 두 형식을 섞으면(`orderIds=1,2&orderIds=3`) 쉼표 원소를 쪼개지 않아 400(`151`)이다. 요청한 주문을 모두 요청 순서대로 싣고, 같은 주문은 400 이 아니라 처음 나온 자리에 한 번만 싣는다.
  점유가 없으면 `batchId` 가 null 이다 — 닫힌 묶음에만 있었거나, 담긴 적이 없거나, 없는 주문이다(주문이 있는지는 판정하지 않는다 · 원격 호출 없음).
  밀린 레거시 행은 점유가 아니라 그 주문을 점유한 묶음이 나온다. 읽기 전용이라 감사를 남기지 않는다. 생성이 `041` 이거나 생성 응답을 잃었을 때 담긴 묶음으로 가는 데 쓴다.
  리터럴 `/holdings` 가 `/{batchId}` 보다 먼저 매칭된다.
- **닫기**(#742 PR-B1)는 닫은 시각을 남기고 이 묶음이 점유하던 주문을 같은 트랜잭션에서 푼다 — 그 주문은 새 묶음에 다시 담을 수 있다(새 묶음은 그때의 주문
  스냅숏으로 만들고 옛 검수 기록을 가져오지 않는다). 되돌리지 않는다. 닫힌 묶음은 상세 · 피킹 리스트만 되고 검수는 409(`DELIVERY_043`)다.
  이미 닫힌 묶음을 다시 닫으면 쓰지 않고 처음 닫은 시각 · 버전의 상세로 200 이다. 같은 묶음의 검수가 먼저 저장돼 버전이 바뀌었으면 409(`037`)이고 서버는
  다시 시도하지 않는다 — 상세를 새로 읽고 다시 닫는다(진 닫기는 아무것도 바꾸지 않았다). 닫는 사유 칸은 없고 행위자는 감사 로그가 남긴다.
- **상세**는 `{batchId, version, closedAt, inspectionComplete, totalQuantity, pickingQuantities, orders, exclusions, checks}`를 제공한다. 수량 항목은 `{skuId, quantity}`,
  대상 주문은 `{orderId, status, countryCode, holding, checked, quantities}`, 제외 주문은 `{orderId, reason}`, 검수 기록은 `{orderId, successful, reason, quantities}`다.
  ID는 문자열이고 사유는 `{code, name, description}`이다. 주문과 옵션을 ID 오름차순으로, 검수는 기록 순서대로 내린다.
  `closedAt` 은 닫은 시각(ISO-8601 UTC)이고 열린 묶음이면 null 이다. `holding` 은 이 묶음이 그 주문을 점유하는지다 — 닫힌 묶음은 모두 false 이고,
  열린 묶음에서 false 면 이행 때 밀린 레거시 대상 행이라 검수가 409(`DELIVERY_044`)다 — 그 주문은 새 출고 묶음에서 작업한다.
  밀린 주문의 수량은 합계 · 피킹 리스트 · `inspectionComplete` 계산에 그대로 남는다.
- **검수**는 옵션 100개까지 센 수량을 양의 정수로 받는다. 빈 객체는 수량 부족으로 기록된다. 잘못된 옵션(`WRONG_SKU`), 부족(`SHORTAGE`), 초과(`EXCESS`) 등은 200의 `checks`에서 확인한다. 같은 주문·수량의 재시도는 기존 기록을 사용한다. 다른 수량으로 다시 확인해도 이전 검수 성공은 보존한다. `inspectionComplete`는 대상 주문 전부의 포장 검수 결과이며, 송장 등록은 출고 시점의 주문 상태를 다시 확인한다.
- **오류**는 공통 봉투로 반환한다. 주문 목록 범위·형식·중복은 400(`DELIVERY_150`·`151`·`155`), 검수 맵·옵션 ID·수량은 400(`152`·`153`·`154`),
  경로 ID 숫자 변환 실패는 400(`198`)이다. 담긴 묶음 조회는 `orderIds` 누락 400(`199`), 0건 · 21건 이상(중복을 합치기 전 개수) 400(`164`),
  1 이상의 숫자가 아닌 원소 400(`151`)이며 개수와 형식이 함께 틀리면 `164` 다. 없는 묶음은 404(`034`), 주문 스냅숏 조회 실패는 503(`036`)이다. 동시 검수 · 닫기 충돌 409(`037`)은 상세를 다시 조회한 뒤 재시도한다.
  생성의 409 `041`(대상이 모두 다른 묶음에 있음) · `042`(동시 생성 경합)는 `dataBody` 가 null 이다 — 묶음 ID 나 주문별 사유를 싣지 않는다.
  검수의 409 `043`(닫힌 묶음) · `044`(이 묶음이 점유하지 않는 주문 — 새 출고 묶음에서 작업한다)은 기록을 남기지 않는다. 같은 수량의 재요청도 닫힌 뒤에는 `043` 이다.
  판정 순서는 요청 형식(400) → 닫힘(`043`) → 점유(`044`) → 검수 판정이다. 바코드 스캔이 섞인 단건은 상품 서비스 조회가 먼저라 그 장애면 `043` 보다 503(`039`)이 먼저다.
  FE 어드민 출고 작업대(#742 PR-C)는 `IN_ANOTHER_BATCH` 사유와 담긴 묶음 링크, `041` · `042` 안내, 닫기 버튼(`FULFILLMENT_MANAGE`) · 확인 대화상자,
  `closedAt` · `holding` 표시, `043` · `044` 확정 안내(상세 재조회)를 반영했다(`frontend/docs/architecture.md` "출고 작업대"). PR-C 가 없는 FE 에서는 단건 `043` · `044` 와
  일괄의 `043` 이 결과 모름 안내(최신 결과를 다시 불러오고 같은 수량으로 다시 보내기를 권한다)로 떨어진다. 다시 보내도 같은 `043` · `044` 이므로 운영 배포는
  PR-C 와 함께 한다(`deploy-guide.md` 릴리스 게이트).
- **감사**는 JWT 행위자로 `PICKING_BATCH_CREATE`·`PICKING_ORDER_CHECK`·`PICKING_BATCH_CLOSE`를 기록한다. 대상은 묶음 ID이며, 검수에 제출한 수량과 상품 옵션은 검수 이력에서 확인한다.
  닫기는 커밋 뒤 `SUCCESS`(다시 닫기 포함), 400 이 아닌 실패는 `FAILURE` 다. FE 계약 리뷰어는 `seonghoho`다.

#### 피킹 리스트 다운로드 (#739)

`GET /api/v1/admin/deliveries/picking-batches/{batchId}/picking-list`는 요청마다 `FULFILLMENT_READ`를 확인한다. 200 응답은
`Content-Type: text/csv;charset=UTF-8`, `Content-Disposition: attachment; filename="picking-list-<batchId>.csv"`와
`Cache-Control: no-store`를 포함한다. 묶음 한 개(최대 20주문)에서 파일을 바로 만들어 전송하며 링크 발급이나 서버 파일 보관은 없다.
없는 묶음은 404 `DELIVERY_034` JSON 봉투다.

- 파일은 UTF-8 BOM과 CRLF를 쓰며 열은 `구분,출고 묶음,주문,상품 옵션,꺼낼 수량`이다. 수량은 정수, ID는 Excel에서 긴 숫자가 반올림되지 않도록
  `#` 접두어를 붙인 문자열이다. 파일에는 받는 분·연락처·주소가 들어가지 않는다.
- `합계` 행은 기존 상세의 상품 옵션별 합계와 같다. 주문 칸을 비워 두고 옵션 ID 오름차순으로 기록한다.
  `주문별` 행은 대상 주문 ID와 옵션 ID 오름차순으로 기록한다. 묶음의 총 수량을 계산할 때는 `합계` 행만 더한다.
- 서버에서 파일을 준비했거나 업무 오류가 발생하면 `PICKING_LIST_DOWNLOAD`에 JWT 행위자, `picking-batch:<batchId>`, 결과를 기록한다.
  파일 내용은 감사 로그에 싣지 않는다.
- FE #364는 다운로드 클릭마다 이 API를 호출해 200은 첨부 파일로 처리하고 오류는 JSON 봉투로 처리한다.
  `Accept: text/csv, application/json`을 보낸다. 계약 리뷰어는 `seonghoho`다.

#### 일괄 포장 검수 (#740)

`POST /api/v1/admin/deliveries/picking-batches/{batchId}/checks`는 `FULFILLMENT_MANAGE`가 필요하다.
본문은 `{"items":[{"orderId":"123","check":{"quantities":{"789":2}}}]}` 모양이며, 각 `check`는 단건 검수와 같은 검증을 거친다.
서로 다른 주문 1~20건을 한 번에 보내며 실제 묶음의 대상 주문 수를 넘을 수 없다. 요청 안에 중복 주문이 있거나 묶음의 대상 수를 넘으면
검수를 기록하기 전에 400 `DELIVERY_038`로 응답한다. `items` 누락·범위 위반은 400 `DELIVERY_156`, 빈 항목·`check` 누락은 400 `DELIVERY_157`,
없는 묶음은 404 `DELIVERY_034`다.

- 200 `dataBody`는 `{batchId, results:[{orderId, successful, reason, retryable}]}`다. ID는 문자열이고, 결과는 요청 순서이며, 사유는
  `{code, name, description}`이다. 성공 `NONE`, 부족 `SHORTAGE`, 초과 `EXCESS`, 다른 상품 옵션 `WRONG_SKU`, 이미 검수됨
  `ALREADY_CHECKED`, 대상 밖 주문 `ORDER_NOT_IN_BATCH`는 단건 검수와 같은 뜻이다.
- 주문 하나의 검수 기록은 해당 주문의 트랜잭션에서 저장한다. 동시 검수로 묶음 버전이 바뀌면 해당 주문만 `DELIVERY_037`·`retryable=true`로
  표시하고 다음 주문을 처리한다. 충돌한 주문의 새 기록은 롤백하고 앞서 커밋된 기록을 보존한다.
- 이 묶음이 점유하지 않는 주문(#742 밀린 행)은 기록 없이 그 주문만 `DELIVERY_044`·`retryable=false`로 표시하고 다음 주문을 처리한다 — 새 출고 묶음에서 작업한다.
  닫힌 묶음은 요청 전체가 409 `DELIVERY_043`이다 — 도중에 닫히면 앞서 커밋된 주문의 기록은 남는다.
- FE #364는 충돌 건만 상세를 새로 읽은 뒤 같은 수량으로 다시 보내고, 부족·초과·다른 옵션은 수량을 바로잡은 주문만 다시 보낸다.
  같은 주문과 같은 수량을 재전송하면 성공과 실패 모두 해당 검수 기록을 재사용한다. 입력 순서만 바뀐 SKU 맵도 같게 취급한다.
  개별 결과 대신 예기치 않은 서버 오류로 끝난 경우에도 먼저 커밋된 기록은 남으므로 같은 주문·수량을 다시 보낼 수 있다.
- 감사 `PICKING_BULK_CHECK`는 요청당 JWT 행위자·묶음 ID·결과만 남긴다. 모든 주문이 성공하면 `SUCCESS`이며 부분 실패는 `FAILURE`다.
  FE 계약 리뷰어는 `seonghoho`다.


#### 상품 옵션 바코드로 단건 포장 검수하기 (#741)

상품 관리자는 `CATALOG_MANAGE` 권한으로 기존 `PUT /api/v1/admin/products/{productId}/skus` 요청의 `skus[].barcode`를 등록하거나 바꾼다.
바코드는 영문·숫자·하이픈·밑줄 1~64자의 문자열이며 대소문자와 앞자리 0을 보존한다. 미전송·`null`은 기존 값을 유지하고
빈 문자열 `""`은 등록을 해제한다. 어드민 상품 상세의 `skus[].barcode`에서 값을 읽으며 미등록은 `null`이다.
판매 중지된 SKU의 바코드도 예약되며, 스토어 안에서 중복 등록하면 409 `SKU_ADMIN_012`로 응답하고 편집 전체를 되돌린다.
문자 또는 길이가 허용 범위를 벗어나면 400 `SKU_ADMIN_117`, JSON 숫자처럼 문자열이 아닌 값을 보내면 400 `PRODUCT_100`이다.

`POST /internal/v1/skus/barcodes/resolve`는 서비스 토큰의 `SERVICE_delivery-service` 권한으로 `{"barcodes":["0001","ABC-2"]}`를 보낸다.
한 번에 1~100개를 받으며, 응답 `dataBody.skuIdsByBarcode`는 등록된 바코드와 SKU ID 문자열을 매핑한다. 미등록 바코드는 결과에서 빠진다.
판매가 중지되어도 이전 주문 스냅숏의 검수를 위해 바코드를 조회할 수 있다.

`POST /api/v1/admin/deliveries/picking-batches/{batchId}/orders/{orderId}/checks`의 기존 `FULFILLMENT_MANAGE` 권한을 사용한다.
직접 입력 `quantities`, 스캔 전용 `barcodeQuantities`, 또는 두 필드를 함께 보낼 수 있다. 예를 들어
`{"quantities":{"789":1},"barcodeQuantities":{"0001":2}}`에서 `0001`이 SKU `789`로 해석되면 수량 3을 검수한다.
각 수량은 양의 정수이고 두 필드의 항목을 합쳐 100개까지 받는다. 기존 `{"quantities":{}}`는 수량 부족을 기록하고
바코드가 없는 SKU는 계속 직접 입력한다. 일괄 검수는 SKU 수량을 받으며 `check.barcodeQuantities`를 보내면 400 `DELIVERY_160`으로 거절한다.

- 해석한 SKU와 수량이 같으면 직접 입력·스캔·혼합 간에 이전 검수 기록을 재사용한다. SKU별 합계가 `long` 범위를 넘으면 400 `DELIVERY_035`다.
- 대상 주문의 미등록 바코드는 200 검수 이력에 `UNKNOWN_BARCODE`를 남긴다. 응답에 해석된 SKU별 수량을 담으며 스캔 원문은 이력에 저장하지 않는다.
  이후 바코드가 등록되면 같은 스캔도 새 해석 결과로 검수한다. 앞서 성공한 검수는 유지한다.
- 상품 서비스 장애나 잘못된 내부 응답은 503 `DELIVERY_039`를 반환하며 검수 이력을 저장하지 않는다. 스캔 없는 요청은 상품 서비스를 호출하지 않는다.
- 출고 작업대 #364와 어드민 상품 편집의 계약 리뷰어는 `seonghoho`다. 스캐너는 키보드 입력으로 취급한다.

### 2-21. 상품 상세 콘텐츠 블록 (product-service, #810)

상품 상세에 **제작 공정 · 소재 · 체형별 착용 정보**를 블록 단위로 둔다. 상세 구성은 가격으로 나누지 않고 상품에 어떤 블록이 있는지로 달라진다(#60).
착용 영상은 갤러리 미디어(§2-7), 스타일링 조합은 룩(§2-11), 사이즈는 사이즈표(§2-10)가 맡는다. 이 절은 그 밖의 블록만 다룬다.

| 엔드포인트 | 권한 | 성공 | 실패 |
|------------|------|------|------|
| `GET /api/v1/products/{productId}` 응답의 `contentBlocks` | 공개 | 200 상세(§2-7)에 필드 추가 | 상세와 같음 |
| `GET /api/v1/admin/products/{productId}` 응답의 `contentBlocks` | `CATALOG_READ` | 200 어드민 상세에 필드 추가 | 상세와 같음 |
| `PUT /api/v1/admin/products/{productId}/content-blocks` `{version, blocks[]}` | `CATALOG_MANAGE`, 감사 `PRODUCT_CONTENT_BLOCKS_REPLACE` | 200 `{productId, version, contentBlocks}`(어드민 모양) | 본문 검증 400 `PRODUCT_EDIT_101` · `PRODUCT_EDIT_115~123` · 유형과 `fit` 의 관계 400 `PRODUCT_005` · 없는 상품 404 `PRODUCT_001` · 버전 불일치 409 `PRODUCT_010` · 이 상품의 갤러리 이미지가 아닌 `imageIds` 400 `PRODUCT_006` |

- **전체 교체(§6-1)** — `blocks` 는 0~10개이고 배열 위치가 노출 순서다(1부터). 빈 배열은 블록을 모두 지운다. 블록 아이디는 교체마다 다시 발급한다.
  `version` 은 어드민 상세의 상품 `version` 이고, 성공하면 상품 `version` 이 1 오른다(옵션 · 이미지 · 맞춤 제작 교체와 같은 직렬화).
- **블록 항목 (요청)**
  - `type`: `CRAFT`(제작 공정) · `MATERIAL`(소재) · `FIT`(체형별 착용 정보). 같은 유형을 여러 번 둘 수 있다.
  - `title`(1~60자) · `titleEn`(0~60자, 비우면 null): 블록 제목.
  - `bodyHtml`(0~5,000자) · `bodyHtmlEn`(0~5,000자): 본문. 상품 설명과 같은 허용 목록으로 **정제한 뒤 저장**한다(막지 않음, 정제 전 길이로 검사).
  - `imageIds`(0~4개, 문자열 아이디): 이 상품의 **갤러리 이미지**(`imageType=GALLERY`)만 고를 수 있다. 대표 이미지 · 영상 · 다른 상품 이미지 · 없는 아이디는 400 `PRODUCT_006` 이고, 한 블록에 같은 이미지를 두 번 넣어도 같다(다른 블록이 같은 이미지를 고르는 것은 된다).
    받아들이지 않은 아이디는 모아서 메시지에 싣는다. 블록은 새로 업로드하지 않고 이미 올린 상품 미디어를 가리킨다(관리 키 `products/{productId}/{imageId}.{ext}` 규칙을 그대로 쓴다).
  - `fit`(`FIT` 블록에서만 받는다. FIT 에 없거나 다른 유형에 보내면 400 `PRODUCT_005` 이고 메시지에 몇 번째 블록인지 싣는다): `{modelHeightCm(100~250 정수), wornSize(1~20자), note(0~200자), noteEn(0~200자)}`.
    `wornSize` 는 옵션 은퇴와 무관하게 남도록 옵션 아이디가 아니라 표시 문자열로 저장한다. 운영자가 공개할 목적으로 입력하는 모델 정보다.
- **본문 검증 코드** — 편집 검증 접두어 `PRODUCT_EDIT_` 를 쓴다(진입 DTO, 서비스에 닿기 전 400).
  `101` version 필수 · 0 이상 / `115` `blocks` 필수 · 0~10개 · 빈 원소 없음 / `116` `type` 필수 / `117` `title` 1~60자 · 제어 · 서식 문자 불가 / `118` `titleEn` 60자 이하 · 제어 · 서식 문자 불가 /
  `119` `bodyHtml` · `bodyHtmlEn` 5,000자 이하 / `120` `imageIds` 0~4개 · 양수 아이디 / `121` `fit.modelHeightCm` 필수 · 100~250 / `122` `fit.wornSize` 필수 · 1~20자 · 제어 · 서식 문자 불가 /
  `123` `fit.note` · `fit.noteEn` 200자 이하 · 제어 · 서식 문자 불가. `PRODUCT_005` · `PRODUCT_006` 은 칸 사이의 관계라 서비스가 낸다(둘 다 400).
- **이미지 삭제와의 관계** — `PUT /images` 로 갤러리 이미지를 지우거나 대표 이미지로 바꾸면(갤러리에서 빠지면) 그 이미지를 가리키던 블록 이미지 참조도 같은 트랜잭션에서 지워진다(블록은 남는다).
  테이블 FK 가 없는 스키마라 DB cascade 가 아니라 이미지 교체가 참조 행을 지운다. 상품 `version` 직렬화는 이미지 교체가 이미 한다. 읽을 때도 지금 이 상품의 갤러리 이미지로만 풀어 낸다.
- **어드민 응답 `contentBlocks[]`** — `{blockId, type(metadata), displayOrder, title, titleEn, bodyHtml, bodyHtmlEn, images[ProductImageAdminItem], fit}`. 두 언어를 모두 낸다(§2-8).
  `PUT` 응답의 `sanitized`(boolean)는 저장 전 정제로 본문이 바뀐 블록이 하나라도 있으면 true 다(등록 · 헤더 수정의 정제 플래그와 같은 뜻).
- **고객 응답 `contentBlocks[]`** — 노출 순서대로 `{type(metadata), title, bodyHtml, images[ProductImageItem], fit}`. 블록이 없으면 **빈 배열**이다.
  `Accept-Language` 가 `en` 계열이면 영문 칸을, 영문이 비면 한국어를 칸마다 고른다(상품명 · 설명과 같은 규칙, §2-7). `fit` 은 `{modelHeightCm, wornSize, note}` 로 고른 언어의 메모 하나만 낸다.
  기능 플래그를 두지 않는다 — 블록이 없는 상품은 지금 화면 그대로다.
- **FE** — 스토어프론트는 `contentBlocks` 유무로 상세 구성을 바꾼다(#60). 어드민 블록 편집 화면은 별도 [FE] 이슈다. 계약 리뷰어는 `seonghoho`다.

## 3. 계층 흐름

```text
Controller → UseCase → Facade → Processor → Port/Adapter
Info → Presenter → Response
```

## 4. 정렬 / 페이지네이션

| 화면 | 응답 | 이유 |
|------|------|------|
| 스토어프론트 목록 (상품 목록, 리뷰) | `SliceResponse` (커서/무한 스크롤) 기본 | 총계가 필요 없고 count 질의 비용이 없다 |
| 어드민 목록 (주문·상품·회원 관리 표) | `PageResponse` (`page`, `size`, `totalElements`, `totalPages`) | 페이지 번호·전체 건수가 업무에 필요하다 |

```json
{ "contents": [ ... ], "hasNext": true }
{ "contents": [ ... ], "page": 0, "size": 20, "totalElements": 135, "totalPages": 7 }
```

- 두 타입은 `persistence-core` 의 `SliceResponse` · `PageResponse` 다. Presenter 는 `map(...)` 으로 항목만 바꾼다.
- **기간이 필수이고 전체 건수가 필요 없는 어드민 이력은 `PageResponse` 대신 불투명 `nextCursor` 를 쓴다** — 계속 쌓이는 원장이라 count 질의와 뒤 페이지 offset 비용을 피한다.
  예: AI 답변 개선 목록(#472), 캠페인별 발송 이력(#230 — 커서가 캠페인 · 기간 · 상태에 묶여 다른 조건이면 400).
- **`page` 는 0 부터 센다** (Spring `Pageable` 과 같다). 화면의 "1페이지" 는 프론트가 +1 해서 보여준다.
- 정렬은 enum `@RequestParam` 으로 받는다. Swagger 에 허용값이 드러난다.
  - **기본은 `sortType` 단일 enum 이다.** 방향을 값에 담는다 — 상품 목록 `NEWEST`(기본) / `PRICE_ASC` / `PRICE_DESC`.
  - 방향이 따로 의미를 갖는 경우(같은 기준을 사용자가 오름 · 내림으로 뒤집는 표 등)만 `orderType` 을 더한다.
  - 모든 정렬은 마지막에 아이디 내림차순(최신순)으로 동률을 끊는다. 페이지 경계에서 같은 항목이 두 번 나오거나 빠지지 않게 한다.
- `totalCount` 를 내리는 응답은 **자르기 전 개수**여야 한다. Presenter 가 `items.size()` 로 채우지 않는다.
- 페이지 파라미터는 `page`(기본 0, 0 이상) · `size`(기본 20, 1~100)이고 검증 코드는 도메인의 `page` · `size` 공용 코드를 쓴다
  (product 는 `PRODUCT_101` · `PRODUCT_102`, delivery 는 page `DELIVERY_137`, 배송비 정책 이력 size `DELIVERY_138`, 송장 목록 size(1~100) `DELIVERY_149`).
  마지막 페이지를 넘긴 요청은 400 이 아니라 빈 `contents` 와 그대로인 `totalElements` 다.
  정렬을 고를 수 없는 목록(감사 이력처럼 최신순 하나뿐)은 `sortType` 을 두지 않고 아이디 내림차순으로 고정한다 —
  처음 만든 곳: 어드민 재고 조정 이력 `GET /api/v1/admin/stocks/{skuId}/adjustments` (#86). 배송비 정책 교체 이력(§6-2, #69)도 같다.
- 어드민 화면이 아이디 묶음으로 한 번에 읽는 조회(`?skuIds=1,2,3`)는 서비스 간 벌크 조회와 같은 규칙이다 — 1~100개(중복 포함 원문 개수), 양수,
  중복은 첫 등장 한 번, 요청 순서대로 응답, **없는 아이디는 빼고 404 로 묶음 전체를 막지 않는다**(호출한 쪽이 누락을 판단한다).
  처음 만든 곳: 어드민 재고 조회 `GET /api/v1/admin/stocks` (#86).

## 5. 보안 API 설계

- 고객·어드민 API(`adapter/in/web` · `adapter/in/admin`)의 **모든 핸들러에 `@PreAuthorize` 를 단다.** 서비스 URL 단계가 열려 있어(default-allow)
  빠뜨리면 공개 API 가 된다. 공개 API 도 `@PreAuthorize("permitAll()")` 로 명시하고, 로그인 필요는 `isAuthenticated()`, 어드민은 `AdminAuthority` 상수다 — `hasRole('ADMIN')` 은 #588 부터 정적 규칙 · 인가 스모크가 거부한다(`security-guide.md` §3-1).
  본문 검증(`@RequestBody @Valid`)은 인자 바인딩 단계라 메서드 보안보다 먼저 돈다 — `isAuthenticated()` 쓰기 API 에 익명으로 형식이 틀린 본문을 보내면
  401 이 아니라 400 이다(형식이 맞으면 401 · `SECURITY_001`). 400 응답에는 리소스 데이터가 없고 유스케이스에 닿지 않는다 (처음 확인: 장바구니 #12).
- internal API(`adapter/in/internal`, `/internal/**`)의 **모든 핸들러에 허용 호출자를 `@PreAuthorize` 로 단다** —
  `hasAuthority('SERVICE_order-service')`, 여럿이면 `hasAnyAuthority(...)`. `isAuthenticated()` · `permitAll()` 은 쓰지 않는다(어느 서비스나 부르게 된다).
  사용자 JWT 는 internal 로 오지 않으므로 사용자 식별이 필요하면 memberId 를 요청 본문 · 파라미터로 받는다 — 호출 서비스가 사용자 JWT 로
  이미 검증한 값이다. 아래 "클라이언트가 보낸 memberId 를 믿지 않는다" 는 고객 · 어드민 API 의 규칙이다 (`security-guide.md` §9-4).
- member 식별은 JWT claim 기준이다. **클라이언트가 보낸 memberId 로 소유자를 판정하지 않는다.**
  컨트롤러는 `@AuthenticationPrincipal MemberPrincipal member` 로 받고 `member.memberId()` 만 UseCase 로 넘긴다.

```java
@PreAuthorize("isAuthenticated()")
@GetMapping("/api/v1/orders/{orderId}")
public ResponseEntity<Response<OrderDetailResponse>> getOrder(
    @AuthenticationPrincipal MemberPrincipal member, @PathVariable long orderId
) {
    return ResponseEntity.ok().body(Response.success(orderWebUseCase.getOrder(member.memberId(), orderId)));
}
```

- 본문 검증(`@Valid @RequestBody`)은 인자를 만들 때 돌아 `@PreAuthorize`(메서드 호출 시점)보다 **먼저**다. 인증이 필요한 쓰기 API 에
  익명이 틀린 본문을 보내면 401 이 아니라 400(`{DOMAIN}_1xx`)이 나온다 — 검증 규칙은 공개 정보라 막지 않는다. 인가 스모크의 익명 401 케이스는
  올바른 본문으로 보낸다 (예: `AuthServiceSecuritySmokeTest`).
- 소유 확인은 Facade 첫 줄에서 한다 — 주문 상세는 `orderId` 와 JWT 의 memberId 가 모두 맞아야 조회된다.
- 비회원 주문을 지원하면 주문번호 + 주문 비밀번호(해시)로 조회한다. 별도 이슈에서 확정한다.

## 6. 멱등성 (쓰기 API)

중복 클릭·네트워크 재시도가 **두 번 주문하거나 두 번 결제하는** 일이 없어야 한다.

- 주문 생성·결제 승인·결제 취소·환불은 **멱등**이어야 한다.
- 클라이언트는 `Idempotency-Key` 헤더(UUID)를 보낸다. 서버는 `(memberId, key)` 로 결과를 저장하고, 같은 키의
  재요청에는 **처음 결과를 그대로** 돌려준다. 처리 중인 같은 키가 오면 `409` 로 답한다.
- 결제 승인은 PG 쪽 멱등 키와 별개로 우리 쪽 상태(`payment.status`)로도 중복을 막는다 (`payment-guide.md` §3).
- **서비스 간(internal) 쓰기는 `Idempotency-Key` 대신 업무 키로 멱등을 만든다.** 재고 선점은 `orderId` 가 키다 — 같은 주문의 활성 선점이 있으면
  항목이 같을 때 기존 선점을 그대로 200 으로 돌려주고, 다르면 409(`PRODUCT_023`)다. 주문당 활성 선점 하나는 DB 유니크 키(`uk_stock_reservation_active_order_id`)가
  보장하고, 동시에 겹친 생성은 409(`PRODUCT_026`) 뒤 재시도가 200 이 된다. 확정 · 해제는 선점 행의 상태로 이미 처리됐는지 판단한다 (`order-flow-guide.md` §3).
  결제 후 재고 복원은 `claimId` 가 키다 — 같은 클레임의 복원이 있으면 선점 · 사유 · 항목이 같을 때 처음 결과를 200 으로, 다르면 409(`PRODUCT_029`)다.
  클레임당 복원 하나는 DB 유니크 키(`uk_stock_restoration_claim_id`)가 보장하고, 같은 선점의 동시 요청은 선점 헤더 잠금에서 줄을 서 재시도 없이 200 이 된다
  (잠금을 비켜 간 동시 생성만 409 `PRODUCT_030` 뒤 재시도).

### 6-1. 설정 전체 교체 (`PUT` + `version`)

어드민이 폼 하나로 편집하는 싱글톤 설정(배송비 정책 등)은 부분 수정 대신 **전체 교체 `PUT`** 으로 받고, 읽지 않고 덮어쓰는 것을 막는다.

- 요청 본문에 GET 으로 읽은 `version` 을 되돌려 보낸다. 아직 없으면 `null` 로 보내 처음 만든다.
- 있는데 `version` 이 없거나 다르면 `409` 이고 아무것도 바꾸지 않는다. 클라이언트는 다시 불러와 편집한다.
- 응답 유실 뒤 같은 본문을 재전송하면 `409` 다 — 조회로 반영 여부를 확인한다. `Idempotency-Key` 는 쓰지 않는다.
- 하위 행(도서산간 구간 등)은 교체마다 아이디가 새로 발급된다. 클라이언트는 하위 행 아이디를 보관하지 않는다.
- 처음 만든 곳: delivery-service `ShippingPolicyAdminController` (#11, `DELIVERY_006`). 해외 정책(`InternationalShippingPolicyAdminController`, #22)도 같은 규칙이다.
- 설정의 기준 값 중 바꾸면 기존 흐름이 한꺼번에 깨지는 것(배송비 정책 통화)은 `PUT` 으로 바꾸지 않고 `409` 로 거절한다(`DELIVERY_012`, `order-flow-guide.md` §2).

### 6-2. 설정 교체 이력 (delivery-service 국내 배송비 정책, #69)

전체 교체 `PUT` 이 성공하면 **같은 트랜잭션에서 이력 한 건을 append** 한다 — 교체 전 · 후 값, 교체한 어드민, 시각, 교체 전 · 후 `version`.
이력 저장이 실패하면 교체도 롤백된다(이력 insert 를 `saveAndFlush` 로 바로 내보내 실패가 트랜잭션 안에서 드러난다). 버전 충돌 · 검증 실패로 교체가 거절되면 이력도 없다.

| API | 성공 | 주요 오류 |
|-----|------|-----------|
| `GET /api/v1/admin/shipping-policies/domestic/histories?page=&size=` | 200 `PageResponse<{historyId, adminMemberId, adminDisplayName, changedAt, before, after}>` — 최신순(아이디 내림차순) 고정 | 400 `DELIVERY_137`(page) · `138`(size 1~20) · `198`(형식) · 503 `DELIVERY_013`(표시 이름 조회 실패) |

- `before` · `after` 는 `{baseFee, freeShippingThreshold, remoteAreas[{name, postalCodeFrom, postalCodeTo, surcharge}], version}` 이다. 금액은 `{amount, currency}`,
  무료배송 기준이 없으면 `null`, 구간은 시작 우편번호 오름차순이다. 정책을 처음 만든 교체는 `before` 가 `null` 이다.
  구간 아이디는 싣지 않는다 — 교체마다 새로 발급돼(§6-1) 이력에서 뜻이 없다.
- `historyId` · `adminMemberId` 는 문자열, `changedAt` 은 UTC ISO 다. `adminMemberId` 는 access 토큰의 memberId 이고 요청 본문으로 받지 않는다.
  내부 회원 아이디라 마스킹하지 않는다(재고 조정 이력 #86 과 같다). `adminDisplayName` 은 그 관리자의 마스킹 이름이다 (#322).
  페이지의 `adminMemberId` 를 `GET /internal/v1/member-display-names` 로 한 번에 읽고, delivery 는 마스킹된 값만 받는다. 회원을 모르거나 이름이 없으면 null 이다.
  auth-service 가 실패하면 이름을 null 로 숨기지 않고 503 `DELIVERY_013` 이다. 화면(#319)은 이름이 있으면 그 값을, null 이면 관리자로 보인다. FE 코드는 이 변경에 포함하지 않는다.
- **값이 그대로인 교체(같은 본문 재전송)도 이력을 남긴다** — `version` 이 오르므로 교체 사실 자체가 있고, 누가 언제 눌렀는지가 감사 대상이다. 화면이 "변경 없음" 을
  가리고 싶으면 `before` · `after` 의 값(버전 제외)을 비교한다.
- page 는 §4 공용 규칙(기본 0, `DELIVERY_137`)이다. **size 는 기본 20 · 상한 20(`DELIVERY_138`)** 으로 공용 상한(100)보다 작다 — 이력 한 건이 구간을
  최대 400행(교체 전 · 후 200개씩) 펼쳐, 한 페이지가 최대 8,000행을 넘지 않게 한다. 138 은 이력 전용이다 — 공용 상한을 쓰는 delivery 목록이 생기면 코드를 새로 둔다.
- 저장은 delivery 전용 테이블 `shipping_policy_history`(교체 전 · 후 금액 · 버전 칸) + `shipping_policy_history_area`(구간 스냅숏, 쪽 `BEFORE` · `AFTER`)다.
  JSON 스냅숏 한 칸이 아니라 행으로 둔 이유 — 금액 · 통화 짝과 우편번호 형식을 정책 테이블과 같은 check 제약으로 막고, 스냅숏 테스트 · `validate` 가 모양을 대조하게 하려고다
  (저장소에 JSON 컬럼 선례가 없고, 직렬화 호환을 따로 관리하지 않아도 된다). 조회는 목록 1 + 건수 1 + 그 페이지 이력의 구간 in 절 1 이다.
- **이 전용 테이블이 교체 행위 감사의 정본이다** (`security-guide.md` §11-4 — DB 에 업무 이력이 있으면 그것이 감사의 정본). #163 결정(C′)으로 교체마다
  `admin.audit` 줄도 한 줄 함께 남긴다(검색 색인, #163 PR-D). 감사를 위해 다른 테이블을 더하지 않는다.
- **해외 정책(#22) 이력은 아직 남기지 않는다.** 이력 테이블에 범위(`scope`) 칸과 `(scope, id)` 인덱스를 둬 같은 테이블에 넣을 수 있게 했지만, 국가 그룹 · 무게 구간
  스냅숏 설계와 해외용 조회 API 는 해외 이력을 더할 때 정한다.

## 7. 비동기 작업

리포트 · 정산 대사 · 집계 · AI 생성 · 엑셀 일괄 등록처럼 오래 걸리는 어드민 작업은 operations-service 의 작업 엔진에 맡긴다 (`architecture-guide.md` §10, #212).

- 제출은 각 기능 API 다 — `POST {resource}` → `202 Accepted` + `jobId`. 기능 Facade 가 작업을 등록한다(같은 서비스면 `JobRegistrationProcessor`).
  같은 요청이 진행 중이면 멱등 키(`dedupKey`, 종류마다 따로)로 기존 `jobId` 를 돌려준다. **범용 등록 API 는 두지 않는다.**
- #217처럼 기능 API와 작업 엔진이 다른 서비스이면 기능 전용 internal 등록만 둔다. product 초안을 먼저 커밋한 뒤 operations의
  draft ID 영수증을 등록·재생하고, job ID 결합을 확인해야 202로 답한다([AI 사이즈표 계약](ai-size-chart-guide.md)).
  AI 상품 초안(#359)도 같은 모양이고 영수증 키가 (draft ID, 회차)다(§7-3).
- 상태 조회 · 취소는 어드민 작업 API 하나로 한다 — `GET /api/v1/admin/jobs` · `GET /api/v1/admin/jobs/{jobId}` · `POST /api/v1/admin/jobs/{jobId}/cancel`
  (ADMIN, operations-service). 계약은 아래 §7-1.
- 작업 실패는 `200 OK` + `status=FAILED` + `errorCode/errorMessage` 로 답한다 (HTTP 5xx 가 아니다).
- 워커는 `@Async` 가 아니라 엔진의 전용 실행기 · 폴러가 돈다 — 기능은 domain `JobHandler` 만 구현한다(`architecture-guide.md` §10).
- 고객이 자기 작업을 보는 API(본인 작업만, 남의 jobId 는 404)는 필요한 기능이 생길 때 그 기능 서비스에 둔다.

### 7-1. 어드민 작업 API (operations-service, #212 PR-C)

목록 · 상세 · 결과 다운로드는 `AdminAuthority.REPORT_READ`(ADMIN · OWNER · MANAGER), 취소는 `REPORT_MANAGE`(ADMIN · OWNER)다(`security-guide.md` §3-1). 게이트웨이 라우트는 `ServiceRoute.OPERATIONS`(`/api/v1/admin/jobs/**`).

| API | 응답 | 오류 |
|-----|------|------|
| `GET /api/v1/admin/jobs?status=&type=&page=&size=` | `PageResponse<{jobId, type, typeName, status, progressPercent, progressMessage, notice, cancellable, requestedAt, finishedAt}>` — 아이디 내림차순(등록 최신순) 고정 | 400 `JOB_101`(page) · `102`(size 1~100) · `103`(type `[A-Z0-9_]{1,64}`) · `198`(없는 status · 형식) |
| `GET /api/v1/admin/jobs/{jobId}` | 목록 칸 + 검증된 성공 매출 리포트의 선택적 `salesReportId`(문자열) | 404 `JOB_001`, 400 `JOB_104`(양수) · `198` |
| `POST /api/v1/admin/jobs/{jobId}/cancel` | 목록 항목과 같은 칸. QUEUED 는 바로 `CANCELLED`, RUNNING 은 상태 그대로 취소 요청 안내 문구가 붙고 `cancellable=false`(멱등) | 404 `JOB_001`, 409 `JOB_022`(이미 끝남) · `JOB_021`(워커와 계속 겹침 — 다시 시도) |
| `POST /api/v1/admin/jobs/{jobId}/result-download` | `Response<{url,expiresAt,fileName,contentType,sizeBytes}>`, `Cache-Control: no-store` — 성공한 현재 시도의 비공개 결과에 최대 60초 서명 | 404 `JOB_001`(작업) · `JOB_004`(결과 없음), 410 `JOB_023`(보관 만료), 409 `JOB_021`(경합), 503 `JOB_501`(저장소) |

- **재주문 설명 작업은 요청자 전용(#815 P2b)** — `REORDER_EXPLANATION`만 인증된 운영자 본인이 요청한 행을 조회한다. 목록과 총건수에 같은 요청자 조건을 적용한 뒤 페이지를 정한다.
  다른 운영자의 작업과 요청자가 없는 작업은 상세·취소·결과 다운로드에서 404 `JOB_001`이다.
  목록·상세·다운로드는 기존 `REPORT_READ`와 종류별 읽기 권한도 확인한다. 취소는 `REPORT_MANAGE`와 요청자 일치를 확인한다.
  작업 등록·실행은 후속 단계다.
- **운영자 칸만 낸다(§2-8, #305)** — 작업 이름(`typeName`, 핸들러의 `displayName`, 없으면 종류 코드) · 상태 `{code, name, description}` · 진행률 · 진행 문구 ·
  안내 문구(`notice`) · 취소 가능 여부 · 요청 시각(행의 생성 시각) · 끝난 시각. 시도 · 우선순위 · 멱등 키 · 입력 · 결과 원문 · 오류 코드 · 오류 원문 · 워커 · 요청자 · 취소자 아이디는 내리지 않는다.
- 안내 문구 — 실패면 핸들러 `failureNotice(errorCode)` → 엔진 공통 문구(실행 시간 초과 · 결과 과대 · 일시 오류) → 일반 문구 순, 재시도를 기다리는 대기면 "잠시 뒤 다시 시도",
  취소를 요청한 대기 · 실행이면 "취소를 요청했습니다". 성공 · 취소로 끝났으면 없다(null). 결과 파일은 별도 `POST /{jobId}/result-download`로 발급한다. 목록·상세에 서명 URL을 저장하지 않는다.
- 아이디는 문자열, 시각은 UTC ISO 다. 조회는 운영자 칸만 읽는 읽기 모델(`JobSummaryQueryResult`)로 한다.
- `salesReportId`는 상세 조회의 가시성과 종류별 읽기 권한을 통과한 `SALES_REPORT/SUCCEEDED` 작업에만 있다. 확정 성공 결과의 양의 식별자가 저장 리포트의 아이디이고
  그 리포트가 조회한 작업에 속할 때 반환한다. 결과가 누락되거나 형식이 틀리거나 저장 리포트를 확인할 수 없으면 생략한다. FE는 이 값으로 리포트 상세를 연결한다.
- 상태 · 종류는 `application/model` 의 `JobStatusFilter` · 문자열로 받는다(H1). 상태 조건의 유무에 따라 JPQL을 고른다 — 종류 조건은 `idx_job_type_id` 를 그대로 타고,
  상태 조건은 상태 선두 인덱스로 거른 뒤 정렬한다(어드민 전용). 이 비용은 끝난 작업을 90일 뒤 지우는 보존 정리(`JOB_RETENTION_CLEANUP`, #212 PR-D)를 전제로 한다 —
  그 전까지는 끝난 작업이 쌓이므로, 정리 없이 행이 크게 늘면 `(status, id)` 인덱스를 검토한다.
- 그 밖의 요청 검증 실패(메시지에 코드가 없는 제약)는 400 `JOB_100` 이다.
- 취소는 `JobAdminFacade` 가 `JobRunProcessor.requestCancel` 을 시도마다 새 트랜잭션으로 부른다 — 워커의 가져가기 · 종료와 겹쳐 버전에서 지면 다시 읽어 최대 3번 시도한다.
  취소한 어드민은 access 토큰의 memberId 다. 성공 · 실패 모두 감사 로그 `action=JOB_CANCEL target=job:<id>` 를 남긴다(`security-guide.md` §11-4).

- 결과 다운로드는 ADMIN 토큰의 memberId로 성공·실패를 감사한다(`JOB_RESULT_DOWNLOAD`). URL·키·내용은 로그에 남기지 않는다.
  TTL은 설정·스토리지 TTL·보관 잔여 시간의 최솟값(정수 초 내림)이며 1초 미만은 만료다. HEAD 정합성·서명 후 상태를 재검증한다.
  FE는 클릭 때마다 발급받아 즉시 사용하고 URL을 저장·분석 도구에 전달하지 않는다. 보관·정리·운영 전제는 [job-result-storage-guide.md](job-result-storage-guide.md).

### 7-2. 어드민 알림 센터 (operations-service, #213)

모두 `AdminAuthority.OPERATOR`(운영자 역할 전체 — 본인 수신함)다(`security-guide.md` §3-1). 게이트웨이 라우트는 `ServiceRoute.OPERATIONS`(`/api/v1/admin/notifications/**`).
알림은 요청한 어드민 것만 보인다. 다른 관리자 알림 아이디는 404(`NOTIFICATION_001`)다.

| API | 응답 | 오류 |
|-----|------|------|
| `GET /api/v1/admin/notifications?page=&size=` | `PageResponse<{notificationId, kind, severity, title, linkPath, read, createdAt}>` — 아이디 내림차순 | 400 `NOTIFICATION_101`(page) · `102`(size 1~100) · `100` |
| `GET /api/v1/admin/notifications/unread-count` | `{count}` — 읽지 않은 수 | — |
| `POST /api/v1/admin/notifications/{notificationId}/read` | 목록 항목과 같다. 이미 읽었으면 그대로(멱등) | 404 `NOTIFICATION_001`, 400 `NOTIFICATION_103`(양수) · `198`, 409 `NOTIFICATION_020`(구버전 merge 충돌. 새 읽음 경로는 버전 조건 검사 없음) |
| `POST /api/v1/admin/notifications/read-all` | `{count}` — 처리 뒤 읽지 않은 수(0) | — |
| `GET /api/v1/admin/notifications/stream` | `text/event-stream`. 이벤트 이름 `notification`, data 는 목록 항목과 같은 JSON(봉투 없음). 알림이 없어도 5초마다 주석(`: heartbeat`)을 보낸다 — 게이트웨이 response-timeout(10초) 동안 바이트가 없으면 연결이 끊긴다. 끊기면 목록으로 따라잡는다 | 무토큰 401 · CUSTOMER 403 |

- 종류 · 심각도는 `{code, name, description}` 다. 제목 · 링크에 고객 개인정보 원문을 넣지 않는다. `linkPath` 는 어드민 화면 경로(`/admin/jobs/{jobId}` 처럼 `/` 로 시작)이거나 null 이다.
- 작업이 끝나면(#212 종료 이벤트) 요청한 어드민에게 알림 한 건이 생긴다. 같은 작업 · 같은 종류의 재전달은 새 행을 만들지 않는다. 요청자가 없는 시스템 작업은 알림을 만들지 않는다.
  예외로 정기 매출 리포트는 `REPORT_READY`(리포트 준비) 알림을 대표 관리자 전원에게 남긴다 — 링크 `/admin/reports/sales/{reportId}` (sales-report.md §7-5).
- 다른 기능의 Facade 는 `NotificationRecordProcessor.record(NotificationRequest)` 만 부른다. 보존(기본 90일)이 지난 행은 스케줄러가 지운다.
- 단건·모두 읽음은 그 어드민의 읽지 않은 행만 조건부 UPDATE로 처리한다(`read_at` · `updated_at` · 호환 버전 증가).
  단건은 도메인 `markRead` 판정 뒤 ID·수신자·미읽음 조건으로 갱신하고 DB 결과를 재조회한다. 경합해도 최초 저장된 읽음 시각을 유지한다.
  타인·없는 알림은 404이며, 구버전과 혼합 배포 중 오래된 merge를 막기 위해 version 컬럼은 유지한다(#510).
- 아이디는 문자열, 시각은 UTC ISO 다.

### 7-3. AI 상품 초안 생성 작업 (operations-service, #359 PR-2b)

product AI 상품 초안(§2-14)의 생성 실행이다. 컨텍스트는 `domainlayer/productdraftgeneration`, 작업 종류는 `PRODUCT_DRAFT_GENERATE`
(`ProductDraftGenerationJobProcessor`, 읽기 권한 `CATALOG_READ`, 시도 상한 2 · 인스턴스당 동시 1 — #359 D9)다. 진행 문구 · 실패 안내는 한국어 운영자 문구다.

- **단계** — 2b-1 은 핸들러 · product 입력 Feign · AI 호출, 2b-2 는 product 전용 등록 · 결과 조회 internal 과 (초안, 회차) 영수증이다(아래 "등록 · 결과 조회 internal").
  product 쪽 등록 연결 · 상태 전이 · 결과 반영 · 재생성 3회 · 동시 3건은 PR-3 이다. **product 가 아직 부르지 않고 플래그도 기본 닫힘이라 이 단계만으로는 작업이 생기지 않는다.**
- **payload** — `{"draftId": <양수>}` 하나다(다른 칸이 있으면 `PRODUCT_DRAFT_INVALID_DATA`). payload 에는 입력 해시 · 회차를 두지 않는다 — 초안 사실은 만든 뒤 바뀌지 않고, 이미지는
  product 가 키 · ETag 를 고정해 바뀌면 410 `PRODUCT_DRAFT_044` 로 알린다. 해시 · 회차는 등록 영수증에만 둔다(재요청이 같은 입력인지 대조하는 용도).
- **실행** — product `GET /internal/v1/product-drafts/{draftId}/generation-input` → (이미지가 있으면) 순번마다 `GET …/generation-images/{index}` → AI(`ai.features.product-draft`)
  → 출력 검증 → 결과 JSON. DB 에 쓰지 않는다. 앞뒤로 checkpoint(5 · 15 · 20 · 장마다 20~34 · 35 · 85 · 100)를 둬 취소 · lease 상실 · 실행 시간 초과를
  그 자리에서 받는다 — 이미지는 한 장을 받아 검증하고 checkpoint 를 지난 뒤에 다음 장을 읽는다.
  Feign 은 contextId `productDraftGenerationInputClient`(서비스 토큰, 읽기 10초 — 장당 5MiB), 서킷은 product 호출 공용 `product-service` 다.
- **이미지 상한** — 8장 · 장당 5MiB · 원본 합계 **20MiB**(검증 Processor 자체 상수, ai-core `AiImage` 와 같은지는 AI 어댑터 테스트가 본다).
  1. **메타데이터로 먼저 막는다** — 바이트를 받기 전에 생성 입력의 장수 · 장당 `byteLength` · 합계를 본다([ai-provider-guide.md](ai-provider-guide.md)).
  2. **받는 바이트는 장마다 상한까지만 읽는다** — 어댑터가 원시 응답의 `Content-Length` 가 없거나 고정 `byteLength` 와 다르면 본문을 읽지 않고,
     `Content-Type` 이 계약(`application/octet-stream`) 또는 고정 형식이 아니면 바뀐 이미지다. 본문은 `byteLength + 1` 바이트까지만 읽어 길면 바로 끊는다.
     오류 응답 본문도 4KiB 까지만 읽는다.
  3. **장마다 바로 검증한다** — 순번 · 크기 · magic bytes 가 고정 값과 다르면 바뀐 이미지, 받은 누적이 20MiB 를 넘으면 `IMAGES_TOO_LARGE` 로 남은 장을 읽지 않는다.
     AI 요청의 이미지 형식은 응답 헤더가 아니라 magic bytes 로 확인한 고정 메타데이터 형식이다.
- **결과 JSON**(`job.result_json`, 32KiB 이하, 파일 없음) — product 가 읽어 초안에 반영한다(PR-3). 운영자 입력 사실은 다시 싣지 않는다(정본은 product 초안).

  ```json
  {"suggestion":{"name":"…","description":"…","searchTags":["…"],"seoTitle":"…","seoDescription":"…","imageAlts":[{"index":0,"altText":"…"}]},
   "unconfirmedFacts":["MATERIALS","CARE_NOTES","MEASUREMENTS","ORIGIN","CERTIFICATIONS"],
   "warnings":[{"code":"MUST_INCLUDE_MISSING","index":0},{"code":"MUST_AVOID_USED","index":1}]}
  ```

  `unconfirmedFacts` 는 운영자가 넣지 않은 사실(소재 · 세탁 · 치수 · 원산지 · 인증)이고 서버가 계산한다 — AI 출력에는 이 칸들이 없어 이미지로 채워질 수 없다.
  `warnings[].index` 는 `mustInclude`(상품명 · 설명에 없음) · `mustAvoid`(어느 칸에든 있음) 목록의 순번이고 문구를 다시 싣지 않는다.
  출력 상한: 상품명 100 · 설명 4000(개행만) · 태그 20개 × 30(대소문자 무시 중복 제거) · SEO 제목 70 · 설명 160 · 대체 텍스트 이미지마다 정확히 하나 × 200.
  제어 · 방향 제어 · 태그 문자, 링크(`://` · `www.` 로 시작하는 토큰), 꺾쇠(`<` · `>`)가 든 출력은 거절한다(`PRODUCT_DRAFT_INVALID_DATA`).
  이메일 · 전화번호 모양은 여기서 막지 않는다 — **PR-3 에서 product 가 초안에 반영할 때 product sanitize 를 반드시 거친다.**
- **실패 코드**(작업 `errorCode`, 어드민 작업 API 는 `failureNotice` 문구만 보인다)

  | 코드 | 재시도 | 사유 |
  |------|--------|------|
  | `PRODUCT_DRAFT_INPUT_UNAVAILABLE` | O | product 5xx(`501` 포함) · 타임아웃 · 전송 실패 · 디코딩 실패 · 이미지 본문을 읽다 끊김 · 서킷 열림 |
  | `PRODUCT_DRAFT_AI_FAILED` | ai-core 사유대로 | AI 호출 실패(`BUSY` · `RATE_LIMITED` · `UNAVAILABLE` · `METERING_FAILED` 만 재시도) |
  | `PRODUCT_DRAFT_IMAGE_CHANGED` | X | product 410 `044`, 또는 응답 `Content-Length` · `Content-Type` · 본문 길이 · magic bytes 가 고정 값과 다름 |
  | `PRODUCT_DRAFT_INPUT_EXPIRED` | X | product 409 `022` |
  | `PRODUCT_DRAFT_INPUT_REJECTED` | X | 그 밖의 product 4xx — `001` · `040` · `041` · `042` · `043` · `045` · 인가 · 읽을 수 없는 오류 본문 |
  | `PRODUCT_DRAFT_INPUT_INVALID` | X | 2xx 인데 봉투 · 본문이 계약 밖 |
  | `PRODUCT_DRAFT_INPUT_MISMATCH` | X | 응답 초안 아이디가 payload 와 다름 |
  | `PRODUCT_DRAFT_IMAGES_TOO_LARGE` | X | 이미지 원본 합계가 20MiB 초과(메타데이터 합계 또는 받은 누적) |
  | `PRODUCT_DRAFT_AI_BUDGET_EXCEEDED` | X | AI 월 사용 한도 초과(보내지 않음) |
  | `PRODUCT_DRAFT_AI_INVALID` | X | AI 요청을 만들 수 없음 |
  | `PRODUCT_DRAFT_INVALID_DATA` | X | payload · 생성 입력 · AI 출력이 계약 밖 — 같은 입력의 두 번째 유료 호출을 막으려 재시도하지 않는다 |

- **PR-3 할 일** — product 등록 검증에 같은 이미지 원본 합계 상한(20MiB)을 둬 운영자가 생성 전에 알게 한다. 결과의 `unconfirmedFacts` · `warnings` 를 초안 응답에
  운영자 언어(`{code, name, description}`)로 옮긴다. `PRODUCT_DRAFT_IMAGE_CHANGED` · `INPUT_EXPIRED` 는 "새 초안을 만들라" 로 안내한다.

#### 등록 · 결과 조회 internal (#359 PR-2b-2)

product 전용이다(`ProductDraftGenerationInternalController`, `@Hidden`, `@PreAuthorize("hasAuthority('SERVICE_product-service')")`). 범용 작업 등록 API 가 아니다.
그 밖의 서비스 토큰은 403, 토큰 없음 · 사용자 토큰 · 다른 audience 는 401 이다. 모든 응답은 공통 봉투 · `Cache-Control: no-store` 다.
선례는 AI 사이즈표 등록(#217, [ai-size-chart-guide.md](ai-size-chart-guide.md))이고 다른 점은 영수증 키에 회차가 있다는 것이다.

| API | 입력 | 응답 dataBody |
|---|---|---|
| `POST /internal/v1/product-draft-generation-jobs` → 202 | `{draftId, generationNo(1~3), inputHash(소문자 hex 64자), actorMemberId, expiresAt}` | `{draftId, generationNo, jobId, inputHash}` |
| `GET /internal/v1/product-draft-generation-jobs/{jobId}/result` → 200 | — | `{draftId, generationNo, jobId, inputHash, status, failureCode, resultJson}` |

- **영수증** `operations.product_draft_generation_receipt` — PK `(draft_id, generation_no)`, `job_id` UNIQUE, `generation_no between 1 and 3` CHECK. insert 만 하고 고치지 않는다.
  회차는 product 가 매기고 operations 는 1~3 만 받는다(DTO 검증 · 도메인 record · DB CHECK).
  작업 · outbox(실행 신호) · 영수증을 한 트랜잭션으로 저장한다. Facade 는 감싸는 트랜잭션 없이 `REQUIRES_NEW` · `READ_COMMITTED` · 5초 템플릿을 쓴다.
- **멱등 키** `product-draft:{draftId}:{generationNo}` — 회차를 넣어 다음 회차가 이전 회차의 활성 작업을 받지 않게 한다. payload 는 위 `{draftId}` 그대로다.
- **같은 (draftId, generationNo) 재요청** — hash · 요청자 · `expiresAt`(마이크로초로 맞춘 값)이 모두 같으면 기존 영수증을 재생한다(작업을 새로 만들지 않는다).
  하나라도 다르면 409 `PRODUCT_DRAFT_GENERATION_002`. 재생은 만료 · 플래그와 무관하다 — 작업이 끝났거나 초안이 만료된 뒤에도 같은 답이다.
- **동시 등록** — 진 쪽은 작업 · outbox · 영수증을 모두 롤백한 뒤 새 읽기 트랜잭션에서 이긴 영수증과 대조한다 — 같으면 재생, hash · 요청자 · 만료가 다르면 409 `002`,
  이긴 영수증이 없으면 503 `501` 이다. 진 쪽이 영수증 없음을 읽은 뒤 이긴 쪽이 커밋해 엔진이 이긴 쪽의 활성 작업을 돌려줘도(`created=false`) 같다 —
  그 작업과 결합되지 않으면(요청자 등) 영수증을 붙이지 않고 내부 경합 예외로 롤백한 뒤 같은 대조를 한다. 바인딩 검증은 늘 하므로 남의 작업에 영수증이 붙지 않는다.
- **신규 등록** — `expiresAt` 이 지금 이전이거나 같으면 409 `005`. 플래그 `operations.product-draft-generation.enabled`(`PRODUCT_DRAFT_GENERATION_ENABLED`, 기본 false)가
  닫혀 있으면 503 `501` — 신규 등록만 막고 재생 · 결과 조회는 유지한다.
- **결과** — `status` 는 `PENDING`(QUEUED · RUNNING) · `SUCCEEDED` · `FAILED` · `CANCELLED`. 작업의 종류 · 요청자 · payload 의 `draftId` 가 영수증과 다르면 502 `503` 이다.
  - `resultJson` 은 `SUCCEEDED` 일 때만 위 결과 JSON 객체 문자열이고(UTF-8 32KiB 이하, 객체가 아니거나 깨졌으면 `503`), 그 밖에는 null 이다.
  - `failureCode` 는 `FAILED` 일 때만 낸다. 위 실패 코드 표의 코드와 엔진 코드(`LEASE_EXPIRED` · `RUN_TIMEOUT` · `HANDLER_ERROR` · `RESULT_TOO_LARGE`)만 그대로 넘기고, 그 밖은 `GENERATION_FAILED` 다.
    사이즈표는 핸들러 코드를 `GENERATION_FAILED` 로 접지만, 상품 초안은 product 가 "새 초안을 만들라" 와 "다시 시도" 를 가려 안내해야 해서 고정 코드를 넘긴다.
  - 프롬프트 · AI 원문 · 토큰 · 비용 · 원래 payload · 파서 진단은 응답에 싣지 않는다.
  - 작업 행이 없거나 성공 결과가 비었으면 410 `010` 이다.

| 코드 | HTTP | 의미 |
|---|---|---|
| `PRODUCT_DRAFT_GENERATION_001` | 404 | 그 작업 아이디의 영수증이 없다 |
| `PRODUCT_DRAFT_GENERATION_002` | 409 | 같은 (초안, 회차) 영수증과 hash · 요청자 · 만료 시각이 다르다 |
| `PRODUCT_DRAFT_GENERATION_005` | 409 | 만료된 초안의 신규 등록 |
| `PRODUCT_DRAFT_GENERATION_010` | 410 | 작업 행 · 성공 결과가 없다(보관 만료) |
| `PRODUCT_DRAFT_GENERATION_100` | 400 | 깨진 JSON · 타입 불일치 폴백 |
| `PRODUCT_DRAFT_GENERATION_101` · `111` · `121` · `131` · `141` · `151` | 400 | draftId · generationNo · inputHash · actorMemberId · expiresAt · 경로 jobId |
| `PRODUCT_DRAFT_GENERATION_501` | 503 | 등록 불가(플래그 닫힘 · DB 실패 · 이긴 영수증 없음) |
| `PRODUCT_DRAFT_GENERATION_502` | 503 | 결과 조회 DB 실패 |
| `PRODUCT_DRAFT_GENERATION_503` | 502 | 작업이 영수증과 결합되지 않거나 결과 JSON 이 계약 밖 |

접두어 `PRODUCT_DRAFT_GENERATION_` 은 product 의 `PRODUCT_DRAFT_0xx` · 핸들러 실패 코드(`PRODUCT_DRAFT_INPUT_*` 등, 숫자 없음)와 겹치지 않는다.

#### #359 PR-2b-2 운영 DDL

엔티티 전체 PostgreSQL 17 생성 스냅숏은 `service/operations-service/src/test/resources/ddl/operations-schema.sql` 이다. 새 테이블 하나만 만든다.
운영자가 DDL 적용 계정으로 직접 적용하고, 적용 뒤 배포한다. 플래그는 product 연결(PR-3) 전까지 닫아 둔다.

```sql
set client_encoding = 'UTF8';
begin;

create table operations.product_draft_generation_receipt (
    draft_id bigint not null,
    generation_no integer not null,
    expires_at timestamp(6) with time zone not null,
    input_hash varchar(64) not null,
    job_id bigint not null,
    requested_by_member_id bigint not null,
    primary key (draft_id, generation_no),
    constraint uk_product_draft_generation_receipt_job_id unique (job_id),
    constraint ck_product_draft_generation_receipt_generation_no check (generation_no between 1 and 3)
);

comment on table operations.product_draft_generation_receipt is
    '상품 초안 생성 등록 영수증';

comment on column operations.product_draft_generation_receipt.draft_id is
    '초안 식별자 (외부 FK: product-service product_draft.id)';

comment on column operations.product_draft_generation_receipt.generation_no is
    '생성 회차 (1~3)';

comment on column operations.product_draft_generation_receipt.expires_at is
    '초안 만료 시각';

comment on column operations.product_draft_generation_receipt.input_hash is
    '정규화한 입력 SHA-256';

comment on column operations.product_draft_generation_receipt.job_id is
    '작업 식별자 (FK: operations.job.id)';

comment on column operations.product_draft_generation_receipt.requested_by_member_id is
    '요청자 식별자 (외부 FK: auth-service member.id)';

commit;
```

### 7-4. 어드민 매출 리포트 (operations-service, #220 PR3b)

만들기 요청은 `AdminAuthority.REPORT_MANAGE`(ADMIN · OWNER), 목록 · 상세 · 정기 리포트 관측은 `REPORT_READ`(ADMIN · OWNER · MANAGER)다. 만들기는 작업 엔진(`SALES_REPORT`)에 맡기고 202 로 답한다 —
진행은 7-1 작업 API 로 본다. 정의 · 기간 규칙 · 계산 · 알림은 [sales-report.md](sales-report.md) §7. 게이트웨이 라우트 `/api/v1/admin/reports/**` 는 `ServiceRoute.OPERATIONS` 로 연결한다.

| API | 응답 | 오류 |
|-----|------|------|
| `POST /api/v1/admin/reports/sales?period=&date=` (헤더 `Idempotency-Key` 16~80자) | 202 `{jobId, periodType, startDate, endDate}`, `Cache-Control: no-store` — date 가 없으면 어제 · 지난주(월~일) · 지난달, 있으면 그 날짜가 속한 기간. 같은 키의 진행 중 작업이 있으면 그 작업 | 400 `SALES_REPORT_002`(끝나지 않은 기간) · `103`(키 형식) · `198`(없는 period · 날짜 형식) · `199`(period · 키 없음), 409 `003`(같은 키 다른 기간) · `004`(동시 등록 경합 — 다시 시도), 503 `501`(기능 꺼짐) · `502` |
| `GET /api/v1/admin/reports/sales?periodType=&page=&size=` | `PageResponse<{reportId, periodType, startDate, endDate, source, jobId, definitionVersion, generatedAt}>` — 아이디 내림차순(만든 순서), 리포트 내용 없음 | 400 `SALES_REPORT_101`(page) · `102`(size 1~100) · `198`(없는 periodType) |
| `GET /api/v1/admin/reports/sales/{reportId}` | 목록 항목 칸 + `notices`(안내 문구) + `result`(만들 때 저장한 리포트 JSON 그대로) | 404 `SALES_REPORT_001`, 400 `SALES_REPORT_104`(양수) · `198` |
| `GET /api/v1/admin/reports/sales/scheduled-observation?period=&date=` | 200 `{periodType, startDate, endDate, status, reportId, jobId, sourceFailureDate}`, `Cache-Control: no-store`. 기간과 상태 근거는 [정기 리포트 관측](sales-report.md#정기-리포트-관측-220)을 따른다. | 400 `SALES_REPORT_002`(끝나지 않은 기간) · `198`(기간 · 날짜 형식) · `199`(period 없음) |

- `periodType` · `source` 는 `{code, name, description}` 다. 아이디는 문자열, 날짜는 매장 시간대 `yyyy-MM-dd`, 시각은 UTC ISO 다.
- `result` 금액은 최소 화폐 단위 정수(KRW 원 · USD 센트)이고 통화를 섞지 않는다. 비율 · 증감률은 소수 넷째 자리 숫자(0.1234 = 12.34%)이고 분모가 0 이면 null 이다.
  주문번호 · 고객 정보는 없다. FE 는 `notices` 를 리포트와 함께 보여 준다.
- 저장 정의 v2의 통화별 `dailyNetSales`는 `{date, netAmount}` 배열이다. 날짜 오름차순이며 해당 통화의 일별 순매출 요약이 있는 날만 담는다.
  저장 정의 v1에는 이 칸이 없다. 기본 OFF인 `operations.sales-report.daily-trend-enabled`에서 신규 저장은 v1을 사용한다.
  모든 어드민이 v1·v2를 읽는 것을 확인한 뒤 운영자가 켜면 이후 저장분만 v2로 생성된다.

- 상세의 선택 필드 `aiSummary`는 `{lines: string[]}`이다. 기존 `REPORT_READ` 범위에서 정확히 같은 저장 리포트의 성공 요약이 있을 때만 제공한다. 진행 중·부재·실패 시 생략한다. 국문 평문 3~5줄이며 `result`, `definitionVersion`, 목록·CSV 계약과 별도로 제공한다. 생성·비활성화·실패 동작은 [sales-report.md](sales-report.md#7-7-선택적-ai-요약-220)를 따른다.

### 7-5. 어드민 카페24 이관 작업 (operations-service, #19, #678)

`POST /api/v1/admin/jobs/cafe24-product-preflights`는 비공개 경로의 상품 CSV 한 개(`sourceId`) 또는 합성 상품·SKU CSV 두 개(`files.productSourceId`, `files.skuSourceId`)를 선택하고 `202 + jobId`를 반환한다. 두 형식 모두 `encoding`을 받는다. 등록에는 카탈로그 관리 권한과 공통 작업의 보고 조회 권한이 필요하다. 작업 목록에는 보고 조회·카탈로그 조회 권한을 모두 가진 호출자 본인의 사전 검증만 표시한다. 상세 및 결과 다운로드에도 동일한 권한과 최초 요청자 조건을 적용한다. 입력과 오류, 만료의 세부 계약은 [이관 가이드](migration-guide.md#8-어드민-상품-csv-사전-검증-작업)를 따른다.

`POST /api/v1/admin/jobs/cafe24-detail-image-transfers`는 `{"productId": "7301"}`을 받아 상세 이미지 취득 작업을 등록하고 `202`, `dataBody.jobId`, `Location: /api/v1/admin/jobs/{jobId}`를 반환한다. 권한은 사전 검증 등록과 같다(`ADMIN_CATALOG_MANAGE` 및 `ADMIN_REPORT_READ`). `Idempotency-Key`(16~80자)는 필수다.
활성 작업은 상품마다 하나다. 같은 요청자가 같은 키·상품으로 다시 보내면 활성 작업을 돌려주고, 키나 요청자가 다르면 409 `MIGRATION_018`이다. 종료 뒤에는 같은 키로도 새로 등록한다. 키의 범위는 상품별이라, 같은 키를 다른 상품에 쓰면 409가 아니라 별개의 작업이 등록된다. 기능이 꺼져 있으면 409 `MIGRATION_017`이다.
작업 목록·상세·결과 파일은 `ADMIN_REPORT_READ`와 `ADMIN_CATALOG_READ`를 가진 운영자 모두에게 보인다. 결과 형식과 실패 코드는 [이관 가이드 D5](migration-guide.md#d5-상세-이미지-취득-작업)에 있다.

`POST /api/v1/admin/jobs/cafe24-detail-image-applications`는 `{"transferJobId": "4611686018427387905", "sourceSha256s": ["<64자리>"], "privacyReviewed": true}`를 받아 그 취득 작업의 이미지 중 고른 것만 상품 본문에 반영하는 작업을 등록하고 같은 형식의 `202`를 반환한다. `Idempotency-Key`(16~80자)는 필수다.
권한은 `ADMIN_CATALOG_MANAGE`·`ADMIN_CATALOG_READ`·`ADMIN_REPORT_READ` 셋이다. 취득 작업을 볼 수 있는 운영자만 그 결과를 승인할 수 있다.
상품은 취득 결과에서 정해진다. 활성 작업은 상품마다 하나이고, 같은 요청자가 같은 키·취득 작업·이미지 목록으로 다시 보내면 그 작업을 돌려준다. 이미지의 순서는 보지 않는다. 같은 요청자가 같은 키로 같은 상품의 취득 작업이나 이미지 목록만 바꿔 보내면 409 `MIGRATION_032`, 키나 요청자가 다르면 409 `MIGRATION_024`다. 종료 뒤에는 같은 키로도 새로 등록한다. 키의 범위는 상품별이라, 같은 키를 다른 상품에 쓰면 별개의 작업이 등록된다. 성공한 취득 작업이 아니면 이유를 나누지 않고 404 `MIGRATION_021`, 준비된 이미지가 없으면 409 `MIGRATION_022`, 취득 결과를 승인 자료로 쓸 수 없으면 409 `MIGRATION_023`, 취득한 이미지의 보관 기간이 지났으면 410 `MIGRATION_030`, 기능이 꺼져 있으면 409 `MIGRATION_017`이다. `privacyReviewed`는 JSON `true`만 받는다. `false`·null·생략은 400 `MIGRATION_108`, 문자열이나 숫자는 400 `MIGRATION_100`이다.
`sourceSha256s`는 아래 확인 주소 응답의 `images[].sourceSha256` 중 반영할 것이다(1~60개). **없거나 비어 있으면 전부로 해석하지 않고 400 `MIGRATION_109`로 거절한다.** 60개를 넘으면 `MIGRATION_110`, 소문자 64자리 16진수가 아니면 `MIGRATION_111`, 중복이면 `MIGRATION_112`다. 취득에 실패했거나 다른 취득 작업의 이미지처럼 그 작업이 저장하지 않은 해시가 하나라도 있으면 409 `MIGRATION_033`이고 아무것도 등록하지 않는다. 고르지 않은 이미지는 공개하지 않고 본문의 원본 주소도 그대로 둔다.
목록·상세는 취득 작업과 같은 운영자에게 보이고 결과 파일은 없다. 결과와 실패 코드는 [이관 가이드 D5](migration-guide.md#d5-상세-이미지-반영-작업)에 있다.

`POST /api/v1/admin/jobs/cafe24-detail-image-transfers/{transferJobId}/image-views`는 성공한 취득 작업이 비공개로 저장한 이미지 전부의 확인 주소를 발급한다. 본문은 없다. 운영자는 이 주소의 이미지를 보고 반영할 것을 골라 위 반영 작업을 요청한다. 원본 외부 주소는 참고용이며 확인 대상은 이 주소의 이미지다.
권한은 취득 결과 파일 다운로드와 같은 `ADMIN_REPORT_READ`·`ADMIN_CATALOG_READ` 둘이다. 발급마다 감사 행위 `CAFE24_DETAIL_IMAGE_VIEW` 한 줄을 남기며 주소는 싣지 않는다.
응답은 `200`과 `Cache-Control: no-store`다. `images`는 취득 결과의 준비된 이미지와 같은 순서이고, `sourceSha256`으로 결과 파일의 항목과 맞춰 본다. 고른 이미지의 이 값을 반영 요청의 `sourceSha256s`에 싣는다.

```json
{
  "transferJobId": "4611686018427387905", "expiresAt": "2026-12-03T03:01:00Z",
  "images": [{"sourceSha256": "<64자리>", "contentType": "image/jpeg", "url": "<서명 주소>"}]
}
```

**주소는 60초 동안 유효한 접근 권한이다. 저장·로그·분석 도구에 넣지 않는다.** 일회용이 아니라 만료 전에는 누구나 다시 열 수 있다. 보관 기한이 60초보다 가까우면 그만큼 더 짧다. `expiresAt` 안에 열지 못한 이미지는 다시 발급받는다. 이미지 응답은 이미지 MIME, `Content-Disposition: attachment`, `Cache-Control: private, no-store`로 고정한다.
발급할 때는 서명만 하고 저장소를 부르지 않는다. 만료 규칙이 객체를 먼저 지웠다면 주소는 나오지만 이미지는 열리지 않는다.

| 상태 | 코드 | 조건 |
|---|---|---|
| 400 | `MIGRATION_107` · `MIGRATION_198` | 취득 작업 아이디가 1 미만 · 숫자가 아님 |
| 404 | `MIGRATION_021` | 성공한 취득 작업이 아님. 이유를 나누지 않는다 |
| 409 | `MIGRATION_017` · `MIGRATION_022` · `MIGRATION_023` | 기능 꺼짐 · 준비된 이미지 없음 · 취득 결과의 형식이 다름 |
| 410 | `MIGRATION_030` | 취득한 이미지의 보관 기간이 지남. 서명하지 않는다 |
| 503 | `MIGRATION_514` | 취득 결과를 읽지 못했거나 주소에 서명하지 못함 |

두 작업의 대상 상품과 결과는 전용 조회로 본다. 상태·진행·실패 안내는 공통 작업 상세가 보여 준다. 권한은 확인 주소와 같은 `ADMIN_REPORT_READ`·`ADMIN_CATALOG_READ` 둘이고, 기능이 꺼져 있어도 조회된다. 응답은 `Cache-Control: no-store`다.

- `GET /api/v1/admin/jobs/cafe24-detail-image-transfers/{transferJobId}` — `{"jobId": "4611686018427387905", "productId": "7301"}`
- `GET /api/v1/admin/jobs/cafe24-detail-image-applications/{applyJobId}` — 아래 형식

```json
{
  "jobId": "4611686018427387906", "productId": "7301", "transferJobId": "4611686018427387905", "approvedImages": 2,
  "outcome": {"code": "REPLACED", "name": "본문에 반영됨", "description": "<안내 문구>"}, "replacedImages": 2
}
```

`productId`·`transferJobId`·`approvedImages`(고른 이미지 수)는 등록할 때 정해져 작업 상태와 무관하게 내려간다. `outcome`과 `replacedImages`는 성공한 작업에만 있다. 알 수 없는 칸은 생략하며 조회는 실패하지 않는다. 없는 작업·다른 종류의 작업은 이유를 나누지 않고 404 `MIGRATION_034`, 숫자가 아닌 아이디는 400 `MIGRATION_198`이다.

| `outcome.code` | `replacedImages` | 뜻 |
|---|---|---|
| `REPLACED` | 마지막 실행이 본문에서 바꾼 이미지(원본 해시) 수. 수를 알 수 없으면 생략 | 고른 이미지 중 하나 이상이 바뀌었다. `approvedImages`보다 적으면 앞선 실행이 먼저 바꿨거나, 본문에 없었거나, 관리 이미지를 확인하지 못해 원본 주소가 남은 것이며 셋을 구분하지 못한다. 본문을 확인한다 |
| `NO_NEW_REPLACEMENT` | 0 | 성공했지만 이번에 새로 바꾼 이미지가 없다. 이미 반영됐거나 본문에서 그 이미지가 빠진 경우이며 둘을 구분하지 못한다. 본문을 확인한다 |
| `UNKNOWN` | 생략 | 저장된 결과를 읽지 못했다. 본문을 직접 확인한다 |

**0건은 실패가 아니지만 반영됐다는 뜻도 아니다.** 화면은 숫자만 보이지 않고 `outcome`의 이름과 설명을 함께 보인다.

어드민 화면(#1994)은 취득 등록·확인 주소 발급·반영 등록을 쓴다. 이미지 선택(`sourceSha256s`) 전송과 위 조회 값 표시는 FE의 다음 작업이고, 그 전까지 화면의 반영 등록은 400 `MIGRATION_109`로 거절된다(기능은 기본 꺼짐).

### 7-6. 어드민 운영 비서 탐지 결과 (operations-service, #224 P3-1)

운영 비서의 매출 문장 문의(`/api/v1/admin/assistant/sales-inquiries`)는 [operations-assistant.md](operations-assistant.md#매출-문장-문의)에,
탐지 결과 설명(`/api/v1/admin/assistant/finding-explanations`)은 [같은 문서](operations-assistant.md#탐지-결과-설명)에 있다. 설명 오류도 `ASSISTANT_FINDING_*` 코드를 쓴다(001 ~ 003 · 103 ~ 105 · 502 ~ 504).

운영 비서 정기 스캔이 찾은 업무 할 일(출고 지연 주문 · 미처리 반품 · 결제 결과 미확정)을 운영자가 목록으로 본다. 동작 · 숨김 규칙의 정본은 [operations-assistant.md](operations-assistant.md) "탐지 결과 조회"다.
권한은 URL 단계 `OPERATOR and (FULFILLMENT_READ or ORDER_READ or SETTLEMENT_READ)`(운영자 역할 ∧ 종류별 조회 권한 중 하나) + 유스케이스의 종류별 조회 권한 거름이다(`security-guide.md` §3-1).
게이트웨이는 정확 경로 GET 하나만 operations-service 로 보낸다.

| API | 응답 | 오류 |
|-----|------|------|
| `GET /api/v1/admin/assistant/findings?status=OPEN&type=&page=0&size=20` | `PageResponse<{findingId, type, status, severity, sourceId, linkPath, occurredAt, firstDetectedAt, lastSeenAt, resolvedAt}>` — 탐지 결과 행 생성순(최근 생성 먼저, 아이디 내림차순) 고정, `Cache-Control: no-store` | 400 `ASSISTANT_FINDING_100`(없는 status · 접두어 없는 검증) · `101`(page 범위 — page < 0 또는 page × size > 2147483647, 후자는 DB 를 읽지 않고 거절) · `102`(size 1~100) · `103`(type `[A-Z][A-Z0-9_]{0,47}`) · `198`(숫자 아닌 page · size), 503 `ASSISTANT_FINDING_501`(저장소 · 트랜잭션) |

- `status` 는 `OPEN`(기본) · `RESOLVED` · `EXPIRED`. `type` 은 종류 코드 문자열이고 생략할 수 있다 — `type=`(빈 값) · 공백뿐인 값은 생략과 같이 필터 없음이다.
  모르는 종류 · 권한 밖 종류 · (OPEN 에서) 꺼진 종류를 고르면 403 이 아니라 빈 페이지다(작업 목록 §7-1 과 같다).
- 보이는 종류 = 토큰 역할의 종류별 조회 권한(`OVERDUE_FULFILLMENT` → `FULFILLMENT_READ`, `UNRESOLVED_RETURN` → `ORDER_READ`, `REPEATED_CANCELLATION` → `ORDER_READ`,
  `HIGH_VALUE_ORDER` → `ORDER_READ`, `SHARED_SHIPPING_ADDRESS` → `ORDER_READ`, `PAYMENT_UNKNOWN_STUCK` · `PAYMENT_FAILURE_SPIKE` → `SETTLEMENT_READ`(ADMIN · OWNER 만)). `status=OPEN` 이면 켜진 종류(공통 스캔 플래그와
  종류 플래그 모두 켜짐)만 남긴다 — 꺼진 종류의 OPEN 은 닫히지 않고 남기 때문이다. `RESOLVED` · `EXPIRED` 이력은 꺼져도 권한만 맞으면 보인다. 보이는 종류가 없으면 DB 를 읽지 않는다.
- 정렬은 탐지 결과 행 생성순(최근 생성 먼저)이지 최신 탐지순이 아니다 — 닫혔다가 다시 열린 결과는 원래 자리에 남으므로 화면은 `firstDetectedAt`(이번 회차 첫 탐지 시각)을
  함께 보여 준다. `RESOLVED` · `EXPIRED` 도 닫힌 시각순이 아니다(`resolvedAt` 을 함께 보여 준다). 정렬 키를 바꾸려면 인덱스 DDL 을 함께 정한다.
- `type` · `status` · `severity` 는 `{code, name, description}` 다. `findingId` · `sourceId` 는 문자열이고 `sourceId` 는 미출고 · 고액 주문이면 주문 아이디, 같은 배송지 여러 계정이면 대표 주문 아이디, 미처리 반품이면 클레임 아이디,
  결제 결과 미확정이면 결제 아이디, 반복 취소 회원이면 회원 아이디다 — **결제 아이디는 PG 주문번호와 같은 값이라 FE 는 화면 표시 · 검색에만 쓰고 로그 · 분석 이벤트 · 외부 전송에 싣지 않는다.**
  회원 아이디도 같다(개인 식별자 — 화면 표시에만 쓴다). 결제 실패 급증이면 원천 행의 아이디가 아니라 **통화 고정 값**(KRW `1` · USD `2`)이다.
  `linkPath` 는 원천 상세 콘솔 경로(`/admin/orders/{orderId}` · `/admin/claims/{claimId}`, 알림 `linkPath` 와 같은 `/admin` 아래 형태)다. 결제 결과 미확정은 결제 상세 화면이 없어
  결제 목록 결과 미확정 필터 `/admin/payments?status=UNKNOWN` 고정이다(아이디를 경로에 넣지 않는다). `occurredAt` 은 결제 결과 미확정이면 마지막 승인 요청 시작 시각이다.
  `PAYMENT_UNKNOWN_STUCK` 의 `severity` 는 수동 검토면 `CRITICAL`, 기준 시간(기본 1시간)이 지난 그 밖의 UNKNOWN 이면 `WARNING` 이다. 이 종류는 알림이 없다.
  `REPEATED_CANCELLATION`(반복 취소 회원, #224 P3-2)은 최근 기간(기본 30일)에 서로 다른 주문 여러 건(기본 3건 이상)에서 결제 후 취소를 **접수한**(거절된 접수 포함) 회원이다.
  `severity` 는 늘 `WARNING`, `occurredAt` 은 마지막 취소 접수 시각(관측마다 갱신), `linkPath` 는 회원 필터 화면이 없어 취소 클레임 목록 `/admin/claims?type=CANCELLATION` 고정이다
  (회원 아이디를 경로에 넣지 않는다). 기준 아래로 내려가면 `RESOLVED` 다 — 회원이 무엇을 고쳤다는 뜻이 아니다.
  `HIGH_VALUE_ORDER`(고액 주문, #224)는 결제가 끝났고 아직 출고 전인데 결제 금액이 그 통화의 기준 이상인 주문이다. `severity` 는 늘 `WARNING`, `occurredAt` 은 주문 생성 시각,
  `linkPath` 는 주문 상세 `/admin/orders/{orderId}` 다. 출고 · 취소되면 `RESOLVED` 다. 금액은 내리지 않는다 — 주문 상세에서 본다.
  `SHARED_SHIPPING_ADDRESS`(같은 배송지 여러 계정, #224)는 최근 기간(기본 30일)에 서로 다른 계정 여러 개(기본 3개 이상)가 결제한 주문에 함께 쓴 배송지다. 가족 · 회사 · 기숙사도 걸리므로
  부정 거래 판정이 아니다. `severity` 는 늘 `WARNING`, `occurredAt` 은 그 배송지의 마지막 주문 생성 시각(관측마다 갱신), `linkPath` 는 대표 주문 상세 `/admin/orders/{orderId}` 다.
  배송지 · 계정 수 · 회원 아이디는 내리지 않는다. 대표 주문 상세에서도 받는 분 이름 · 연락처 · 상세 주소 · 배송 메모는 가려진 채 보인다.
  `PAYMENT_FAILURE_SPIKE`(결제 실패 급증, #224)는 최근 기간(기본 1시간)에 그 통화의 승인 실패가 기준(기본 실패 주문 10건 이상이고 실패율 50% 이상)에 이른 상태다. 고객 사유 거절도 세므로 PG 장애 판정이 아니다.
  `severity` 는 늘 `WARNING`, `occurredAt` 은 마지막 실패 시도의 승인 요청 시작 시각(관측마다 갱신), `linkPath` 는 결제 목록 실패 필터 `/admin/payments?status=FAILED` 고정이다.
  기준의 절반 아래로 내려가야 `RESOLVED` 다 — 열린 동안 기준보다 낮을 수 있다.
  건수 · 비율은 내리지 않는다.
- 단계 · 알린 단계 · 관측 수 · 버전 · 주문번호 · 고객 정보 · 금액은 내리지 않는다. 조회는 감사 로그를 남기지 않는다.

## 8. Swagger

- `@Tag` 는 고객/어드민을 나눠 단다: `@Tag(name = "상품")`, `@Tag(name = "[어드민] 상품 관리")`.
- 사유 코드처럼 문자열로 내리는 enum 값은 `@Schema(allowableValues = {...})` 로 허용값을 밝힌다.

## 어드민 상담 일별 지표 (#472)

`GET /api/v1/admin/support/metrics`는 `support-service`에서 기존 `CS_READ` 권한으로 제공한다. 서울 날짜 범위 `[from, to)`와 `groupBy=DAY`를 받아 저장된 일별 스냅숏을 보여준다. 날짜 행의 AI 응답 실패율 `aiResponse`는 스냅숏과 별개로 조회 시점에 operations 원장에서 읽으며 계약은 같은 절을 따른다. 재문의율 `recontact`(`DISABLED` · `OBSERVING` · `NO_ELIGIBLE_TERMINALS` · `OBSERVED`)도 스냅숏과 별개로 조회 시점에 관측 창이 끝난 날만 읽고, `recontactRate`는 `OBSERVED`일 때만 값이다. 비회원이라 관측 창을 덮지 못해 분모에서 뺀 수는 `recontact.excludedGuestTerminalCount`다. 기본 설정은 꺼짐(`DISABLED`)이며 자동 해결률 `automaticResolutionRate`는 날짜 행의 `automaticResolution.status`가 `OBSERVED`일 때만 값이고 그 밖에는 `null`이다(기본 설정은 `DISABLED`, #1783). 저장된 AI 비용 관측의 확인 시각인 `aiUsage.capturedAt`과 미집계·0건의 표시는 [어드민 일별 지표 조회 계약](support-conversation-guide.md#어드민-일별-지표-조회)을 따른다.

## 소셜 로그인 계약 (#5)

고객 공개 API이며 provider는 kakao 또는 naver다. 두 응답 모두 Cache-Control: no-store다.

| 메서드 · 경로 | 입력 | 응답 dataBody |
|---|---|---|
| GET /api/v1/auth/oauth/{provider}/authorize-url | provider | authorizeUrl · state · verifier |
| POST /api/v1/auth/oauth/{provider}/login | code · state · verifier · agreements(신규 가입만 필수) | 기존 AuthTokenResponse와 같은 accessToken · accessTokenExpiresIn · refreshToken · refreshTokenExpiresIn |

FE는 응답 state/verifier를 같은 탭 sessionStorage에 보관한 뒤 authorizeUrl로 이동한다.
콜백의 state와 보관한 state가 일치하는지 먼저 확인하고 code/state/verifier를 서버로 보낸다.
verifier는 인가 URL·쿼리·로그에 넣지 않는다. 완료/실패/거절 후 sessionStorage 값을 지운다.
state는 기본 5분이고 provider와 verifier가 모두 일치할 때만 원자 소비된다. 불일치는 소비하지 않는다.
소비 후 provider 오류·약관 누락·이메일 충돌·토큰 저장 장애 등이 나면 인가 URL부터 새로 시작한다.

최초 가입의 agreements는 기존 일반 가입과 같은 termsOfService=true · privacyPolicy=true · marketing=true/false다.
기존 identity 로그인은 agreements를 생략할 수 있다. provider+subject로만 식별하며 기존 이메일은 변경하지 않는다.
같은 이메일인 일반/관리자/다른 소셜 계정에는 자동 연결하지 않고 409 AUTH_002를 반환한다.
Kakao 신규 가입 이메일은 is_email_valid와 is_email_verified가 모두 true여야 한다.
Naver는 공식 email_verified 필드가 없으며 id로 식별하고 신규 가입에 email이 없으면 거절한다.
휴대폰은 자동 수집하지 않는다. 신규 비밀번호는 추측할 수 없는 임의 비밀의 BCrypt 해시만 저장하며 사용자에게 발급하지 않는다.
소셜로 처음 가입한 계정은 소셜 전용이다(#1894). 이메일 · 비밀번호 로그인과 비밀번호 재설정을 쓰지 않고, 가입한 소셜 하나만 쓴다 (`security-guide.md` §13).

| 오류 | HTTP | 의미 |
|---|---|---|
| AUTH_050 | 400 | 지원하지 않는 provider |
| AUTH_051 | 503 | 전체 또는 해당 제공자 비활성화 |
| AUTH_052 | 400 | state 만료·재사용·provider/verifier 불일치 |
| AUTH_053 | 400 | 제공자 인가 코드 거절 |
| AUTH_054 | 503 | 제공자 timeout·서킷 열림·응답 계약 오류 |
| AUTH_055 | 400 | 신규 가입에 사용할 수 있는 이메일 없음 |
| AUTH_056 | 400 | 신규 가입 필수 약관 없음 |
| AUTH_057 | 409 | 동일 identity 등록 경합 뒤 일치 계정을 찾지 못함. 로그인하는 동안 비밀번호 재설정으로 연결이 해제됐거나 회원 행을 5초 넘게 기다림(#1894). 토큰은 발급되지 않았으므로 인가부터 다시 시작한다 |
| AUTH_150/151/152 | 400 | code/state/verifier 요청 필드 검증 |
| AUTH_111/112/113 | 400 | 기존 약관 동의 요청 검증 |

## 기존 계정의 소셜 연결 · 해제 계약 (#355 · #1895, FE #356 · #1896)

네 API 모두 CUSTOMER access JWT가 필요하다. memberId는 JWT에서만 얻는다. ADMIN은 403, 미인증은 401이며 응답은 공통 봉투다.
성공 응답은 모두 `Cache-Control: no-store`다. provider는 `kakao` 또는 `naver`다.

| 메서드 · 경로 | JSON 입력 | 응답 dataBody |
|---|---|---|
| GET /api/v1/members/me/social-accounts | 없음 | `{"passwordEnabled":true,"providers":["kakao","naver"]}` (미연결은 빈 배열) |
| POST /api/v1/members/me/social-accounts/{provider}/authorize-url | `{"currentPassword":"현재 비밀번호"}` | authorizeUrl · state · verifier |
| POST /api/v1/members/me/social-accounts/{provider} | code · state · verifier | 목록 조회와 같은 모양(연결 후 상태) |
| POST /api/v1/members/me/social-accounts/{provider}/disconnection | `{"currentPassword":"현재 비밀번호"}` | `{"passwordEnabled":true,"providers":["naver"],"sessionsRevoked":true}` (해제한 뒤 남은 연결) |

`passwordEnabled` 는 비밀번호를 쓰는 계정인지다(#1894). `false` 면 간편 로그인 전용 계정이라 연결 시작 · 완료 · 해제가 409 `AUTH_070` 이다. FE는 이 값으로 연결 · 해제 버튼을 가린다.
providers는 화면 제어용 코드 목록으로 enum 메타데이터 응답의 예외다. FE가 고정 제공자 이름·아이콘을 매핑한다.
subject · 이메일 · provider 토큰 · memberId를 반환하지 않으며 새 로그인 토큰도 발급하지 않는다.
code는 공백 불가·2048자 이하, state/verifier는 base64url 43자다. currentPassword는 공백 불가이고 64자 초과도 같은 재인증 실패로 처리한다.

FE #356은 마이페이지에서 현재 비밀번호를 받아 연결용 authorize-url을 호출한다. 응답 state/verifier와 `purpose=LINK`, provider를
로그인용 저장소 항목과 구분해 같은 탭 sessionStorage에 보관한다. 기존 OAuth redirect-uri를 사용하되 콜백에서 저장한 목적에 따라
연결 완료 API로 분기하고 CUSTOMER JWT를 보낸다. 콜백 state와 저장한 state를 먼저 비교하며 verifier는 URL·로그에 넣지 않는다.
로그인/연결 콜백을 혼용하거나, 콜백 중 다른 계정으로 로그인하면 실패한다. 완료·실패·거절 후 해당 저장소 항목을 지운다.
state 소비 뒤 provider 실패·충돌·DB 타임아웃이 나면 비밀번호 재인증과 새 인가부터 다시 시작한다.
같은 회원의 같은 provider+subject 재연결은 **새 인가 증명**으로 보내면 200이고 중복 행을 만들지 않는다. 소비된 state의 재전송은 400이다.
같은 provider의 다른 subject 또는 다른 회원의 identity는 409이며 자동 이전·회원 병합·이메일 기반 연결은 제공하지 않는다.
연결은 기존 회원의 이메일·프로필·비밀번호·약관·주문 및 배송지 참조를 변경하지 않는다. 비밀번호 재설정은 연결을 모두 해제한다(#1894).

**해제 (#1895)** — 재인증 본문이 있어 DELETE 가 아니라 POST 다. `sessionsRevoked` 는 이번 요청이 연결을 지워 **현재 기기를 포함한 모든 로그인**을 끊었는지다.

- `true` — 모든 refresh 가 끊기고 새 토큰은 주지 않는다. 이미 받은 access 는 일반 API 에서 만료(기본 30분)까지 유효하지만 소셜 연결 · 해제에는 쓸 수 없다. 게이트웨이 고객 접속 차단(#1939, 기본 꺼짐)을 켜면 일반 API 도 바로 401 `SECURITY_004` 다. FE 는 바로 로그아웃을 부르고 로그인 화면으로 보낸다. 그대로 두면 access 가 만료될 때 갑자기 로그아웃된다.
- `false` — 연결돼 있지 않던 제공자다. 바뀐 로그인 수단이 없어 로그인을 그대로 둔다.
- 응답을 받지 못해 다시 보내면, 첫 요청이 성공한 경우 그 access 가 이미 폐기돼 401 `AUTH_011`(고객 접속 차단을 켰으면 `SECURITY_004`)이다. 재발급도 실패하므로 로그인으로 보내고, 로그인한 뒤 목록 조회로 결과를 확인한다.
- 소셜 로그인 기능이 꺼져 있어도 해제된다. `AUTH_051` 을 쓰지 않는다.
- 해제한 소셜로 바로 로그인하면 새 가입으로 다룬다. 소셜 계정의 이메일이 회원 이메일과 같으면 409 `AUTH_002` 이고, 다르면 별개의 소셜 전용 계정이 생겨 그 소셜을 원래 계정에 다시 연결할 수 없다(409 `AUTH_057`). 다시 쓰려면 비밀번호로 로그인한 뒤 연결하도록 안내한다.
- 카카오 · 네이버 쪽 "연결된 서비스" 목록에서는 지워지지 않는다.

| 오류 | HTTP | 의미 · FE 동작 |
|---|---|---|
| AUTH_058 | 400 | 현재 비밀번호 확인 실패. 원인을 구분하지 않는다 |
| AUTH_059 | 429 | 고정 창의 재인증 시도 한도 초과. 창 만료 후 재시도 (Retry-After는 제공하지 않음) |
| AUTH_060 | 503 | `auth.login-guard.enabled=false`여서 연결 시작 · 해제 차단. 서버 문구는 연결 시작 기준이라 해제 화면은 코드로 문구를 따로 둔다 |
| AUTH_013 | 503 | 재인증 계수·state·세션 폐기 시각 저장소 장애. 연결을 진행하지 않고, 해제는 연결을 그대로 둔다. 해제가 이 코드나 5xx 로 끝났어도 로그인은 이미 끊겼을 수 있다 |
| AUTH_011 | 401 | 비밀번호 재설정(#1879)이나 연결 해제(#1895) 전에 받은 access다. 고객 접속 차단(#1939)을 켰으면 게이트웨이가 먼저 `SECURITY_004`로 답하며 처리 방법은 같다. 시작·완료·해제 모두 거절하고 완료는 대개 state 소비 전에 거절한다. 재발급 뒤 한 번 다시 보내고, 재발급도 401이면 로그인부터 다시 한다. 재시도가 AUTH_052면 새 인가부터 시작한다. 해제의 재시도에서 받은 이 코드는 해제에 성공했다는 증거가 아니다. 다시 로그인해 목록으로 확인한다 |
| AUTH_070 | 409 | 간편 로그인 전용 계정(#1894). 비밀번호 비교와 시도 계수 전에 거절한다. 다시 시도해도 같으므로 버튼을 가린다 |
| AUTH_057 | 409 | 다른 회원 identity 또는 같은 회원·제공자의 다른 subject 충돌 |
| AUTH_004 | 409 | 회원 잠금 경합·DB 처리 5초 상한. 연결은 새 인가부터, 해제는 같은 요청을 다시 보낸다 |
| AUTH_003 | 404 | JWT의 고객 회원이 현재 존재하지 않음 |
| AUTH_050/051/052/053/054 | 기존 소셜 계약과 동일 | 미지원·비활성·state 오류·인가 거절·제공자 장애. 해제는 AUTH_050만 쓴다 |
| AUTH_104/150/151/152 | 400 | currentPassword/code/state/verifier 필드 검증 |

운영에서는 연결 · 해제 사용 전에 기존 `AUTH_LOGIN_GUARD_ENABLED=true`와 Vault의 `AUTH_LOGIN_GUARD_HASH_KEY`를 설정해야 한다.
기존 일반 로그인·가입 제한 흐름의 활성화 방식은 이 변경에서 바꾸지 않는다. 연결 · 해제 재인증만 기존 LOGIN 카운터·정책을 사용한다.

### #355 운영 DDL

엔티티 전체 PostgreSQL 17 생성 스냅숏은 `service/auth-service/src/test/resources/ddl/auth-schema.sql`이다.
운영에서는 기존 `(provider, subject)` 제약을 보존하고 아래 제약만 추가한다. 적용 전 중복을 점검하고 결과가 있으면 운영자가 해결한 뒤 적용한다.
중복 identity를 자동 삭제하거나 다른 회원으로 옮기지 않는다. DDL 적용은 운영자가 수행한다.

```sql
SELECT member_id, provider, count(*)
FROM auth.social_identity
GROUP BY member_id, provider
HAVING count(*) > 1;

SET client_encoding = 'UTF8';
BEGIN;
ALTER TABLE auth.social_identity
    ADD CONSTRAINT uk_social_identity_member_id_provider UNIQUE (member_id, provider);
COMMIT;
```

FE 영향: 로그인 시작/콜백과 sessionStorage verifier 처리를 추가하고 재시작 오류를 안내한다.
인증 계약 변경이므로 PR에 FE 리뷰어 seonghoho를 요청한다.

### #1894 운영 DDL

`auth.member` 에 비밀번호 사용 여부 칸을 더하고, 이미 소셜로 가입한 회원을 채운다. 칸의 뜻은 `security-guide.md` §13 이 정본이다. 적용은 운영자가 수행한다.

**1) DDL — 새 버전 배포보다 반드시 먼저.** 옛 버전은 이 칸을 모른 채 그대로 동작한다. 순서가 바뀌면 새 버전의 회원 조회가 모두 실패한다(운영 `ddl-auto: none`).

```sql
set client_encoding = 'UTF8';
begin;
set local lock_timeout = '3s';
alter table auth.member add column if not exists password_enabled boolean default true not null;
comment on column auth.member.password_enabled is '비밀번호를 인증 수단으로 쓰는 계정인지 (#1894). false 는 소셜로 가입한 고객이고 password_hash 는 난수 자리값이다';
alter table auth.member drop constraint if exists ck_member_password_disabled_customer;
alter table auth.member add constraint ck_member_password_disabled_customer check (password_enabled or role = 'CUSTOMER');
commit;
```

상수 기본값이라 표를 다시 쓰지 않고, 있던 행은 모두 `true` 로 읽힌다. 제약 추가는 기존 행을 한 번 훑는다. 잠금을 3초 안에 얻지 못하면 실패하므로 다시 실행한다 — 기다리는 동안 로그인이 멈추지 않게.

이미 적용한 곳에 다시 실행해도 결과가 같다. 제약은 이름이 있는지만 보고 건너뛰지 않고 지운 뒤 다시 만든다 — 건너뛰면 이름만 같고 조건이 다른 제약이 그대로 남는다. 칸은 이미 있으면 건너뛰므로 기본값과 `not null` 은 아래로 확인한다.
`begin` 과 `commit` 사이의 SQL 은 `service/auth-service/src/test/resources/ddl/1894-password-enabled-ddl.sql` 과 같아야 하고 시험이 확인한다.

```sql
select c.column_default, c.is_nullable, pg_get_constraintdef(k.oid) as ck_definition
from information_schema.columns c
left join pg_constraint k on k.conrelid = 'auth.member'::regclass and k.conname = 'ck_member_password_disabled_customer'
where c.table_schema = 'auth' and c.table_name = 'member' and c.column_name = 'password_enabled';
```

한 행이고 값이 차례로 `true`, `NO`, `CHECK ((password_enabled OR ((role)::text = 'CUSTOMER'::text)))` 여야 한다. 다르면 새 버전을 배포하지 않는다.
이미 있던 칸은 블록이 건너뛰므로 기본값이나 `not null` 이 다르면 블록을 다시 실행해도 그대로다. 값이 null 인 행이 없는지 본 뒤 `alter column password_enabled set default true` 와 `set not null` 로 맞춘다.
제약 추가가 `violated by some row` 로 실패하면 전체가 롤백된다. 값이 false 인 운영자 행을 먼저 바로잡는다.

**2) 사전 점검.** 첫 질의가 0 이면 백필할 회원이 없다. 이메일은 출력하지 않는다.

```sql
select count(*) as identities, count(distinct member_id) as members from auth.social_identity;

select m.id, m.password_enabled, s.provider,
       (s.id < a.first_id)                                 as c1_id_order,
       (s.created_at - m.created_at < interval '1 second') as c2_created_gap,
       (a.first_id is null)                                as no_agreement
from auth.member m
join auth.social_identity s on s.member_id = m.id
left join (select member_id, min(id) as first_id from auth.member_agreement group by member_id) a on a.member_id = m.id
where m.role = 'CUSTOMER'
order by m.id;
```

이 질의는 연결마다 한 행이라 연결이 둘인 회원은 두 행이다. 가입 경로를 저장한 칸이 없어 저장 순서로 가려낸다. 두 기준이 **모두** 참인 회원만 소셜로 처음 가입한 것으로 본다.

- `c1_id_order` — 소셜 가입은 한 트랜잭션에서 회원 → 연결 → 약관 순으로 아이디를 받아 연결 아이디가 가장 이른 약관 아이디보다 작다. 이메일 가입은 약관을 저장한 뒤에야 연결할 수 있어 반대다.
- `c2_created_gap` — 소셜 가입은 회원과 연결을 같은 순간에 저장한다. 약관 이력이 없던 옛 회원이 연결한 뒤 처음 동의를 남겨 첫 기준만 맞는 경우를 걸러 낸다.
- **두 기준이 어긋나거나(하나만 참) `no_agreement` 가 참인 회원은 백필하지 않고 사람이 판정한다.** 판정이 끝나기 전에는 소셜 로그인과 고객 재설정을 켜지 않는다.
  판정에는 그 회원의 가입 이벤트를 참고한다 — `auth.outbox` 에서 `aggregate_id` 가 회원 아이디인 행의 `payload` 에 `SOCIAL_SIGN_UP` 이 있으면 소셜 가입, `SIGN_UP` 이면 이메일 가입이다. 발행이 끝난 행은 정리될 수 있어 없다고 이메일 가입으로 보지 않는다.
  소셜로 처음 가입했다고 판정한 회원만 `update auth.member set password_enabled = false, version = version + 1, updated_at = now() where id = <회원 아이디> and role = 'CUSTOMER' and password_enabled;` 로 바꾼다.
- 소셜로 가입한 뒤 옛 버전에서 비밀번호를 재설정한 회원도 "처음 가입" 기준으로 소셜 전용이 된다. 그 비밀번호로는 더 로그인할 수 없다.

**3) 백필.** 먼저 바뀔 회원 수를 센다.

```sql
select count(*) from auth.member m
 where m.role = 'CUSTOMER' and m.password_enabled
   and exists (select 1 from auth.social_identity s
                where s.member_id = m.id
                  and s.created_at - m.created_at < interval '1 second'
                  and s.id < (select min(a.id) from auth.member_agreement a where a.member_id = m.id));
```

아래 블록에는 `commit` 이 없다. 바뀐 행 수가 위에서 센 수와 같으면 `commit;`, 다르면 `rollback;` 을 **따로** 실행한다. 두 번 실행해도 결과가 같다.
`version` 을 올려, 백필 전에 읽어 둔 회원을 앱이 저장하면서 값을 되돌리지 못하게 한다. 아래 SQL 은 `service/auth-service/src/test/resources/ddl/1894-password-enabled-backfill.sql` 과 같아야 하고 시험이 확인한다.

```sql
begin;
update auth.member m
   set password_enabled = false, version = m.version + 1, updated_at = now()
 where m.role = 'CUSTOMER' and m.password_enabled
   and exists (select 1 from auth.social_identity s
                where s.member_id = m.id
                  and s.created_at - m.created_at < interval '1 second'
                  and s.id < (select min(a.id) from auth.member_agreement a where a.member_id = m.id));
-- 행 수를 확인한 뒤 commit; 또는 rollback; 을 따로 실행한다
```

`commit;` 앞에 같은 트랜잭션에서 아래 질의도 실행한다. 0 이 아니면 `rollback;` 하고 다시 한다 — 연결 해제(#1895)와 겹치면 백필이 방금 연결을 지운 회원까지 소셜 전용으로 바꿔 로그인 수단이 하나도 남지 않는다.

```sql
select count(*) from auth.member m
 where not m.password_enabled
   and not exists (select 1 from auth.social_identity s where s.member_id = m.id);
```

**4) 배포 순서.** DDL → 사전 점검 · 백필 → auth 모든 인스턴스 교체 → 사전 점검을 다시 돌려 섞여 있던 동안의 소셜 가입을 백필 → 그 뒤에만 `AUTH_SOCIAL_ENABLED` 와 고객 재설정 플래그를 켤 수 있다.

| 옛 버전과 함께 떠 있을 때 | 결과 |
|---|---|
| 옛 버전의 이메일 가입 · 운영자 추가 | 기본값 `true`. 맞다 |
| 옛 버전의 소셜 가입 | `true` 로 들어간다. 틀리므로 교체 뒤 백필을 다시 한다 |
| 옛 버전의 회원 수정 | 이 칸을 건드리지 않아 값이 남는다 |
| 옛 버전의 재설정 · 소셜 로그인 | 소셜 전용도 재설정하고 연결을 남기며, 발급 직전 재확인이 없다. 섞여 있는 동안 두 플래그를 켜지 않는다 |

**dev · local** 은 `ddl-auto: update` 라 기동할 때 칸이 생긴다. 엔티티의 기본값(`@ColumnDefault("true")`)이 DDL 에 실려 회원이 있는 표에서도 `not null` 칸 추가가 성공한다. check 제약은 저절로 생기지 않으므로 dev 에는 1) 의 블록을 그대로 실행하고(칸이 이미 있어도 된다), 소셜 가입 회원이 있으면 같은 점검 · 백필을 한다.

**되돌리기.** 두 플래그가 꺼져 있는지 확인하고 앱만 옛 버전으로 되돌린다. **칸은 남긴다** — 지우면 소셜 전용 구분이 사라지고 위 기준으로 다시 추정해야 한다. 꼭 지워야 하면 새 버전 인스턴스가 하나도 없을 때 실행한다.

```sql
begin;
set local lock_timeout = '3s';
alter table auth.member drop constraint if exists ck_member_password_disabled_customer;
alter table auth.member drop column if exists password_enabled;
commit;
```

### #884 회원 탈퇴 켜기 전 점검

탈퇴 실행에 새 DDL 은 없다. `AUTH_WITHDRAWAL_ENABLED` 를 켜기 전에 운영자가 아래를 **읽기 전용으로** 실행한다. 이메일 · 회원 아이디는 출력하지 않는다.

```sql
begin transaction read only;

-- 1) 0 이어야 한다. 탈퇴하지 않았는데 묘비 도메인을 쓰는 회원
select count(*) from auth.member
 where withdrawn_at is null
   and (email like '%@withdrawn.invalid' or email like '%.withdrawn.invalid');

-- 2) 네 줄이 나오고 validated 가 모두 true 여야 한다. 탈퇴가 기대는 제약 — 정의를 운영 DDL 과 눈으로 비교한다
select conname, convalidated as validated, pg_get_constraintdef(oid) as definition from pg_constraint
 where conrelid = 'auth.member'::regclass
   and conname in ('uk_member_email', 'ck_member_email_normalized', 'ck_member_withdrawn_at_customer', 'ck_member_password_disabled_customer');

-- 3) 0 이어야 한다. 이 기능 전에 탈퇴 시각만 찍혀 익명화되지 않은 회원
select count(*) from auth.member
 where withdrawn_at is not null
   and email <> 'withdrawn-' || id || '@withdrawn.invalid';

rollback;
```

- 1) 이 0 이 아니면 그 이메일이 묘비값과 겹친 회원의 탈퇴가 500 으로 실패할 수 있다. 바로잡기 전에는 켜지 않는다.
- 3) 이 0 이 아니면 켜지 않고 처리 방법을 먼저 정한다. 이 문서는 정하지 않는다.
- 위 "#1894 운영 DDL" 의 **3) 백필 대상 건수가 0** 이고, 2) 에서 두 기준이 어긋난 회원의 **판정이 모두 끝나** 있어야 한다. 판정이 끝났는지는 SQL 로 알 수 없어 운영자 기록으로 확인한다. 소셜로 가입했는데 `password_enabled` 가 `true` 로 남은 회원은 아무도 모르는 비밀번호를 요구받아 탈퇴할 수 없다.

## 운영자 온보딩 계약 (#357)

어드민 안내 투어(#228)의 진행을 브라우저가 아니라 운영자별로 서버에 둔다. 조회·기록 API 모두 `AdminAuthority.OPERATOR`(운영자 역할 전체 — 본인 진행)이고 operations-service 다(게이트웨이 `ServiceRoute.OPERATIONS`,
`/api/v1/admin/onboarding/**`). 운영자는 access 토큰의 memberId 로만 정한다 — 경로 · 본문으로 받지 않아 남의 기록을 읽거나 쓸 수 없다.

| API | 입력 | 응답 dataBody |
|---|---|---|
| `GET /api/v1/admin/onboarding/me` | — | `{tours, tasks}` — `tours` 는 배포된 투어 전부(설정 순서), `tasks` 는 업무 전부(고정 순서, 아래 "업무 완료 tasks") |
| `PATCH /api/v1/admin/onboarding/me/tours/{guideKey}` | `{guideVersion, status, currentStep?}` | tour 항목 하나 |
| `PUT /api/v1/admin/onboarding/me/tours/{guideKey}` (deprecated 호환 별칭) | PATCH와 같음 | PATCH와 같음 |

투어 기록은 기존 상태·단계와 병합하므로 PATCH를 정식 메서드로 사용한다(#561).
기존 PUT도 같은 인가·검증·UseCase·응답으로 유지하며 삭제 일정은 FE 전환 확인 후 별도로 정한다.
본문은 `application/json`이고 `guideVersion`·`status`는 필수다. JSON Merge Patch 형식이 아니다.
같은 버전에서 `currentStep` 생략/null은 기존 단계를 지우지 않으며 단계 최댓값과 완료 상태를 보존한다.
새 버전 교체와 `NOT_STARTED` 재실행 초기화 규칙은 그대로다.
현재 FE의 `lib/tour/onboarding-api.ts`는 PATCH를 사용한다.
전체 PUT 점검과 유지·보류 근거는 [PUT · PATCH 계약 점검](put-patch-review.md)을 따른다.

- tour 항목은 `{guideKey, guideVersion, status{code,name,description}, currentStep, finishedAt}` 다. `guideVersion` 은 지금 배포된 버전, `finishedAt` 은 UTC ISO 다.
  status 는 `NOT_STARTED` · `IN_PROGRESS` · `COMPLETED` · `SKIPPED` 다. **안내를 본 기록일 뿐 실제 업무 완료가 아니다** — 업무 완료(`tasks`)는 담당 서비스의 사실로만 판정한다(#357 PR-B).
- 허용 목록은 yml `operations.onboarding.guides`(key · version)다. key 는 FE 투어 id(`tours.ts`)의 마지막 `-v숫자` 꼬리를 뗀 것이다.
  `shipping-domestic-v1`은 `shipping-domestic` version 1, `orders-v2`는 `orders` version 2다. 안내를 바꿔 다시 보여 주려면 version 을 올린다.
- FE 에 투어를 추가하거나 버전을 올릴 때 같은 릴리스의 operations-service 허용 목록에도 key · version 을 반영한다. 누락한 키는 404,
  예전 배포 버전에 새 버전 진행 기록을 보내면 400 `ONBOARDING_103`이다. 등록은 기존 순서를 유지하며 추가하고, 기존 진행 행을 삭제하지 않는다.
- 상품 등록 `product-new` v2, 상품 수정 `product-edit` v1, 결제 `payments` v1, 주문 목록 `orders` v2, 주문 상세 `order-detail` v2를 등록했다(#544).
- 재고 목록 `stocks` v1과 상세 `stock-detail` v1은 기존 버전을 유지한다. 상품 목록 `products` v1, 상품 상세 `product-detail` v1, 클레임 목록 `claims` v1,
  클레임 상세 `claim-detail` v2, 백그라운드 작업·알림 `jobs` v1, 출고 작업대 `picking` v1을 추가하고 사이즈표 편집 `size-chart-editor`를 v2로 맞춘다(#228).
  새로 등록한 투어는 운영자별로 기록되며, 이전 브라우저 기록은 서버 완료 상태로 옮기지 않는다.
- **미시작은 행이 없다.** 기록이 없거나 기록 버전이 배포 버전과 다르면 응답에서 `NOT_STARTED` + 배포 버전이다.
- 기록은 합친다(다른 기기 · 동시 탭). 같은 본문을 다시 보내도 결과가 같다(멱등).
  - 같은 버전 — 순위 `NOT_STARTED < IN_PROGRESS < {COMPLETED, SKIPPED}` 가 내려가지 않는다. 끝난 기록에 `IN_PROGRESS` 가 오면 그대로다. `SKIPPED → COMPLETED` 만 허용하고
    `COMPLETED → SKIPPED` 는 그대로다. 진행 중끼리는 `currentStep` 이 큰 쪽이다. 완료 · 건너뜀이 되는 순간 `finishedAt` 을 남긴다.
  - `status=NOT_STARTED` 는 재실행 — **버전과 관계없이** 그 투어 기록을 지우고 배포 버전의 `NOT_STARTED` 를 낸다(없어도 같다). 실제 상품 · 설정과 업무 사실은 건드리지 않는다.
- **버전 규칙** (재실행이 아닌 기록) — 요청 버전은 배포 버전과 같아야 한다.

  | 요청 버전 vs 배포 버전 | 결과 |
  |---|---|
  | 요청 > 배포 | 400 `ONBOARDING_103` (배포되지 않은 안내) |
  | 요청 < 배포 | 409 `ONBOARDING_020` (옛 번들 — 저장하지 않는다) |
  | 요청 = 배포, 기록 없음 | 새 기록 |
  | 요청 = 배포, 기록 버전 < 요청 | 요청으로 교체 (안내가 새 버전으로 바뀜) |
  | 요청 = 배포, 기록 버전 = 요청 | 위 규칙으로 병합 |
  | 요청 = 배포, 기록 버전 > 배포 | 그 기록을 없는 것으로 보고 요청으로 교체 (배포 버전 롤백) |

- **배포 버전은 내리지 않는 것을 권장한다.** 내려도 위 마지막 줄로 복구된다 — 롤백 직후 GET 은 그 투어를 `NOT_STARTED` 로 보이고, 첫 기록이 옛 행을 교체한다.
- 동시 갱신은 낙관 락(`version`)과 `(member_id, guide_key)` 유니크 키로 막는다. 진 쪽은 새 트랜잭션에서 다시 읽어 합치고(최대 3번), 그래도 지면 409 `ONBOARDING_021` 이다.
- **FE 동작별 요청**
  - "다시 보기" — 그 투어에 `status=NOT_STARTED` 를 보낸 뒤 진행을 기록한다.
  - "전체 초기화" — 투어마다 `status=NOT_STARTED` 를 하나씩 보낸다(일괄 API 없음). 일부가 실패하면 실패한 투어만 다시 보낸다 — 재실행은 멱등이다.
  - 재실행 뒤에도 열려 있던 다른 탭이 이후 진행을 보고하면 다시 기록된다. 의도한 동작이다 — 재실행은 "지금까지 본 기록을 지운다" 이지 이후 기록을 막지 않는다.
- **FE 폴백 · 오류 대응**
  - 404 `ONBOARDING_001`(허용 목록에 없는 투어 · 아직 배포되지 않은 서버) — 서버 기록 없이 기존처럼 로컬 저장으로 진행한다.
  - 409 `ONBOARDING_020` — GET 을 **한 번** 다시 불러온다. 응답의 `guideVersion` 이 여전히 번들의 투어 버전과 다르면 번들 갱신 대상이다(새로고침 안내).
    재로드를 무한 반복하지 않는다 — 그 세션에서는 서버 기록 없이 로컬 상태로 진행한다.
  - 409 `ONBOARDING_021` · 5xx · 네트워크 오류 — 로컬 상태를 유지한 채 나중에 다시 보낸다.

| 오류 | HTTP | 의미 |
|---|---|---|
| ONBOARDING_001 | 404 | 허용 목록에 없는 guideKey |
| ONBOARDING_020 | 409 | 배포 버전보다 오래된 guideVersion (옛 번들) |
| ONBOARDING_021 | 409 | 다른 기기 · 탭과 계속 겹쳐 반영하지 못함 — 다시 시도 |
| ONBOARDING_030 | (503) | delivery 사실 조회 불가 — **응답에 나가지 않는다**(그 업무가 `UNAVAILABLE`, 조회는 200). 로그 분류용 |
| ONBOARDING_100 | 400 | 깨진 JSON · 범위 밖 enum · 타입 불일치(폴백) |
| ONBOARDING_101 | 400 | guideKey 형식(`^[a-z][a-z0-9-]{0,63}$`) |
| ONBOARDING_102 | 400 | guideVersion 필수 · 1 이상 |
| ONBOARDING_103 | 400 | 배포되지 않은 guideVersion |
| ONBOARDING_104 | 400 | status 필수 |
| ONBOARDING_105 | 400 | currentStep 0 ~ 200 |
| ONBOARDING_198 | 400 | 파라미터 타입 불일치 |
| ONBOARDING_199 | 400 | 필수 파라미터 없음 |

### 가이드 출시 검증 (#1412)

`store-navigation-v1`은 기존 메뉴 투어 ID를 그대로 사용하며, 서버에는 `store-navigation` 버전 1을 기존 목록 뒤에 등록한다.
공통 도움말이나 다시 보기에서 같은 투어를 가리킬 때도 같은 키를 사용한다. 새 기록 대상의 ID·버전은 #1411·#1412에 먼저 맞춘 뒤 등록한다.
[FE 키·버전 공유](https://github.com/8llow8llowMe/commerce-foundry/issues/1411#issuecomment-7511569334) · [BE 키·버전 공유](https://github.com/8llow8llowMe/commerce-foundry/issues/1412#issuecomment-7511569939)

1. 출시할 체크아웃에서 아래 검사로 실제 관리 화면 투어 목록(`ALL_TOURS`)에서 `guideOf`가 서버 키·버전을 반환하는 항목을 구해
   같은 릴리스의 `operations.onboarding.guides`와 대조한다. 누락·버전 불일치·중복 키에서 실패한다.
   전시·회원/상담·방문 분석/매출 등 화면 안에서만 실행하는 읽기 안내는 이 저장 목록에 포함되지 않는다.
2. 같은 환경에서 operations-service(`backend-operations-service` 배포 라벨)를 먼저 배포한다. 트래픽을 받는 인스턴스의 실제 설정이 모두 갱신됐는지 확인하고,
   인가된 운영자의 `GET /api/v1/admin/onboarding/me`가 HTTP 200인지 확인한 뒤 응답 본문을 같은 검사에 넣는다. BE에 선등록한 다른 가이드는 허용한다.
3. 격리된 검증 환경에서 운영자 A의 `store-navigation` v1 PATCH가 200이고 GET에 단계가 남는지 확인한다. 운영자 B의 같은 키는 미시작으로 남아야 한다.
   A의 기존 키 진행과 `tasks`의 실제 업무 상태를 대조한다. 확인 뒤 같은 환경의 어드민 프런트엔드(`frontend-admin` 배포 라벨)를 배포한다.

```bash
# 저장소 루트에서 실행. Node 24, Python 3와 PyYAML 필요
node --test backend/service/operations-service/src/test/release/onboarding-help-catalog.test.mjs
# ONBOARDING_ME_RESPONSE는 격리된 검증 환경의 인가된 GET 응답을 담은 로컬 파일 경로
ONBOARDING_ME_RESPONSE=/path/to/onboarding-me.json \
  node --test backend/service/operations-service/src/test/release/onboarding-help-catalog.test.mjs
```

FE는 GET에 일치 키·버전이 없으면 해당 기록을 서버에 쓰지 않을 수 있다. 출시 검증에서는 오류 코드의 부재뿐 아니라 GET 목록과 PATCH 후 서버 재조회를 확인한다.

### 업무 사실 internal — 배송 (#357 PR-B1)

배송 업무는 **국내 배송비 정책 저장**이다(행위자 이력이 있는 쪽만 — 해외 정책 교체는 이력을 남기지 않아 보지 않는다).
delivery-service `GET /internal/v1/onboarding-facts/shipping-policy?memberId={id}` 가 사실을 내고, 허용 호출자는 `SERVICE_operations-service` 하나다
(`@Hidden`, 서비스 토큰 없음 · 사용자 토큰 401 `SECURITY_007`, 다른 서비스 403 `SECURITY_005`). `memberId` 는 operations 가 access 토큰으로 확인한 운영자이고
양수가 아니면 400 `DELIVERY_139`, 숫자가 아니면 `DELIVERY_198`, 없으면 `DELIVERY_199` 다. 응답 dataBody 는 `{storeReady, memberFirstSavedAt}` 이다.
`storeReady` 는 국내(`DOMESTIC`) 정책 행이 있는가(누가 저장했든), `memberFirstSavedAt` 은 `delivery.shipping_policy_history` 에서 scope `DOMESTIC` ·
`admin_member_id = memberId` 인 행의 가장 이른 저장 시각(UTC ISO)이고 없으면 null(키는 남긴다)이다. 다른 운영자가 만든 정책이 있으면 `storeReady=true` ·
`memberFirstSavedAt=null` 일 수 있다 — 둘을 `tasks` 로 합치는 규칙과 원천 장애 처리는 아래 "업무 완료 tasks" 다.

### 업무 사실 internal — 상품 등록 (#402 PR-C)

product-service `GET /internal/v1/onboarding-facts/product-registration?memberId={id}` 는 `SERVICE_operations-service` 만 호출할 수 있다(`@Hidden`).
`memberId` 는 operations 가 access 토큰에서 확인한 양수 운영자 ID 다. 응답 dataBody 는 `{storeReady, memberFirstRegisteredAt}` 이다.
`storeReady` 는 삭제되지 않고 노출·판매중인 상품 중 판매중 SKU와 구매 가능한 재고(무제한 또는 수량 양수)가 있는 상품의 존재 여부다.
품절·숨김·판매 종료·soft delete 상품만 있으면 false 다. `memberFirstRegisteredAt` 은 삭제되지 않은 `product` 중
`created_by_member_id = memberId` 인 행의 가장 이른 `created_at`(UTC ISO)이다. 상품의 현재 노출·판매·재고 상태는 본인 등록 기록을 지우지 않는다.
이관·시드 상품의 null 등록자와 다른 운영자의 상품은 본인 완료 증거가 아니다. 상품 등록 API(#9)는 아직 없으므로 해당 API가 등록자를 채우는지 검증하는 일은 #9 구현 의존이다.
`memberId` 가 양수가 아니면 400 `PRODUCT_039`, 숫자가 아니면 `PRODUCT_198`, 누락되면 `PRODUCT_199` 다.

### 업무 완료 tasks (#357 PR-B2, #402 PR-C)

operations-service 가 `GET /api/v1/admin/onboarding/me` 마다 담당 서비스 internal 사실을 Feign 으로 읽어 판정한다(캐시 없음, 트랜잭션 밖).
운영자는 access 토큰의 memberId 다. task 항목은 `{taskKey, storeStatus{code,name,description}, myStatus{code,name,description}, myCompletedAt}` 다.

- `taskKey` — 화면 분기용 제어 코드(문자열, metadata 아님). `SHIPPING_POLICY_SAVED`(delivery-service), `PRODUCT_REGISTERED`(product-service) 순서다. 상품 업무는 `ONBOARDING_PRODUCT_REGISTRATION_ENABLED=true` 인 배포에서만 응답한다. 기본값은 false 이며, 상품 등록 API·화면(#9)이 함께 배포될 때 켠다.
  FE 는 모르는 `taskKey` 를 건너뛴다.
- `storeStatus` — 스토어 공통 준비(누가 했든). `myStatus` — 운영자 본인 실습. `myCompletedAt` — 본인이 처음 해낸 시각(UTC ISO), `myStatus=COMPLETED` 일 때만 있고 아니면 null(키는 남긴다).

  | 사실 (`storeReady`, 업무별 본인 최초 시각) | storeStatus | myStatus |
  |---|---|---|
  | 아무거나, 시각 있음 | `READY` / `NOT_READY` (storeReady 대로) | `COMPLETED` — 사실 원천에 본인 기록이 남아 있는 동안 유지된다. 상품은 본인 등록 상품을 모두 삭제하면 증거가 사라진다 |
  | `true`, null | `READY` | `NO_EVIDENCE` — 스토어엔 있지만 본인 기록 없음(다른 직원 · 이력 이전 설정). **완료가 아니다** |
  | `false`, null | `NOT_READY` | `NOT_COMPLETED` |
  | 원천 장애 | `UNAVAILABLE` | `UNAVAILABLE` |

- **원천 장애여도 GET 은 200 이다.** 서킷 오픈 · 전송 실패 · 타임아웃(read 3초) · 4xx · 5xx · 응답 계약 위반(성공 봉투가 아니거나 `storeReady` 없음)이면 해당 업무만
  `UNAVAILABLE` 이고 다른 업무와 `tours` 는 그대로다. 내부 분류 코드 배송 `ONBOARDING_030`, 상품 `ONBOARDING_031` 은 응답에 나가지 않는다.
- FE 계약 영향 — `tasks` 에 `PRODUCT_REGISTERED` 항목이 추가된다. FE 는 기존 키를 이미 알고 있으며 모르는 키는 건너뛴다.
- FE — `UNAVAILABLE` 은 "확인 불가, 잠시 후 다시" 로 보이고 완료 · 미완료로 추정하지 않는다. 투어 `COMPLETED` 를 업무 완료로 보이지 않는다.

## 로그인·회원가입 시도 제한 (#66)

고객·관리자 로그인은 429 `AUTH_040`, 회원가입은 429 `AUTH_041`과 `Retry-After`(남은 고정 창의 초 단위 올림, 최소 1초)를 반환한다.
로그인 카운터 장애는 503 `AUTH_013`이고 회원가입 카운터 장애는 fail-open이다.
회원가입의 선택적 `X-Client-Subject` 헤더는 게이트웨이 전용 불투명 IP 식별자이며 FE가 만들거나 저장하지 않는다.
이메일과 별도 30회·10분 IP 창을 먼저 검사한다. 헤더가 없으면 IP 차원만 건너뛴다. 요청 JSON·성공 응답 형식은 그대로다.
FE는 기존 400·409와 별도로 429 안내 및 Retry-After 대기를 처리해야 한다. API 리뷰 대상은 `seonghoho`다.

## 상담 지식 ADMIN API (#469 PR-B)

`/api/v1/admin/support/knowledge`는 목록 · 상세 `AdminAuthority.CS_READ`, 생성 · 편집 · 새 초안 `CS_MANAGE`, 승인 · 게시 · 보관 `SETTINGS_MANAGE`(대표만 — `security-guide.md` §3-1)이며 GET 목록·POST 생성, `/{documentId}` GET 상세·PUT 최신 초안 전체 편집·DELETE 리비전 보관을 제공한다.
`/{documentId}/revisions` POST는 새 초안(201), `/approve` POST는 최신 초안 승인, `/publish` POST는 최신 승인본 게시다.
계약 정본은 [support-knowledge-guide.md](support-knowledge-guide.md)의 관리자 계약이다. 같은 문서의 PR-C 절은 HTTP 없는 내부 키워드 검색 포트를 정의한다. 고객 공개 FAQ 목록 `GET /api/v1/support/faqs`(#222, 선택 `keyword` 낱말 검색 포함)는 같은 문서의 고객 FAQ 목록 계약이 정본이다.
목록은 optional type/locale, page=0/size=20(1~100), 문서 ID 내림차순 PageResponse이며 본문을 제외한다.
본문·필터의 wire 값은 type=`FAQ|POLICY|TEMPLATE`, locale=`KO|EN`(한국어/영어의 대문자 코드)이다. category 허용 값은 Swagger enum을 따른다.
상세는 문서와 최신 리비전·승인 메타데이터·버전을 제공한다. 식별자는 문자열이고 enum은 metadata다.
PUT/승인은 expectedVersion, 새 초안은 expectedDocumentVersion, 게시와 보관은 두 버전을 모두 요구한다.
DELETE는 본문 없이 필수 query revisionNumber/expectedVersion/expectedDocumentVersion을 받고 200 표준 봉투를 반환한다.
동일 현재 게시본 게시·이미 보관한 대상 보관은 멱등이다. 생성 POST는 멱등성을 보장하지 않으며 새 초안 재시도 충돌은 재조회해야 한다.
필드 검증은 SUPPORT_1xx/198/199(400), 없는 대상은 SUPPORT_001(404), 상태·버전 충돌은 SUPPORT_003/004(409)다.
FE는 응답의 문서/리비전 버전을 보관해 요청에 포함하고 409이면 재조회해야 한다. API 리뷰 대상은 `seonghoho`다.

### 캠페인 수신자 동의 미리보기 (#230 PR-B)

`POST /api/v1/admin/campaigns/recipient-previews`는 operations-service의 어드민 API다(`AdminAuthority.CS_READ` — ADMIN · OWNER · MANAGER · STAFF, 저장 · 발송 없음).
최대100개 양수 `memberIds`로 auth의 최신 동의를 한 번 조회한다. 요청·응답·검증·실패·감사·발송 후속 경계는
[마케팅 동의 조회 계약](marketing-consent-guide.md#관리자-수신자-미리보기-230-pr-b)을 따른다.
중복 제거 후 첫 요청 순서의 `members[{memberId:String,marketingAgreed:boolean}]`와
`recipientCount/agreedCount/excludedCount`를 공통 봉투로 낸다. 불완전 응답이나 조회 실패는503 `CAMPAIGN_001`이다.

### 캠페인 관리 (#230)

operations-service 의 어드민 API 다. 전이 규칙과 발송과의 관계는 [마케팅 가이드](marketing-consent-guide.md#어드민-캠페인-관리-230)가 정본이다.
**캠페인 상태는 발송을 켜거나 끄지 않는다** — `PAUSED` · `ENDED` 도 이미 만든 예약과 새 예약을 멈추지 않는다. 화면은 일시중지·종료를 "발송 중단"으로 안내하지 않는다.

| 메서드 · 경로 (`/api/v1/admin/campaigns` 아래) | 권한 | 본문 / 쿼리 | 성공 |
|---|---|---|---|
| `GET` (목록) | `CS_READ` | `status?`(`DRAFT\|ACTIVE\|PAUSED\|ENDED`) · `page`(0~1000000, 기본 0) · `size`(1~100, 기본 20) | 200 `PageResponse`, 등록 최신순 |
| `GET /{campaignId}` | `CS_READ` | — | 200 상세 |
| `GET /{campaignId}/deliveries` | `CS_READ` | `createdFrom` · `createdTo`(필수) · `status?` · `size`(1~100, 기본 20) · `cursor?` | 200 `{deliveries[], hasNext, nextCursor}`, 예약 생성 최신순 |
| `POST` (등록) | `CS_MANAGE` | `name` · `scenario` · `messageSubject` · `messageBody` | 201 상세(`DRAFT`) |
| `PUT /{campaignId}` | `CS_MANAGE` | `expectedVersion` · `name` · `messageSubject` · `messageBody` | 200 상세 |
| `POST /{campaignId}/activation` · `/suspension` · `/termination` | `SETTINGS_MANAGE` | `expectedVersion` | 200 상세 |

- 목록 항목은 `campaignId`(String) · `name` · `scenario` · `status`(둘 다 `code/name/description`) · `createdAt` · `updatedAt` 이다. 상세는 여기에
  `messageSubject` · `messageBody` · `version` · `editable` · `activatable` · `deliveryEnabled` 를 더한다. 성공 응답은 모두 `Cache-Control: no-store` 다.
- `editable` · `activatable` 은 상태와 시나리오만 본 값이다. 보는 사람의 권한과 무관하고, 같은 시나리오에 진행 중 캠페인이 있는지는 활성화 요청에서 판정한다(409 `CAMPAIGN_007`).
  `deliveryEnabled` 는 서버의 발송 기능 설정이며 이 API 로 바꾸지 않는다.
- 상태 변경은 이미 그 상태면 `expectedVersion` 이 낡아도 변경 없이 200 이다. 등록 `POST` 는 멱등하지 않다 — 응답을 잃으면 목록에서 확인한다.
- **발송 이력**(`/deliveries`)은 예약할 때 그 캠페인에 귀속된 예약만 내린다. 항목은 `deliveryId`(String) · `scenario` · `status`(둘 다 `code/name/description`) · `createdAt` · `scheduledAt` ·
  `finishedAt`(예약됨이면 null)뿐이고 회원 · 대상 · 메시지 · 작업 상태는 없다. 규칙의 정본은 [마케팅 가이드](marketing-consent-guide.md#어드민-캠페인별-발송-이력-230)다.
  - 기간은 예약 생성 시각의 `[createdFrom, createdTo)`(UTC ISO-8601, 예 `2026-12-01T00:00:00Z`) 최대 31일이고 마이크로초까지만 받는다.
    `status` 는 `SCHEDULED|STUB_ACCEPTED|TEST_ACCEPTED|CHANNEL_REJECTED|OUTCOME_UNKNOWN|SKIPPED_NO_CONSENT|SKIPPED_CART_INACTIVE` 중 하나다.
  - 다음 페이지는 같은 캠페인 · 기간 · 상태와 `nextCursor` 를 `cursor` 로 그대로 보낸다. 마지막 페이지는 `hasNext=false` · `nextCursor=null` 이다. 전체 건수는 내리지 않는다.
  - **어느 상태도 고객 도달을 뜻하지 않는다.** `STUB_ACCEPTED` · `TEST_ACCEPTED` 는 모의 · 시험 채널이 받은 기록이고 `OUTCOME_UNKNOWN` 은 결과 미확정이다. 화면은 "발송 완료" · "수신" 으로 바꿔 적지 않고 `status.name` 을 쓴다.
- 오류: 404 `CAMPAIGN_003`(없는 캠페인) · 409 `004`(버전 충돌, 다시 조회) · 409 `005`(현재 상태에서 불가) · 409 `006`(발송 조건 미확정 시나리오 활성화) ·
  409 `007`(같은 시나리오에 진행 중 캠페인 있음).
  400 은 `104` name(1~100자) · `105` scenario · `106` messageSubject(1~200자) · `107` messageBody(1~2000자, 제어문자는 줄바꿈만 허용 — 세 텍스트 모두 짝 없는 서로게이트를, 이름·제목은 U+2028·U+2029 도 거절) · `108` expectedVersion · `109` page · `110` size ·
  `111` 발송 이력 기간(역전 · 31일 초과 · 정밀도 · 1970~9999년 밖) · `112` 발송 이력 커서(다른 조건 · 깨짐) · `198` 파라미터 형식 · `199` 필수 파라미터 누락 · `100` 깨진 JSON 과 모르는 시나리오 이름이다.
- FE 영향: 새 화면용 계약이고 기존 미리보기 계약은 그대로다. STAFF 에게는 쓰기 버튼을, MANAGER 에게는 상태 변경 버튼을 숨긴다. 409 `004` 는 다시 불러와 편집을 이어 간다.
  발송 이력에서 조건을 바꾸거나 400 `112` 를 받으면 커서를 버리고 첫 페이지부터 읽는다.
  계약 검토자 `seonghoho`.

## 쇼핑몰 공개 정보 (#566)

- 정본: operations-service `storeprofile`, 배포당 단일 `store_profile` 행(id=1). 다른 고객사는 다른 배포·DB를 사용한다.
- 어드민 `GET /api/v1/admin/store/profile`(`AdminAuthority.SETTINGS_READ`), `PUT /api/v1/admin/store/profile`(`SETTINGS_MANAGE`) — 둘 다 ADMIN · OWNER; 익명 `GET /api/v1/store/profile`.
  조회·저장 성공 응답은 공통 `Response` 봉투와 `Cache-Control: no-store`를 사용한다. 미등록 조회는 404 `STORE_PROFILE_001`이다.
- PUT은 전체 교체이며 **저장 즉시 공개**된다. 최초 생성 `expectedVersion: null`, 수정은 어드민 GET의 `version`을 전달한다.
  오래된 편집·중복 최초 등록·DB 낙관 락 경합은 409 `STORE_PROFILE_020`이다. FE는 다시 조회해 편집 내용을 확인한 뒤 저장한다.
  동일 값 저장은 Hibernate의 변경 감지에 따라 버전을 유지할 수 있다. 실제 변경은 버전을 증가시킨다.
- 필수 필드(최대 문자 수): `storeName`(100), `companyName`(200), `representativeName`(100), `countryCode`(2, 대문자 ISO 3166-1 alpha-2),
  `businessRegistrationNumber`(100), `address`(500), `customerServiceEmail`(254, 이메일).
  선택 필드: `mailOrderRegistrationNumber`(100), `customerServicePhone`(50), `customerServiceHours`(500). 선택 필드를 지우려면 null을 보낸다.
  사업자 식별 번호는 국가별 형식을 하드코딩하지 않는다. 버전은 null 또는 0 이상이다. 필드 검증은 `STORE_PROFILE_101`~`111`,
  모든 표시 필드는 NUL·줄바꿈을 포함한 Unicode Cc 제어문자를 허용하지 않는다.
  알 수 없는 ISO 국가·깨진 JSON 등은 `STORE_PROFILE_100` 오류 봉투다.
- 공개 응답은 위 표시 필드 10개만 허용한다. 어드민 응답만 `version`을 추가한다. 내부 고정 ID·감사 행위자·비밀키는 반환하지 않는다.
  쓰기는 `SETTINGS_MANAGE`(ADMIN · OWNER)만 가능하며 감사에는 `STORE_PROFILE_UPDATE`, 실제 JWT 행위자, `store-profile:1`, 성공/실패만 남긴다.
- FE 연계 #568: 설정 화면은 저장이 즉시 공개됨을 안내하고 `expectedVersion`을 전달한다. 푸터 `BUSINESS_*`와 쇼핑몰 표시 이름을
  공개 API로 이행한다. 미등록 404는 설정 필요 상태로 다루고 실정보 기본값을 번들에 넣지 않는다. API 조회는 캐시하지 않는다.
  이용약관·개인정보처리방침 관리(#569)는 별도 계약이다. 새 비밀키·FE 코드 변경은 없다. 계약 검토자 `seonghoho`.

## 스토어 약관·개인정보처리방침 (#569)

operations-service의 어드민(조회 `AdminAuthority.SETTINGS_READ`, 초안 저장 · 게시 `SETTINGS_MANAGE` — ADMIN · OWNER) `/api/v1/admin/store/legal-documents`와 `/api/v1/admin/store/legal-document-templates/{type}`는
불변 초안 저장·명시적 즉시 게시·이력·시작 템플릿을 제공한다. 고객 `/api/v1/store/legal-documents`는 익명으로 실제 게시본만 읽는다.
`type=TERMS|PRIVACY`, `locale=ko|en`은 원시 문자열 제어 코드다. 표준 봉투·no-store, 언어 fallback 없음, 미게시 404를 적용한다.
FE는 버전 충돌 409 후 상세를 재조회하고 본문을 escape한 텍스트로 렌더링한다. 템플릿은 법적 적합성 보장이 아니다.
정확한 필드·오류·게시 재시도·배포 의존(#566)은 [스토어 법적 문서 계약](store-legal-guide.md)을 따른다. FE #570, API 리뷰 대상은 `seonghoho`다.

## 스토어 배송 기간·교환 및 반품 안내 (#992)

operations-service의 공개 `GET /api/v1/store/customer-care-guides?locale=ko|en`은
요청 언어의 현재 게시본을 인증 없이 반환한다. `locale`은 필수이며 국문·영문 게시본은 독립적이다.
응답은 공통 봉투의 `dataBody`에 `locale`, `publishedAt`, 게시된 `deliveryPeriodText` 및 `exchangeReturnText`를 담는다.
빈 항목은 생략한다. 미등록·미게시 언어는 404 `CUSTOMER_CARE_GUIDE_001`이다.

| 어드민 경로 (`/api/v1/admin/store/customer-care-guides/{locale}` 기준) | 권한 | 계약 |
|---|---|---|
| `GET` | `SETTINGS_READ` | `{locale, version, draft, published}` 조회. 미등록은 언어 이외의 값이 모두 `null` |
| `PUT /draft` | `SETTINGS_MANAGE` | `expectedVersion`과 두 선택 필드로 초안 전체 교체. 첫 저장의 기대 버전은 `null` |
| `POST /publish` | `SETTINGS_MANAGE` | 현재 `expectedVersion`과 `reviewConfirmed: true`로 초안을 명시적으로 게시 |

초안은 두 텍스트를 포함하며 게시본은 두 텍스트와 `publishedAt`을 포함한다. 쓰기 성공 시 최신 편집 상태를 반환한다.
두 필드는 각각 요청 원문 4,000자(UTF-16 코드 단위) 이내의 평문이다. 줄바꿈과 탭을 제외한 제어 문자는 금지한다.
앞뒤 공백을 제거한 뒤 빈 값은 공개 응답에서 생략한다.
초안 저장은 직전 게시본을 유지한다. 검토 미확인과 두 항목이 모두 빈 초안의 게시는 각각 400 `CUSTOMER_CARE_GUIDE_021`, `CUSTOMER_CARE_GUIDE_022`다.
필드 검증은 공통 오류 봉투에 `CUSTOMER_CARE_GUIDE_101`(언어), `102`(배송 기간), `103`(교환·반품), `104`(버전), `105`(검토 확인)을 담는다.
버전이 오래되었거나 동시 최초 저장에 실패한 경우 409 `CUSTOMER_CARE_GUIDE_020` 이후 어드민 상세를 다시 읽는다.
현재 버전으로 같은 초안을 다시 게시하면 직전 게시본과 게시 시각을 유지한다. 전체 게시 철회는 이 API 범위 밖이다.

응답은 `Cache-Control: no-store`다. #897은 게시된 해당 언어 원문을 평문으로 표시하고 미등록 언어 또는 빈 항목의 안내를 숨긴다.
기존 공개 프로필·약관·개인정보처리방침·배송비 계약과 고객센터 연락처 기준은 유지한다. API 검토자는 `seonghoho`다.

## 스토어 푸터 채널·추가 링크 (#597)

operations-service의 `GET/PUT /api/v1/admin/store/footer`, `POST /api/v1/admin/store/footer/publication`,
`GET /api/v1/admin/store/footer/revisions`는 SETTINGS_READ/SETTINGS_MANAGE에 따라 초안·이력·게시를 분리한다.
익명 `GET /api/v1/store/footer?locale=ko|en`은 게시된 링크·문구만 반환한다. PUT은 링크 목록 전체 교체이며
`expectedVersion`으로 충돌을 막고, 반복 게시는 현재 게시본을 변경하지 않는다. 모든 응답은 공통 봉투·no-store다.
정확한 이중 언어 필드·허용 호스트·오류·FE #600 안전 anchor 계약은 [스토어 푸터 가이드](store-footer-guide.md)를 따른다.
Gateway는 기존 `/api/v1/store/**`·`/api/v1/admin/store/**` 라우트를 재사용한다. 계약 검토자 `seonghoho`다.

## 스토어 상단 메뉴 (#599)

operations-service의 `GET/PUT /api/v1/admin/store/navigation`, `POST /api/v1/admin/store/navigation/publication`은
SETTINGS_READ/SETTINGS_MANAGE로 초안과 게시를 분리한다. `GET /api/v1/admin/store/navigation/revisions`는
SETTINGS_READ 이력 페이지이며 이전 게시 항목은 PUT으로 새 초안을 만든 뒤 게시해 복원한다. PUT은 `parentKey`로 트리를 만드는 **평평한 항목 목록 전체 교체**이고
항목 식별자는 리비전 안 편집용 `key`다. `expectedVersion`으로 충돌을 막고 반복 게시는 현재 게시본을 바꾸지 않는다.
익명 `GET /api/v1/store/navigation?locale=ko|en`은 게시본의 **중첩 트리**만 내린다 — 노드는
`{label,description,type,url,categoryId,primary,shortcut,children}`이고 key·숨김 항목·초안·버전은 없다. 카테고리 아이디는 문자열이다.
모든 응답은 공통 봉투·no-store다. 상한·URL 정책·헤더 매핑(FE #602)·오류 `STORE_NAV_*`는 [스토어 상단 메뉴 가이드](store-navigation-guide.md)를 따른다.
새 게시 전에 operations-service 전용 `GET /internal/v1/products/categories/existing?ids=...`로 참조를 확인한다.
product-service는 양수 ID 1~100개를 받아 존재하는 ID 문자열만 중복 없이 요청 순서대로 반환한다(공통 봉투, no-store).
Gateway는 기존 `/api/v1/store/**`·`/api/v1/admin/store/**` 라우트를 재사용한다. 계약 검토자 `seonghoho`다.

## 스토어 브랜드 이미지 (#598)

operations-service의 브랜드 API는 SETTINGS_READ/SETTINGS_MANAGE로 미리보기·조회와 업로드·편집·게시·복구를 제한한다.
공개 GET은 현재 게시본의 로고·아이콘 주소와 대체 텍스트를 내린다. 미게시 응답은 빈 필드로 기본 표시를 지원한다.
정확한 경로·버전·캐시 정책·오류와 FE #601 연결 계약은 [스토어 브랜드 이미지 가이드](store-brand-assets-guide.md)를 따른다.

## 기존 고객 상담 REST (#470 PR-B2a)

support-service는 POST /api/v1/support/conversations(상담 열기, #470 B2b-2), GET /api/v1/support/conversations/{id},
GET .../{id}/messages?cursor=0&size=20, POST .../{id}/messages를 공개한다. 상담 열기는 `{locale: KO|EN}` 을 받아 소유자의 열린 대화를,
없으면 새 대화를 200 Detail 로 준다(멱등 키 없음, 동시 생성 패자 409 SUPPORT_016, locale 누락 400 SUPPORT_111). 기존 CUSTOMER JWT 또는 기존 X-Support-Guest-Token으로 본인 대화에 접근한다.
회원 JWT가 우선이며 잘못된 bearer는 비회원으로 대체하지 않는다. 운영자 403, 자격 누락/오류 401, 타인/없는 대화는 동일한 404다.
POST는 소문자 canonical UUID Idempotency-Key와 {content}를 받고 신규·재생 모두 200이다.
Response 봉투·no-store·문자열 ID를 사용한다. 페이지는 messages/hasNext/nextCursor/lastSeq이며 다음 입력은 nextCursor다.
기존 메시지/커서 정책과 오류는 support-conversation-guide.md를 따른다.
실시간 연결(#470 PR-1a)은 `POST .../{id}/stream-tickets`(본문 없음, 게이트웨이 support-write 요청 제한)로 1회용 티켓
`{ticket, path:"/ws/v1/support", expiresInSeconds:60}` 을 받아 `wss://<게이트웨이>/ws/v1/support?ticket=<티켓>` 으로 연다(원시 WebSocket, BFF 우회).
프레임 · 재연결 복원 · 상한은 support-conversation-guide.md "실시간 연결"을 따른다.
해결 확인 `POST .../{id}/resolve`(#1783)는 `{answerMessageId}` 로 마지막 AI 답변을 지정하고 200 + 대화 Detail 을 돌려준다(멱등 키 없음, 재요청 무변경, 지난 답변 409 SUPPORT_025).
상담원 연결 요청 `POST .../{id}/handoff` 와 취소 `POST .../{id}/handoff/cancel`(#471)은 본문 · 멱등 키 없이 200 + 대화 Detail 을 돌려준다.
이미 목표 쪽 상태면 무변경 200, 종료 · 수락된 대화는 409 SUPPORT_020, 비회원 연결이 꺼져 있으면 409 SUPPORT_022다. 판정 순서는 support-conversation-guide.md "상담원 이관 상태 머신".
대화 Detail(열기 · 조회 · 연결 요청 · 취소 응답과 WS `snapshot` 의 `conversation`)에는 선택 필드 `handoffNotice`(#471)가 있다. 상담 영업시간 설정이 켜져 있고
`status=WAITING_AGENT` 일 때만 키가 생기고, 꺼져 있거나 다른 상태면 키가 없다(기존 다섯 키 그대로). 모양은
`{code:{code, name, description}, nextOpenAt?, closesAt?, expectedResponseMinutes?}` — `code` 는 `RECEIVED_WITHIN_HOURS`(영업시간 안, `closesAt`) ·
`RECEIVED_OUTSIDE_HOURS`(영업시간 밖, `nextOpenAt`)이고 name · description 은 대화 언어(KO · EN)다. 시각은 UTC ISO-8601 이며 31일 안에 없으면 그 키를 뺀다.
`expectedResponseMinutes` 는 영업시간 안 접수이고 설정했을 때만 있다(밖에서는 다음 영업 시작과 엇갈려 보여 뺀다). 조회 시점 계산값이라 같은 대화도 시각에 따라 바뀐다. 규칙 정본은 support-conversation-guide.md "상담 영업시간 (#471)".
어드민 상담 큐(#471 A2)는 `GET /api/v1/admin/support/conversations?status=&assignee=ME&category=&urgency=&page=&size=`(CS_READ, PageResponse, 기본 상담원 대기 · 요청 오래된 순, 문의 분류 · 긴급도 필터 #222) ·
`GET .../{id}`(CS_READ, 요약 + 처리 이력, 메시지 본문 없음) · `POST .../{id}/assign`(CS_MANAGE, 본문을 생략하면 본인 수락, 본문을 보내면 지정 배정 · 재배정) ·
`PATCH .../{id}/status {status: RESOLVED|CLOSED}`(CS_MANAGE, 같은 상태면 무변경 200, 표 밖 409 SUPPORT_020)다. 쓰기 응답은 다시 읽은 상세이고 상태 · 사유 · 문의 분류 `category` · 긴급도 `urgency` 는 `{code, name, description}` 이다(분류 기록이 없으면 둘 다 null).
지정 배정(#790) 요청은 `{"assigneeMemberId":"9007199254740993"}` 형태다. 양의 Snowflake 문자열을 보내며, 대기 중 대화 또는 상담 중 대화를 배정할 수 있다.
이미 요청된 담당자면 200 무변경이다. 유효하지 않은 아이디는 400 SUPPORT_121, JSON 타입 오류는 400 SUPPORT_100, 대상이 없거나 배정 자격이 없으면 400 SUPPORT_024 다.
대화 부재는 404 SUPPORT_010, 상태 충돌이나 배정 경합의 패자는 409 SUPPORT_021, 계속되는 낙관 충돌은 409 SUPPORT_013, auth 조회 장애는 503 SUPPORT_503 이다.
어드민 상담 큐의 지정 배정 UI 는 FE 후속 범위다.

운영자 AI 답변 피드백(#472)은 `support.ai-feedback.enabled`(기본 꺼짐 — 꺼지면 경로 없음 404)일 때만 열린다. `POST /api/v1/admin/support/conversations/{id}/messages/{messageId}/feedback` `{reason, memo?}`(CS_MANAGE, 새 피드백 201 · 같은 운영자 · 사유 · 마스킹 메모 재등록 200 `created:false` · 다르면 409 SUPPORT_031 · 그 대화의 AI 답변이 아니면 404 SUPPORT_030) ·
`GET /api/v1/admin/support/message-feedbacks?from=&to=&size=&cursor=`(CS_READ, 서울 날짜 1~92일, 불투명 `nextCursor`, 항목에 AI 답변 저장 본문 `messageContent`) ·
`GET /api/v1/admin/support/feedback/summary?from=&to=`(CS_READ, 모든 사유 0 포함, 대표값 `flaggedMessageCount`) ·
`GET /api/v1/admin/support/conversations/{id}/ai-answers?cursor=0&size=20`(CS_READ, 그 대화의 AI 답변만 순번 오름차순 `{answers:[{messageId, seq, sourceCustomerMessageId, content, createdAt, myFeedback}], hasNext, nextCursor}`,
`myFeedback` 은 요청 운영자 본인 것만 · 없으면 null, 커서 · 크기 · 대화 없음 코드는 어드민 메시지 목록과 같은 SUPPORT_114 · 115 · 010)다. 모두 no-store 이고, 기간 API 검증 코드는 사유 SUPPORT_125 · 메모 126 · 기간 127 · 크기 128 · 커서 129,
읽기 저장소 장애는 503 SUPPORT_504 다. 계약 정본은 support-conversation-guide.md "운영자 피드백 어드민 API".

상담원 대기 목록의 선택적 대기 범위(#473)는 `waitMinMinutes`(포함), `waitMaxMinutes`(제외), `waitAsOf`(예: `2026-12-03T04:00:00Z`)를 받는다. 최소를 생략하면 0분이며, 분 단위 조건 중 하나 이상과 기준 시각을 함께 보낸다. 기준 시각은 UTC 오프셋(`Z` 또는 `+00:00`), 0001~9999년, 마이크로초 정밀도까지 받는다. 범위 조건은 전체 건수와 페이지 조회에 같이 적용된다. 페이지를 이동할 때 같은 기준 시각을 사용한다. 범위·조합 검증에 실패하면 400 `SUPPORT_122`를 반환한다.

상담원 메시지(#471 A3)는 `GET .../{id}/messages?cursor=&size=`(CS_READ, 고객 쪽과 같은 커서 페이지) · `POST .../{id}/messages`(CS_MANAGE, `Idempotency-Key` + `{content}`,
신규 · 재생 모두 200, 내가 맡아 상담 중인 대화가 아니면 409 SUPPORT_023)다. 어드민 응답의 authorType 은 `{code, name, description}` 이다.
대화별 보존 보류(#470)는 `GET .../{id}/retention-holds`(CS_READ) · `POST .../{id}/retention-holds {reason}`(CS_MANAGE, 새로 걸면 201 · 같은 사유 재요청 200 · 다른 사유 409 SUPPORT_032) ·
`POST .../{id}/retention-holds/{holdId}/release {reason}`(CS_MANAGE, 200 · 다른 사유로 이미 풀림 409 SUPPORT_032 · 그 대화의 보류가 아니면 404 SUPPORT_033)다. 세 응답은 모두 `{conversationId, contentErased, activeHold, holds}` 이고 사유는 `{code, name, description}` 이다.
`contentErased=true` 는 이미 지운 본문이 있다는 뜻이라 화면에서 알려야 한다. 잠금 대기 상한 초과는 409 SUPPORT_012(다시 보냄), 검증은 사유 SUPPORT_135 · 해제 사유 136 · 보류 아이디 137 이다. 계약 정본은 support-conversation-guide.md "대화별 보존 보류 (#470)".
필수 support-write 제한의 보호 설정 부재/Redis 장애는 503, 실제 초과만 429 + Retry-After다.
게스트 발급은 아래 B2b-1 절, 대화 생성(B2b-2)·WebSocket(C)은 후속이다. FE #223 계약 검토자는 seonghoho다.


B2a의 locale/channel/status/authorType/message status는 coding-conventions §11의 제어 코드 예외다.
FE는 코드 자체를 문구로 표시하지 않고 언어 선택, 채널 처리, 입력·종료 동작, 말풍선 배치·완료 렌더링에만 사용한다.
표시가 필요하면 FE의 코드별 ko/en 문구로 변환한다. wire 값은 locale=KO|EN, channel=WEB,
대화 status=AI_ACTIVE|WAITING_AGENT|HUMAN_ACTIVE|RESOLVED|CLOSED, authorType=CUSTOMER|AGENT|AI(상담원 답장과 자동 답변 포함),
메시지 status=COMPLETED로 고정하며 각 응답 필드의 Swagger allowableValues에 명시한다.
명칭 변경·삭제는 계약 변경이고, 새 작성자·상태는 후속 API 계약과 FE 처리를 함께 확장한다.
게이트웨이의 /api/v1/support/** 응답도 초기 WebFilter와 커밋 직전 헤더 적용으로 no-store를 보장한다.
서비스에 닿지 않은 401·429·503에도 같은 계약을 적용하며 다른 서비스 경로의 캐시 정책은 바꾸지 않는다.

### 회원 주문 배송 자동 응답 (#222)

- 기존 메시지의 `content`에 `배송 조회 주문번호 4611686018427387904` 또는 `Track order 4611686018427387904` 형태로 13~19자리 주문번호 하나를 명시한다. 인증한 회원의 본인 대화가 AI 상담 중일 때 신규 메시지만 조회한다. 비회원과 멱등 키 재생은 조회하지 않는다. 주문번호에는 기존 개인정보 마스킹을 적용한다.
- 상담 서비스는 인증 회원으로 대화 소유를 확인하고, 대화 행의 회원 아이디로 주문과 송장을 조회한다. 두 내부 경로는 `SERVICE_support-service`만 허용하고 소유를 따로 검증한다. 응답은 `private, no-store`이며 상태 코드 하나 또는 `null`이다. 기존 고객 주문·배송 API의 계약은 유지한다.
- 확인된 상태나 고정 안내는 별도 AI 메시지로 대화 언어에 맞춰 기록한다. 타인 주문과 없는 주문은 같은 안내를 주고, 주문·송장 번호, 도착 예정일, 택배사 추적 정보는 답변에 포함하지 않는다. 의존 서비스 장애 시 최신 고객 메시지가 여전히 AI 상담의 현재 턴이면 `AI_FAILURE`로 이관한다.
- FE는 기존 회원 메시지 조회와 실시간 전달에서 작성자 코드 `AI`로 배송 답변을 받는다. POST 응답 형식은 그대로다. 게시 FAQ 답변도 같은 방식으로 회원·비회원 본인에게 나간다(`support-conversation-guide.md` "게시 FAQ 응답과 사용량 원장"). 근거 없는 AI 메시지는 공개하지 않고, 어드민 대화 이력은 AI 메시지를 숨긴다(예외: AI 답변의 저장 본문은 `support.ai-feedback.enabled` 일 때 #472 개선 목록과 대화의 AI 답변 목록(`.../conversations/{id}/ai-answers`)에 한해 `CS_READ`에 나간다 — `support-conversation-guide.md` "운영자 피드백 어드민 API"). `SUPPORT_SHIPMENT_ANSWER_ENABLED`는 기본 `false`이며 기존 FAQ·모델 설정과 독립이다.

### 공개 상품 자동 응답 (#222)

- 새 경로·필드·오류 코드는 없다. 메시지 POST에 `includeFaqAnswer: true`를 넣고 `content`에 상품 하나를 `상품번호 N`, `product id N` 또는 `/products/N`(17~19자리)으로 명시하면 공개 상품·사이즈표 사실로 답한다. 회원·비회원 모두 대상이고 `SUPPORT_AI_ENABLED`와 `SUPPORT_CATALOG_ANSWER_ENABLED`(둘 다 기본 `false`)가 켜져야 한다.
- 답변은 POST 응답의 `faqAnswer`가 아니라 메시지 조회와 실시간 `message.created`의 `authorType=AI` 메시지로 나간다. 답하지 못하면 상담원 이관(대화 상태 `WAITING_AGENT`)이나 `faqNotice` 고정 안내로 끝난다. FE는 POST 응답에 두 필드가 모두 없으면 실시간 연결이나 메시지 조회로 결과를 확인한다.
- 본문은 줄바꿈이 있는 일반 텍스트다. 상품 이름·옵션 값은 운영자가 입력한 값이므로 HTML로 해석하지 않는다. 판정과 이관 기준은 `support-conversation-guide.md` "공개 상품 답변"이 정본이다.

## 비회원 상담 자격 발급 (#470 PR-B2b-1)

`POST /api/v1/support/guest-sessions` — 본문 없음, 성공 **201** `{token, expiresAt}`(Response 봉투, no-store). 세션 id는 내리지 않는다.
token은 base64url 무패딩 43자로 이 응답에서만 한 번 받으며, expiresAt은 UTC ISO-8601 발급 시각 + 7일(사용해도 연장 없음)이다.
쿠키는 BFF가 세팅하고 이후 B2a 경로에 `X-Support-Guest-Token`으로 싣는다. BFF는 인증 쿠키가 전혀 없을 때만 이 API를 부른다.

| 상황 | 상태 · 코드 |
|---|---|
| 발급 성공 | 201 |
| 유효한 회원 · 운영자 JWT | 403 (발급하지 않는다) |
| 잘못되거나 만료된 bearer | 401 (익명으로 대체하지 않는다) |
| 발급 한도 초과(`support-guest-session`, 기본 분당 6 · burst 3) | 429 `GATEWAY_006` + `Retry-After` |
| 제한 설정 꺼짐(client-ip 기본 OFF 포함) · 주체 불명 · Redis 장애 | 503 `GATEWAY_002` (닫힌 기본값) |
| 드문 지문 충돌 | 409 `GUEST_SESSION_003` (새 요청으로 재시도) |

계약 정본은 support-guest-session-guide.md의 B2b-1 절, 보호 조건은 security-guide.md §15다.
