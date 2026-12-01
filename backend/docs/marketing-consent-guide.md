# 마케팅 동의 조회 계약 (#230 PR-A)

auth-service가 고객 정보 수정(`PATCH /api/v1/members/me`)과 가입에서 저장한 `member_agreement` 이력이 정본이다.
이번 범위는 발송 담당 서비스가 최신 동의를 일괄 확인할 internal API다. 캠페인 등록·실제 발송 연결은 후속 작업이다.

## 요청과 응답

`POST /internal/v1/marketing-consents/query`는 operations-service 서비스 토큰만 받는다. 사용자 access 토큰은 ADMIN도 401 `SECURITY_007`,
다른 서비스는 403 `SECURITY_005`다. Swagger 고객/어드민 그룹과 외부 게이트웨이 라우트에는 노출하지 않는다.

```json
{"memberIds": [2, 1, 2, 3]}
```

중복을 포함한 원문 목록은 1~100개이며 각 ID는 null이 아닌 양수 long이다. 중복은 첫 등장만 남기고 요청 순서를 유지한다.
응답은 공통 `Response` 봉투의 `dataBody`에 다음 목록을 담는다. ID는 Presenter에서 문자열로 변환한다.

```json
{"members": [{"memberId": "2", "marketingAgreed": true}, {"memberId": "1", "marketingAgreed": false}, {"memberId": "3", "marketingAgreed": false}]}
```

이 API는 상태 판정이라 요청 ID를 누락시키지 않는다. 없는 회원, ADMIN, `deactivated_at`이 있는 계정, 동의 이력 없음, 거절·철회는 모두 false다.
이름·이메일·전화·계정 존재 여부 별도 필드·약관 본문·동의 원문은 반환하지 않는다. 요청 ID 목록을 URL에 넣지 않는 본문형 조회로 둔다.
요청·응답 본문을 운영 로그에 추가하지 않는다.

## 최신 판정과 질의

MARKETING 유형 중 `created_at`이 가장 최근인 행을 고르고, 같은 시각이면 가장 큰 이력 ID를 고른다. 현재 프로필 조회의 정렬과 같다.
과거에 true였더라도 그 뒤 false가 있으면 false다. 이후 다시 동의하면 새 true가 최신 상태가 된다. 다른 약관 유형의 이력은 영향을 주지 않는다.

`MarketingConsentQueryAdapter`는 기존 `member_agreement(member_id, agreement_type)` 인덱스의 선두 조건과 회원 PK로 범위를 좁히는 단일 JPQL로
회원 존재·CUSTOMER 역할·비활성화 시각과 최신 true 여부를 확인한다. 회원별 반복 조회를 하지 않고 회원 버전·동의 이력을 수정하지 않는다.
엔티티·인덱스·스키마 변경은 없다. PostgreSQL 실행 계획 실측은 이번 범위의 근거에 포함하지 않는다.

## 발송 서비스 후속 계약

- 이 응답은 조회 문장 시점의 스냅숏이다. 조회 후 철회와 실제 외부 발송을 원자적으로 묶지 않는다.
- 발송 실행 직전에 조회하고 false·응답 누락·조회 실패는 발송 보류로 처리한다. 예약 당시 동의 상태만으로 보내지 않는다.
- 채널별 수신 동의, 야간·빈도 제한, 운영자 승인, 중복 발송 방지와 실패 재시도는 발송 서비스의 별도 정책으로 구현한다.
- 현재 MARKETING 하나의 저장 상태만 제공한다. 채널별 동의나 발송 조건을 이 boolean 하나로 새로 결정하지 않는다.
- 조회 후 철회 경합까지 처리하는 발송 프로토콜과 실발송 검증이 완료될 때까지 #230 전체를 완료 처리하지 않는다.

## 검증 범위

MVC는 호출 서비스·목록/원소 검증·응답 필드와 100개 경계를 본다. 실제 서명 토큰 스모크는 operations만 허용되는지 검증한다.
H2와 PostgreSQL 17의 공통 DB 계약은 철회·재동의·시각/ID 경계·회원/역할 제외·중복과 순서·SQL 1회·회원 버전 불변을 확인한다.
Docker 없는 로컬의 PostgreSQL 계약은 skip으로 구분하고 CI에서 실행한다.

## 관리자 수신자 미리보기 (#230 PR-B)

operations-service의 `POST /api/v1/admin/campaigns/recipient-previews`는 `AdminAuthority.CS_READ`(ADMIN · OWNER · MANAGER · STAFF — 회원 목록과 같은 노출 수준, 저장 · 발송 없음)다(`security-guide.md` §3-1).
요청은 위 internal API와 같은 `{memberIds}`이며, 중복 포함 1~100개·원소 양수 필수다. 400 검증 코드는
`CAMPAIGN_101`(필수), `CAMPAIGN_102`(최대100), `CAMPAIGN_103`(원소 null·0·음수)이고 깨진 JSON은 `CAMPAIGN_100`이다.
공통 `Response`의 `dataBody`는 다음과 같다.

```json
{"recipientCount":2,"agreedCount":1,"excludedCount":1,"members":[{"memberId":"2","marketingAgreed":true},{"memberId":"1","marketingAgreed":false}]}
```

첫 등장 순서로 중복 제거한 전체 수·동의 수·제외 수다. auth 서비스 토큰으로 한 번 호출하며 요청자 access 토큰을 전달하지 않는다.
응답 순서와 무관하게 요청 순서를 유지한다. 성공 봉투·목록·Boolean 필수, 요청 집합과 응답 집합이 정확히 같아야 한다.
누락·중복·미요청·잘못된 ID·null 상태, 원격401/403/404/5xx·timeout·서킷 오픈은 모두503 `CAMPAIGN_001`이다.
원격 메시지·원문을 반환하거나 로그에 남기지 않는다. 기본 connect2초/read3초, `auth-service` 서킷, 자동 재시도 없음이다.
Facade는 원격 I/O를 DB 트랜잭션으로 감싸지 않는다. 업무 도달 후 성공·실패는 `CAMPAIGN_RECIPIENT_PREVIEW` 감사로 기록한다.

FE는 동의 확인 결과와 제외 인원을 보여 줄 수 있다. 조회 시점의 미리보기이며 발송 승인·예약·실행 보장이 아니다.
100개 이하의 단일 호출 조회로 한정하며, 영속 캠페인·배치 작업·실제 전송·동의 수정은 수행하지 않는다.
발송 직전 재검증과 철회 경합·채널·야간·빈도·중복·승인 정책은 위 후속 계약에 남는다.

## 시나리오 발송 예약 골격 (#230 PR-C1)

operations-service `campaign` 컨텍스트가 마케팅 시나리오 트리거를 받아 **수신 동의 고객만** 발송을 예약하고, 실행 직전에 다시 확인해 철회했으면 멈춘다.
발송 채널(이메일 · 알림톡)은 스텁이다 — 고객에게 아무것도 나가지 않는다. 제공사 연동은 C3, 채널별 · 야간 별도 동의 관리는 auth C2 다.
기능은 **기본 OFF**(`MARKETING_DELIVERY_ENABLED`)이고 켜는 순서는 [deploy-guide.md](deploy-guide.md) "마케팅 발송 예약 활성화" 절이다.

- **트리거 계약** — 토픽 `<ns>.order.marketing-trigger` · `<ns>.product.marketing-trigger`(키는 회원 아이디), 컨슈머 그룹 `<ns>.operations.marketing-trigger`.
  페이로드 v1 은 `{scenario, memberId(문자열), subjectKey, occurredAt}` 이다. 이름 · 연락처 · 이메일 · 주소 · 상품명 · 금액을 싣지 않는다.
  시나리오는 `ABANDONED_CART`(발행 order #839) · `RESTOCK`(발행 product #229) · `NEW_PRODUCT` · `BIRTHDAY_COUPON` · `FIRST_PURCHASE_COUPON` · `REPURCHASE_COUPON` 이다.
  `subjectKey` 는 `[A-Za-z0-9:_-]{1,100}`(예: `sku:42`)이고 같은 시나리오 · 회원 · 대상은 한 번만 예약된다(유니크 키 — inbox 를 두지 않는다).
  **유니크 키는 영구적이다** — 같은 대상에 다시 보낼 수 있는 시나리오(재입고 · 장바구니 이탈 등)는 생산자가 `subjectKey` 에 회차를 넣는다
  (예: 재입고 `sku:42:r3` — SKU 42 의 세 번째 재입고, 장바구니 `cart:<판정 단위>`). 같은 회차의 재발행은 한 건으로 합쳐지고, 새 회차는 새 예약이 된다.
  회차는 생산자가 자기 원장으로 정한다(product 재입고 사건 번호 등).
  **eventId 는 페이로드에 두지 않는다** — 공통 봉투(`EventEnvelope.eventId`, 헤더 `cf-event-id`)가 이미 이벤트마다 UUID 를 갖고 있어
  재전송 추적 · DLT 대조는 그 값으로 한다(DLT 예외 메시지에도 봉투 eventId 만 남긴다). 업무 멱등은 위 유니크 키가 맡는다.
  모르는 시나리오 · 버전 · 형식 오류는 바로 DLT, 동의 조회 실패 · DB 오류는 재시도 뒤 DLT 다. 예외 메시지에 회원 아이디 · 대상 키를 싣지 않는다.
- **광고성 판정** — 모든 시나리오를 광고성으로 보고 MARKETING 동의를 필수로 한다(보수적). 재입고처럼 고객이 신청한 정보성 안내는 법무 확인 뒤 시나리오 플래그로 연다.
- **예약** — 트리거마다 이 문서 위의 internal 조회로 동의를 확인한다(DB 트랜잭션 밖). 동의가 없으면 행을 만들지 않는다. 있으면 `operations.marketing_delivery` 행과
  실행 작업(job `MARKETING_DELIVERY`, payload 는 예약 아이디뿐, 멱등 키 `marketing-delivery:<id>`)을 한 트랜잭션에 쓴다. 실행 시각은 지금이고 야간 창에 걸리면 창이 끝나는 시각이다.
- **야간 제한** — 창(기본 21:00~08:00, 시작 포함 · 끝 제외)과 시간대(`MARKETING_DELIVERY_ZONE`, 매장 시간대)는 설정값이다. C1 은 야간 별도 동의와 상관없이 창 안에 보내지 않는다.
  실행 시점이 창 안이면(작업 지연) 보내지 않고 작업 재시도로 넘기고, 시도(3회)가 다하면 예약은 보내지 않은 채 `SCHEDULED` 로 남는다.
- **실행** — 끝난 예약은 아무것도 하지 않는다(재시도 멱등). 게이트가 꺼져 있으면 보내지 않고 실패로 끝낸다. **실행 직전 동의를 다시 조회한다** — 철회 · 탈퇴 · 응답 누락이면
  `SKIPPED_NO_CONSENT` 로 멈추고, 조회 실패는 보내지 않고 재시도한다. 동의가 있으면 채널에 넘기고 `STUB_ACCEPTED` 로 끝낸다. 상태 기록은 `@Version` 조건부라 한 번만 끝난다.
- **스텁 구분** — `STUB_ACCEPTED` 는 스텁이 받았다는 뜻이지 실제 발송이 아니다. 지표는 `marketing.delivery.stub.accepted`(시나리오 태그)이고 로그는 예약 아이디 · 시나리오만 남긴다.
  C3 의 실제 어댑터는 예약 아이디를 제공사 멱등 키로 넘겨, 상태 기록 전에 실패해 다시 실행돼도 같은 고객에게 두 번 나가지 않게 한다.
- **개인정보** — 저장 칸은 회원 아이디 · 시나리오 · 대상 키 · 실행 시각 · 상태 · 끝난 시각 · 버전뿐이다(시험으로 고정). 연락처는 C3 채널이 발송 직전에 읽고 저장 · 로그에 남기지 않는다.
- **범위 밖** — 어드민 발송 조회 API(`GET /api/v1/admin/campaigns/{id}/deliveries`) · 캠페인 CRUD · 빈도 제한 · 실발송 재시도 이력은 C3 다.

### 장바구니 이탈 후보와 outbox 기록 (#839 첫 조각)

order-service는 회원별로 현재 장바구니 변경 회차와 마지막 활동 시각을 `orders.cart_abandonment_state`에 보관하는 계약을 둔다.
회원 ID가 양수이고, 예상 회차가 현재 회차와 일치하며, 지금도 장바구니에 줄이 있고, 마지막 활동 시각이 `현재 시각 - 유휴 기간` 이하일 때만
후보가 된다. 비회원 장바구니는 클라이언트에만 남는다. 한 트랜잭션에서 회원 회차 행을 잠그고 기존 order outbox에 `ABANDONED_CART`를 기록한 뒤 같은
회차에 기록 시각을 남긴다. `subjectKey`는 `cart:<불투명 회차 UUID>`다. 발행이 끝난 outbox 행의 보존 기간이 지나도 회차의 기록 시각으로 중복 기록을 막는다.
릴레이는 at-least-once여서 같은 봉투를 다시 보낼 수 있으며, C1은 시나리오·회원·대상 키로 예약을 한 번만 만든다.

### 장바구니 변경과 회차 갱신 (#839 두 번째 조각)

배포 전에 기존 #962 운영 DDL의 `orders.cart_abandonment_state` 테이블과 제약이 적용됐는지 확인한다. 이 조각부터 장바구니 쓰기가 해당 테이블을 사용한다.
롤링 배포나 롤백으로 구버전 쓰기 인스턴스가 혼재하면 일부 장바구니 변경이 회차에 반영되지 않는다. 스케줄 활성화 전에 새 쓰기 경계로 전체를 전환하고,
혼재 기간의 회차는 전환 완료 이후 첫 유효 변경 전까지 후보에서 제외하는 등 적격 기준을 후속에서 정한다.

장바구니의 DB 쓰기 트랜잭션은 회원별 회차 행을 준비하고 잠근 뒤 줄을 읽거나 변경한다. 대상 회원의 첫 변경이 겹치면 충돌 무시 INSERT와
기존 후보 판정과 같은 행 잠금으로 순서를 정한다. 담기, 실제 수량 변경, 삭제, 하나 이상 줄을 바꾼 병합은 새 회차와 활동 시각을 기록하고
이전 outbox 기록 표식을 지운다. 마지막 줄 삭제도 이전 회차를 무효화하고 다음 변경이 잠글 행을 보존한다. 빈 장바구니는 후보에서 제외한다.

수량이 같거나 병합에서 바뀐 줄이 없으면 기존 회차를 유지한다. 이때 트랜잭션이 새로 만든 준비 행은 없애므로 기존 장바구니는 첫 실제 변경부터
참여한다. 실패 시 줄 변경과 회차 변경이 함께 롤백된다. 같은 회원의 쓰기 구간이 순차 실행되어 기존 409 충돌 창은 줄며, 기존 검증과
낙관적 락·유니크 키 처리를 유지한다.

자동 생산은 휴면 상태다. 후속 주문 생성 성공 훅은 마지막 활동 이후 같은 회원의 회차를 원자적으로 중단한다. 직접 구매도 중단 기준에 포함하며
SKU로 장바구니 출처를 추정하지 않는다. 주문 생성의 별도 트랜잭션과 요청 lease, 완료 재생이 새 회차에 미치는 영향은 그 연결에서 검증한다.
운영 스케줄을 연결하기 전에 operations가 전송 직전 현재 유효 회차와 최신 마케팅 수신 동의를 모두 확인하고, 회차가 바뀌거나 철회되면 멈추며
조회 실패 시 전송을 보류하는 계약이 필요하다. 마지막 원격 확인과 실제 전송 사이의 주문 전환은 서비스 간 경합으로 남는다.

## 수신 동의 · 철회 관리 (#230 C2)

auth-service 가 광고성 정보 수신 동의의 정본이다. 동의 이력(`member_agreement`, 추가만 한다)의 유형별 최신 행이 현재 상태다.

- **야간 별도 동의** — 유형 `MARKETING_NIGHT`(야간 21:00~08:00 광고성 정보 수신, 선택)를 둔다. 마케팅(`MARKETING`) 동의가 있을 때만 동의할 수 있고 마케팅을 철회하면 함께 철회 행을 남긴다.
  가입 때는 받지 않는다(가입 이력은 지금처럼 3줄). 약관 버전은 마케팅 약관 버전(`auth.agreement.versions.marketing`)을 쓴다. 동의 문구는 FE · 법무가 정한다.
- **동의 화면 API** — `PUT /api/v1/members/me/marketing-consent` 본문 `{marketing, night}`(둘 다 필수). 바뀐 유형만 이력을 한 줄씩 남기고(마케팅 먼저),
  같은 값이면 남기지 않는다(`changed:false`). 응답 `{marketingAgreed, nightAgreed, changed, processedAt}` 은 화면의 처리 결과 안내에 쓴다.
  바뀐 것이 있으면 읽은 회원 버전으로 버전을 올려 같은 화면의 동시 저장 중 늦은 쪽은 409 `AUTH_004` 이고 이력도 롤백된다.
- **내 정보 수정** — `PATCH /api/v1/members/me` 의 `marketingAgreed` 도 같은 규칙(같은 Processor)을 쓴다. 응답 · 동작은 그대로이고, 철회하면 야간도 철회되는 것만 더해졌다.
- **처리 결과 통지 기록** — 이력 행(유형 · 동의 여부 · 약관 버전 · 시각)이 동의 · 철회 처리 결과의 기록이다. 별도 표를 두지 않는다.
  법정 통지(처리 결과를 고객에게 알림)는 C3 의 채널 발송으로 한다 — C2 는 응답 · 이력만 남긴다.
- **발송 쪽 조회** — 일괄 조회 항목에 `nightAgreed` 를 추가했다(하위 호환, 마케팅이 false 면 false). operations C1 은 아직 이 값을 쓰지 않고 야간에 일괄 보내지 않는다.
- **2년 재확인 대상** — `POST /internal/v1/marketing-consents/reconfirm-targets`(operations 전용) 는 최신 마케팅 동의 또는 재확인 응답 중 늦은 시각이
  재확인 주기(`auth.marketing-consent.reconfirm-period`, 기본 `P2Y`)보다 오래된 활성 고객을 조회한다. 최신 마케팅 이력이 철회면 제외한다.
  회원 아이디와 기준 시각(`agreedAt`)만 반환한다. 기준 시각이 UTC 기준 조회 시각에서 주기를 뺀 값과 같으면 아직 대상에 포함하지 않는다.
  재확인 안내 발송과 발송 이력은 operations C3 가 관리한다.
- **사용자 결정 필요(권장값으로 구현)** — ① 야간 별도 동의 문구 · 범위(전자우편의 야간 제한 적용 여부 해석 포함) ② 재확인 주기 2년 해석 ③ 법정 통지를 C3 채널 발송으로 충족하는지
  ④ 채널별(이메일 / 문자 · 알림톡) 동의 분리 여부 — 지금은 나누지 않는다.

## 수신 동의 재확인 응답 (#867)

- 고객이 안내 화면에서 계속 받기를 선택하면 `POST /api/v1/members/me/marketing-consent/reconfirmations` 를 호출한다. 요청 본문 없이 인증된 고객 본인에게 적용한다.
  최신 마케팅 동의가 있고 주기가 지났으면 응답 이력에 당시 동의의 약관 버전을 복사한다. 동의가 없거나 철회했거나 아직 주기가 지나지 않았으면 200으로 끝내고 이력을 추가하지 않는다.
- 응답은 `member_agreement` 에 `MARKETING`, `agreed=true`, `reconfirmed=true` 인 행으로 추가한다. 해당 행의 `created_at` 부터 주기를 다시 계산한다.
  동의 여부와 야간 수신 상태는 그대로이며 C3a 동의 변경 이벤트는 발행하지 않는다. 일반 동의 저장의 동일 값 요청도 계속 이력을 남기지 않는다.
  철회와 응답처럼 회원 버전을 동시에 갱신하는 요청은 뒤늦게 저장하는 쪽이 409 `AUTH_004` 를 받고 이력 추가가 롤백된다.
- 배포 전 `auth.member_agreement` 에 nullable `reconfirmed` 컬럼을 먼저 추가한다. 기존 이력은 null을 유지한다. FE는 auth 배포 후 계속 받기 버튼을 인증된 고객 API에 연결한다.

## 처리 결과 통지 이벤트 (#230 C3a)

광고성 정보 수신 동의 · 거부 · 철회를 처리하면 14일 안에 처리 결과를 알려야 한다(정보통신망법 §50⑦, 시행령 §62의2 — 법무 확인 대상). auth 는 처리 사실을 이벤트로 내고,
고객에게 보내는 통지는 operations 가 한다(#230 C3b — 채널 · 문구 · 대상은 사용자 · 법무 결정 뒤). 정기 재확인 안내(§50⑧)는 #230 C3c 다.

- **발행** — 마케팅 · 야간 동의 여부를 기록하는 경로가 **같은 트랜잭션**에서 auth outbox(`auth.outbox`)에 행마다 한 건을 남긴다. 이력이 롤백되면 이벤트도 없다.
  경로는 `source` 코드로 구분한다: `SIGN_UP`(이메일 가입) · `SOCIAL_SIGN_UP`(소셜 가입) · `CONSENT_SETTINGS`(동의 화면) · `PROFILE`(내 정보 수정).
  가입 때의 거부(`agreed:false`)도 내보낸다 — 통지할지는 받는 쪽이 정한다. 같은 값이라 이력을 남기지 않은 요청은 이벤트도 없다.
- **토픽 · 키** — `<ns>.auth.marketing-consent-changed`(+ `.dlt`, `docker/kafka/topics.txt`), 키는 회원 아이디라 같은 회원의 처리가 순서대로 간다.
- **페이로드 v1** — `memberId` · `agreementId`(이력 행 아이디 — 받는 쪽 멱등 키) · `type`(`MARKETING` · `MARKETING_NIGHT`) · `agreed` · `termsVersion` ·
  `source` · `processedAt`(통지의 처리 일자). 이메일 · 이름 · 전화는 싣지 않는다 — 받는 쪽이 발송 직전에 읽는다(코덱 금지 필드가 이름으로도 막는다).
- **설정** — `MESSAGING_ENABLED`(기본 false). 꺼져 있어도 outbox 에는 쌓이고 릴레이만 멈춘다. 운영 DDL(`auth.outbox` · `auth.shedlock`)은 **auth 배포 전**에
  적용한다 — 없으면 회원가입이 500 이다(deploy-guide.md 메시징 절).
- **연락처** — 소셜 가입은 이메일이 없으면 가입을 막으므로(`SOCIAL_EMAIL_REQUIRED`) 모든 고객 회원에게 이메일이 있다. 통지 채널 결정(#230 C3b)의 전제다.
