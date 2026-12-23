# 마케팅 동의 조회 계약 (#230 PR-A)

auth-service가 고객 정보 수정(`PATCH /api/v1/members/me`)과 가입에서 저장한 `member_agreement` 이력이 정본이다.
이번 범위는 발송 담당 서비스가 최신 동의를 일괄 확인할 internal API다. 캠페인 등록·상태 관리는 [어드민 캠페인 관리](#어드민-캠페인-관리-230) 절이고, 실제 발송 연결은 후속 작업이다.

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
- 발송 실행 직전에 동의를 다시 조회한다. 유효한 false 응답은 채널 호출 없이 예약을 종료한다.
  조회 실패나 누락 등 불완전한 응답은 발송을 보류하고 작업을 재시도한다.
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
- **쿠폰 시나리오 보류 (#230)** — `BIRTHDAY_COUPON` · `FIRST_PURCHASE_COUPON` · `REPURCHASE_COUPON`은 쿠폰 발급 원천 · 할인 조건 · 예산 · 발급과 안내의 순서가 확정되지 않았다.
  기능이 켜져 있어도 예약 진입점에서 동의 조회 전에 `SKIPPED_UNCONFIRMED_COUPON`으로 끝내고 예약과 작업을 만들지 않는다.
  진입점이 막기 전에 만들어진 `SCHEDULED` 예약은 실행에서 기능 ON 확인 직후 동의 조회 · 장바구니 조회 · 채널 호출 없이 재시도하지 않는 실패
  `MARKETING_COUPON_UNCONFIRMED`로 끝나고 예약은 `SCHEDULED` 그대로 남는다(새 상태 · DDL 없음). 판정은 `MarketingScenario.requiresCouponIssuance()`다 — 새 시나리오를 더하면 컴파일이 멈춘다.
  쿠폰 발급 계약이 정해지면 발급 확정 뒤에만 안내를 예약하는 경로로 연다. AI가 할인율 · 예산을 정하지 않는다.
- **광고성 판정** — 모든 시나리오를 광고성으로 보고 MARKETING 동의를 필수로 한다(보수적). 재입고처럼 고객이 신청한 정보성 안내는 법무 확인 뒤 시나리오 플래그로 연다.
- **예약** — 예약 대상 시나리오의 신규 트리거는 이 문서 위의 internal 조회로 동의를 확인한다(DB 트랜잭션 밖). 동의가 없으면 행을 만들지 않는다. 있으면 `operations.marketing_delivery` 행과
  실행 작업(job `MARKETING_DELIVERY`, payload 는 예약 아이디뿐, 멱등 키 `marketing-delivery:<id>`)을 한 트랜잭션에 쓴다. 실행 시각은 지금이고 야간 창에 걸리면 창이 끝나는 시각이다.
- **야간 제한** — 창(기본 21:00~08:00, 시작 포함 · 끝 제외)과 시간대(`MARKETING_DELIVERY_ZONE`, 매장 시간대)는 설정값이다. C1 은 야간 별도 동의와 상관없이 창 안에 보내지 않는다.
  실행 시점이 창 안이면(작업 지연) 보내지 않고 작업 재시도로 넘기고, 시도(3회)가 다하면 예약은 보내지 않은 채 `SCHEDULED` 로 남는다.
- **실행** — 종료된 예약은 채널을 다시 호출하지 않는다. 기능이 꺼져 있으면 작업은 실패로 끝난다. 실행 직전에 DB 트랜잭션 밖에서 동의를 한 번 조회한다.
  조회 실패·불완전한 응답은 발송을 보류하고 작업을 재시도한다. 동의가 있으면 조회와 체크포인트 뒤 발송 선점 시각에 야간 창을 다시 확인한다.
  창에 진입했으면 예약을 그대로 두고 기존 작업 재시도를 따르며, 다음 실행에서는 최신 동의를 다시 조회한다.
  창 밖에서는 `OUTCOME_UNKNOWN` 저장을 먼저 커밋한 실행만 채널을 호출한다(#1180).
- **미동의 종료 기록** — 철회·탈퇴 등으로 false가 돌아오면 응답 이후의 완료 시각(`finishedAt` / `finished_at`)과 `SKIPPED_NO_CONSENT`를 같은 예약 행에 기록한다.
  채널 호출 전 동의 판정 저장에서 버전 충돌이 나면 같은 예약을 다시 읽는다. 이미 `SKIPPED_NO_CONSENT`로 종료된 경우에만 그 실행도 성공으로 끝난다.
  재전달과 이후 재동의에도 그 예약의 상태·완료 시각·버전을 보존한다.
  Auth 조회 이후의 철회와 채널 호출 사이에는 서비스 간 경합이 남는다.
- **장바구니 무효 종료 기록** — `ABANDONED_CART` 예약은 동의가 있을 때만 이어서 order-service 회차를 확인한다([발송 직전 장바구니 회차 확인](#발송-직전-장바구니-회차-확인-230)).
  `false`면 `SKIPPED_CART_INACTIVE`와 완료 시각을 같은 예약 행에 기록하고 채널을 부르지 않는다. 버전 충돌 시 이미 두 미발송 종료(`SKIPPED_NO_CONSENT` · `SKIPPED_CART_INACTIVE`) 중 하나로 끝났으면 성공으로 끝난다.
- **스텁 구분** — `STUB_ACCEPTED` 는 스텁이 받았다는 뜻이지 실제 발송이 아니다. 지표는 `marketing.delivery.stub.accepted`(시나리오 태그)이고 로그는 예약 아이디 · 시나리오만 남긴다.
  C3의 실제 어댑터는 예약 아이디를 제공사 멱등 키로 사용한다.
- **개인정보** — 저장 칸은 회원 아이디 · 시나리오 · 대상 키 · 실행 시각 · 상태 · 끝난 시각 · 버전뿐이다(시험으로 고정). 연락처는 C3 채널이 발송 직전에 읽고 저장 · 로그에 남기지 않는다.
- **범위 밖** — 예약의 캠페인 귀속 · 어드민 발송 조회 API(`GET /api/v1/admin/campaigns/{id}/deliveries`) · 실발송 재시도 이력은 후속이다. 캠페인 등록 · 상태는 [어드민 캠페인 관리](#어드민-캠페인-관리-230) 절이다.
  회원별 빈도 제한은 [회원별 발송 빈도 제한](#회원별-발송-빈도-제한-230) 절이다(기본 OFF).

### 신상품 알림의 최초 공개와 수신 대상 전제 (#230)

`NEW_PRODUCT`는 Operations가 읽을 수 있는 시나리오 값이다. 현재 확인된 마케팅 트리거 발행 원천은 Order의 장바구니 이탈과 Product의 재입고다.

| 항목 | 현재 근거 | 연결 전 결정 |
| --- | --- | --- |
| 최초 공개 | Product의 `ProductWriteProcessor`는 등록 시 `visible`을 저장하고 `ProductHeaderUpdateProcessor`는 그 값을 갱신한다. 고객 조회는 `ProductCustomRepositoryImpl`에서 현재 노출 상태와 삭제 여부를 확인한다. 상품의 생성·수정 시각과 일반 상품 변경 감사 기록으로는 최초 공개와 숨김 후 재노출을 구분할 수 없다. | Product가 소유하는 최초 고객 공개의 조건·단위와 커밋 시점을 확정한다. 반복 저장·재노출·재시작에도 같은 공개를 식별할 키와, 최초 공개 근거가 없는 기존 상품의 처리 기준을 정한다. |
| 수신 대상 | Operations의 트리거는 이미 정해진 회원 ID 한 건을 받는다. Auth의 최신 동의 조회는 주어진 ID의 활성 고객 여부와 마케팅 동의를 확인하며, 관리자 미리보기도 주어진 목록만 확인한다. 재확인 안내 대상 조회는 자체 목적과 주기 조건을 적용한다. #230에는 신상품에 적용할 별도 수신 범위 승인이 없다. | 상품에 대해 어떤 고객을 포함하는지, 대상 선정·승인 책임과 정본, 선정 시점과 실행 전 대상 변경 시 처리 기준을 확정한다. 승인된 범위와 최신 `MARKETING` 동의를 모두 충족해야 예약할 수 있다. 전 회원 발송과 새 마케팅 목적은 범위 밖이다. |

기존 소비 경로는 `MarketingTriggerEventListener` → `MarketingTriggerFacade` → `MarketingDeliveryJobProcessor`다.
입력은 회원별 v1 트리거다. 예약 시 최신 동의를 확인하고 같은 트랜잭션에서 예약·작업을 기록한다. 시나리오·회원·대상 키의 유니크 제약이 중복 예약을 막는다.
실행 직전 미동의는 `SKIPPED_NO_CONSENT`, 조회 실패는 기존 작업 재시도로 처리한다. 매장 시간대의 야간 창 안에서는 예약 시 실행 시각을 창 끝으로 미루고,
실행 시에는 채널 선점 전에 다시 확인한다. 기능이 켜져 있어도 최초 공개 원천과 수신 범위가 미확정인 `NEW_PRODUCT`는 예약 진입점에서 `SKIPPED_UNCONFIRMED_ELIGIBILITY`로 처리한다.
동의 조회 전에 종료하고 예약과 작업을 만들지 않는다. 두 선행 조건이 확정되면 그 근거를 검증할 수 있는 발행 경로를 연결한다.

**선행 조건 확정 후 합성 검증**

1. Product에서 실제 최초 공개를 커밋할 때만 최초 공개 사실이 한 건 확정되는지 검증한다. 비공개 생성, 롤백, 기존 공개 상품 수정, 숨김 후 재노출, 동시 변경과 재처리를 검증한다. 최초 공개 근거가 불명확한 기존 상품은 처리 기준이 확정되기 전까지 트리거를 만들지 않는다.
2. 최초 공개 사실과 승인된 수신 범위가 모두 확인된 경우에만 회원별 트리거를 연결하고, 최신 동의 고객만 예약하는지 검증한다. 범위 밖의 동의 고객, 범위 안의 미동의·철회·탈퇴 고객, 승인 근거를 확인할 수 없는 경우에는 예약과 작업이 0건이어야 한다. 실행 전 대상이 바뀌는 경우는 확정된 재검증 기준으로 판정한다.
3. `MarketingDeliveryRoundtripPostgresTest`와 `MarketingDeliveryFlowTest`의 기존 Kafka·PostgreSQL 및 시계 제어 시험을 참고한다. 같은 최초 공개와 회원에 대해 중복 발행·작업 재전달 후에도 예약·작업은 각각 1건이어야 한다. 야간 창 밖에서 실행 시점에도 적격이면 스텁을 정확히 1회 호출하고 `STUB_ACCEPTED`로 기록한다. 예약 후 철회 시에는 같은 예약을 `SKIPPED_NO_CONSENT`로 기록하고 스텁 호출은 0회여야 한다. 야간 및 일시적 동의 조회 실패 동안 발송을 보류하고 재개 시 최신 동의를 다시 조회하는지도 확인한다.

### 예약 결과 내부 조회 (#230)

- Operations의 campaign 컨텍스트에서 Java 유스케이스로 예약 원장의 커밋된 상태를 조회한다. 고객·어드민·서비스 간 HTTP 경로는 제공하지 않는다. 기존 미리보기의 `CS_READ`와 작업 조회 권한은 각 기능에 적용된다. 캠페인별 이력의 열람 권한과 소유 범위를 먼저 정해야 공개할 수 있다.
- 예약 **생성 시각**의 `[createdFromInclusive, createdToExclusive)`를 PostgreSQL에 저장되는 마이크로초 정밀도로 명시한다. 범위는 최대 31일이며 한 페이지는 1~100건이다. 같은 검색 조건에서 다음 커서로 이어 읽는다. 생성 시각·예약 ID 내림차순으로 읽고, 생성 시각이 같으면 예약 ID로 순서를 가른다. 각 페이지는 독립 읽기 트랜잭션에서 조회 시점에 커밋된 상태를 읽는다. 조회 도중 상태 필터의 대상이 바뀔 수 있다.
- `MarketingDeliveryHistoryUseCase.read`는 예약 ID·시나리오·생성/예정/종료 시각·저장 상태만 읽는다. `STUB_ACCEPTED`와 `TEST_ACCEPTED`는 각각 스텁·시험 수락을 기록한다. 고객 도달 정보는 원장에 없다. `SKIPPED_NO_CONSENT`는 철회 등을 포함한 실행 직전 미동의다. `SKIPPED_CART_INACTIVE`는 장바구니 이탈 예약의 회차가 실행 직전에 무효(교체·빈 장바구니·주문 전환)였다는 뜻이다. `OUTCOME_UNKNOWN`은 결과를 확정하지 못했다는 뜻이며, 종료 시각은 외부 호출 전에 기록될 수 있다. `SCHEDULED`만으로 현재 작업의 대기·재시도 상태를 판정할 수 없다.
- 이메일·알림톡 등 채널 종류, 캠페인 ID, 공급사 응답 및 시도 이력을 원장에 저장하지 않는다. 채널 검색과 실제 전달 이력은 별도 계약이 필요하다. 운영 목록을 열기 전에 검색 인덱스 및 조회 계획도 검토한다.

### 예약과 자동 작업 상태 내부 조회 (#230)

- `MarketingDeliveryHistoryUseCase.readWithExecution`은 같은 예약 페이지와 예약 ID별 자동 작업 상태 맵을 반환한다. 상태 필터는 예약 원장에 적용한다. 별도 읽기 전용 `REPEATABLE_READ` 트랜잭션에서 두 조회가 페이지의 한 스냅숏을 공유한다.
- 반환한 예약의 등록 키(`marketing-delivery:<id>`)를 모아 `MARKETING_DELIVERY` 시스템 작업만 한 번 조회한다. 빈 페이지는 작업을 조회하지 않는다. 같은 종류·키의 시스템 행이 정확히 한 건일 때만 상태가 담긴다. 작업이 없거나 시스템 행이 여러 건이면 맵에 예약 ID가 없다.
- 작업 상태는 `QUEUED`, `RETRY_WAITING`, `RUNNING`, `FAILED`, `SUCCEEDED`, `CANCELLED` 중 하나다. 저장된 대기 상태(`QUEUED`)에 오류 코드가 존재하면 `RETRY_WAITING`이다. 작업 조회는 등록 키·상태·오류 코드 존재 여부만 읽으며, 결과에는 예약 ID와 작업 상태만 담는다.
- `FAILED`는 자동 작업이 최종 실패했다는 뜻이다. 재시도 중이거나 재시도가 소진된 경우에도 예약 원장의 `SCHEDULED` 또는 `OUTCOME_UNKNOWN` 상태는 그대로 해석한다. 채널 결과는 예약 원장에서 읽는다.

### 어드민 캠페인 관리 (#230)

어드민이 시나리오별 캠페인(이름 · 메시지 제목 · 본문)을 등록하고 상태를 관리한다. 정본은 `operations.marketing_campaign` 이고 경로는 `/api/v1/admin/campaigns/**` 다.
요청·응답·오류 계약은 [API 설계 가이드](api-design-guide.md) "캠페인 관리" 절, 배포 순서는 [배포 가이드](deploy-guide.md) "마케팅 발송 예약 활성화" 절이다.

**캠페인은 아직 예약과 연결되지 않는다.** 트리거 → 예약 → 실행은 캠페인을 읽지 않고, 예약 원장에도 캠페인 ID가 없다. 등록한 제목·본문도 발송에 쓰이지 않는다(채널은 스텁이다).
예약의 캠페인 귀속과 캠페인별 이력 공개는 후속이다(아래 "이력 공개 전제").

**캠페인 상태는 발송을 켜거나 끄지 않는다.** 예약과 실행은 캠페인 상태를 보지 않는다. 켜고 끄는 스위치는 발송 기능 설정(`MARKETING_DELIVERY_ENABLED`)뿐이고,
동의·야간 창·장바구니 회차·빈도 제한·시나리오 보류 판정은 그대로 적용된다.

- `ACTIVE` 로 바꿔도 발송이 시작되지 않는다. 진행 중 캠페인이 없어도 트리거는 예약을 만든다.
- **`PAUSED` · `ENDED` 는 이미 만든 예약과 새 예약을 멈추지 않는다.** 발송을 멈추려면 발송 기능 설정을 끈다.
- 화면이 오해하지 않게 상태 설명과 Swagger 에 같은 문장을 적고, 상세 응답의 `deliveryEnabled` 로 발송 기능 설정을 함께 보여 준다.

| 현재 상태 | 수정(PUT) | 활성화 | 일시중지 | 종료 |
|---|---|---|---|---|
| `DRAFT` 초안 | 허용 | → `ACTIVE` | 409 `005` | → `ENDED` |
| `ACTIVE` 진행 중 | 409 `005` | 변경 없이 200 | → `PAUSED` | → `ENDED` |
| `PAUSED` 일시중지 | 허용 | → `ACTIVE` | 변경 없이 200 | → `ENDED` |
| `ENDED` 종료 | 409 `005` | 409 `005` | 409 `005` | 변경 없이 200 |

- **시나리오당 `ACTIVE` 는 하나다.** `active_scenario` 칸은 진행 중일 때만 시나리오 이름을 담고 유니크 키(`uk_marketing_campaign_active_scenario`)가 두 번째를 막는다.
  상태와 이 칸이 어긋난 행은 CHECK 가 거절한다. 다른 캠페인을 활성화하려면 앞의 캠페인을 먼저 일시중지하거나 종료한다(409 `CAMPAIGN_007`).
- **활성화할 수 있는 시나리오는 `ABANDONED_CART` · `RESTOCK` 뿐이다**(`MarketingScenario.reservable()`). 신상품·쿠폰 시나리오는 발송 조건이 정해지지 않아 트리거도 예약하지 않는다 —
  초안은 만들 수 있고 활성화는 409 `CAMPAIGN_006` 이다. 조건이 확정되면 트리거의 보류 조건과 `reservable()` 을 함께 바꾼다.
- **편집은 낙관적 락이다.** 수정과 상태 변경은 읽은 `version` 을 `expectedVersion` 으로 보낸다. 다르면 409 `CAMPAIGN_004` 이고 다시 불러온다.
  이미 목표 상태인 전이는 버전이 낡아도 변경 없이 성공해, 응답을 잃은 재시도가 충돌로 끝나지 않는다. 등록은 멱등하지 않다 — 중복된 초안은 종료한다.
- **권한** — 조회 `CS_READ`, 등록·수정 `CS_MANAGE`, 상태 변경 `SETTINGS_MANAGE`(대표만). 근거는 [보안 가이드](security-guide.md) §3-1 의 "캠페인 관리" 항목이다.
- **감사** — 쓰기 5개가 `CAMPAIGN_CREATE` · `CAMPAIGN_UPDATE` · `CAMPAIGN_ACTIVATE` · `CAMPAIGN_PAUSE` · `CAMPAIGN_END` 를 한 줄씩 남긴다. 이름·제목·본문·상태 값은 싣지 않는다.
  누가 바꿨는지는 감사 줄이 정본이라 캠페인 행에 관리자 칸을 두지 않는다.
- **메시지는 단순 텍스트다.** 제목은 200자, 본문은 2000자까지고 본문만 줄바꿈을 허용한다. 고객 이름·연락처 같은 개인정보를 적지 않는다(서버가 내용을 검사하지는 않는다).
  삭제 API 는 없다.

### 어드민 캠페인별 이력 공개 전제 (#230)

`GET /api/v1/admin/campaigns/{id}/deliveries`는 이슈의 경로 초안이다. 현재 내부 조회는 기간·상태가 같은 예약을 여러 시나리오와 대상에서 함께 반환한다.
`scenario`는 자동화 종류, `subjectKey`는 예약 중복을 구분하는 대상 키다. 공개하려면 예약과 실제 캠페인 ID의 영속적인 귀속이 필요하며, 귀속을 확인할 수 없는 기존 예약은 공개 대상에서 제외한다.

- 매 요청과 다음 페이지에서 서버가 캠페인 범위의 조회 권한을 확인한 뒤, 저장소 조회에 해당 캠페인 ID 조건을 적용한다. 미리보기의 `CS_READ`와 관리자 JWT는 각각 기존 미리보기와 관리자 인증 경계에 적용된다. 캠페인별 이력의 열람 권한과 운영자별 조회 범위, 감사 규칙은 아직 결정해야 한다.
- 공개 조회 설계에서도 생성 시각 기준 최대 31일의 시작 포함·끝 제외 범위, 페이지당 1~100건, 허용된 저장 상태 필터를 적용한다. 외부 페이지 형식은 별도 계약에서 정한다. 내부 커서를 재사용하는 경우 생성 시각과 예약 ID에 더해 같은 캠페인·기간·상태에 귀속하는지 검증한다.
- 응답은 예약 ID, 시나리오, 생성·예정·종료 시각과 저장 상태를 후보로 삼고, 수신자 식별자·연락처·대상 키·메시지 내용·공급사 응답 원문은 제외한다. 예약 상태는 고객에게 실제로 전달됐는지를 보장하지 않는다.
- `MarketingDeliveryHistoryPostgresTest`는 합성 원장에서 시나리오만으로 캠페인별 격리가 성립하지 않음을 확인한다. `MarketingDeliveryHistorySecurityTest`는 익명·고객 요청이 거절되고, 운영자·서비스 토큰으로도 현재 이력을 조회할 수 없음을 확인한다. 캠페인 귀속과 인가가 확정되면 캠페인 간 결과·커서 격리, 다른 캠페인 접근 거절, 미귀속 예약 제외를 합성 HTTP·PostgreSQL 시험으로 추가 검증한다.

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

### 주문 생성과 회차 중단 (#839 세 번째 조각)

배포 전에 #962 회차 테이블에 nullable `checkout_invalidated_at`을 추가한다. 기존 행의 값은 null이며 별도 보정 작업은 없다.
주문 생성은 최초 재생 판정을 지난 뒤 원격 조회·선점 전에 같은 회원의 활성 회차 UUID를 잠금 없이 읽는다. 직접 구매도 회원 기준으로
판정하며 SKU로 장바구니 출처를 추정하지 않는다. 회차가 없으면 새로 만들지 않고 장바구니를 비우지도 않는다.

원격 선점이 끝나면 기존 5초 REQUIRES_NEW 안에서 회원과 예상 UUID가 모두 맞는 행만 잠가 중단 표식을 쓴다. 잠금 대기 뒤 기존 예약 만료와
요청 lease 완료 여유를 검사한 뒤 주문을 저장한다. 주문·요청 완료와 표식은 함께 커밋되며 실패·롤백·이미 저장된 주문 경합은 표식도 되돌린다.
완료된 주문의 재생은 저장 경계를 호출하지 않는다. 조회 이후 새로 생긴 장바구니 회차는 시각이 같아도 UUID가 달라 보존된다. 실제 새 주문을
만드는 lease 인수는 해당 시도의 원격 조회 전 회차를 기준으로 한다.

후보 판정은 중단된 회차를 건너뛴다. 이후 실제 카트 변경은 새 UUID와 활동 시각을 기록하며 중단 표식과 기존 outbox 표식을 함께 비운다.
### 장바구니 이탈 후보 스캔 (#839 네 번째 조각)

`order.cart-abandonment-scan.enabled`는 기본 OFF이며, 꺼져 있으면 스케줄러와 전용 실행기를 등록하지 않는다. 명시적으로 켤 때에는
`eligible-from`에 마이크로초 이하 정밀도의 고정 UTC 시각(예: `2026-11-01T00:00:00Z`)을 지정한다. 배포 전에 기존 회차 테이블·주문 중단
컬럼과 due 복합 인덱스 `idx_cart_abandonment_state_trigger_checkout_activity_member`를 적용한다. 발행 활성화에 앞서 카트 변경·주문 생성
인스턴스를 모두 새 회차 규칙이 적용되는 버전으로 전환한 뒤 그 완료 시각을 기준으로 삼는다. 기준 시각과 같거나 이전 활동의 회차는 제외된다.

`interval`(기본 1분, 최소 1초)마다 전용 단일 스레드에서 한 페이지(`page-size` 기본 50, 범위 1~100)를 읽는다. 한 순회의 이탈 컷오프는
첫 틱의 시각에서 `idle-for`(기본 24시간)를 뺀 값이며 PostgreSQL 저장 정밀도로 내린다. 미기록·미중단 상태이고 카트가 남은 회원을
`(last_activity_at, member_id)` 오름차순으로 읽는다. 조회는 잠금이 없고 후보마다 기존 회원 회차 행 한 건만 짧은 독립 트랜잭션에서
`SKIP LOCKED`로 잠근다. 후보를 읽은 뒤 회차, 상태, 카트 존재와 기준 시각을 확인하고, 새 시계로 계산한 컷오프와 순회 컷오프를
모두 만족할 때 기존 마케팅 outbox와 표식을 함께 기록한다.

각 인스턴스의 커서는 확인한 마지막 행으로 전진한다. 개별 실패·경합·회차 교체 건도 넘긴 뒤 순회 끝에서 다시 시작한다. 조회 자체가
실패하면 같은 페이지를 다시 읽는다. 인스턴스 간 중복 조회는 허용하며 같은 회차의 중복 기록은 회원 행 잠금과 기록 표식이 막는다.
커서는 로컬 메모리에만 있어 재시작하면 처음부터 읽는다. 살아 있는 스캐너가 순회를 계속하면 실패 행 뒤의 후보에도 도달하며,
진행 전에 반복 재시작하면 뒤쪽 후보의 처리 시점은 보장할 수 없다.

스케줄 활성화는 아직 하지 않는다. relay는 기존 메시징 설정에 따르며, 운영 발행을 연결하기 전에 operations가 전송 직전 현재 유효 회차와
최신 마케팅 수신 동의를 함께 확인해야 한다. 회차가 바뀌거나 동의가 철회되면 멈추고 조회 실패 시에는 전송을 보류한다. 마지막 원격
확인과 실제 전송 사이의 주문 전환은 서비스 간 경합으로 남는다.

### 발송 직전 장바구니 회차 확인 (#230)

order-service의 `POST /internal/v1/carts/abandonment-eligibility`는 `SERVICE_operations-service`만 호출할 수 있는 단건 읽기다.
`application/json` 본문에 예약에 기록된 `memberId`(양의 64비트 정수)와
`expectedGeneration`(`ABANDONED_CART` 이벤트의 `subjectKey`에서 `cart:` 접두어를 뗀 UUID 문자열)을 보낸다.
`memberId`는 큰 ID의 정밀도를 보존하도록 십진 문자열로 보내며, JSON 정수도 받는다.
성공 응답은 200, `Cache-Control: no-store`, 표준 봉투의 `dataBody: {"eligible": true}` 또는 `{"eligible": false}`다.

조회 시점에 커밋된 회원 회차가 요청과 일치하고, 해당 회원의 장바구니에 줄이 남아 있으며, 주문 생성으로 회차가 중단되지 않았으면 `true`다.
미등록·다른 회원·교체·빈 장바구니·중단 회차는 모두 `false`다. 유휴 기간과 outbox 기록 여부는 후보 생성 단계에서 판단한다.
입력 오류는 400 `CART_100` 또는 `CART_116`~`CART_119`, 서비스 인증 실패는 401 `SECURITY_007`이다. 올바른 형식으로 요청한
다른 서비스는 403 `SECURITY_005`, 저장소나 조회 트랜잭션 장애는 503 `CART_009`를 받는다.

실제 발송을 시도할 때에만 이 API와 auth-service 최신 동의를 확인한다.
`false`이면 해당 회차의 발송을 멈추고, 조회 실패나 판정 누락 시에는 발송을 보류한다. 재시도할 때도 현재 회차와 동의를 다시 확인하며, 목록 조회나 주기적 폴링에는 사용하지 않는다.
판정의 유효 범위는 각 조회 시점까지다. 이 API는 서비스 내부 계약이며 스토어프론트와 어드민 화면의 변경은 없다.

**operations-service 발송 연동** — `MarketingDeliveryJobProcessor`가 `ABANDONED_CART` 예약을 실행할 때 DB 트랜잭션 밖에서
동의 → 회차 순으로 묻는다. 동의가 없으면 회차를 묻지 않고 `SKIPPED_NO_CONSENT`다. 다른 시나리오는 회차를 묻지 않는다.

| 회차 판정 | 예약 | 작업 |
|------|------|------|
| `true` | 기존 흐름(야간 창 재확인 → `OUTCOME_UNKNOWN` 선점 → 채널 호출) | 기존과 같다 |
| `false` | `SKIPPED_CART_INACTIVE` + 완료 시각, 채널 호출 0회 | 성공 |
| 4xx·5xx·timeout·서킷 오픈·봉투 실패·`eligible` 누락 | `SCHEDULED` 유지 | 재시도 `MARKETING_CART_UNAVAILABLE`(내부 `CAMPAIGN_002`) |
| `subjectKey`가 `cart:<UUID>` 형식이 아님 | `SCHEDULED` 유지, 호출 없음 | 재시도 없는 실패 `MARKETING_CART_SUBJECT_INVALID` |

Feign 클라이언트는 `cartAbandonmentEligibilityClient`, 서킷 인스턴스는 다른 order-service 조회와 나눈 `order-cart-eligibility`다.
회원 ID는 십진 문자열로 보내고 응답 원문·요청 값은 예외·로그에 남기지 않는다. 회차 확인과 채널 호출 사이의 주문 전환·회차 교체는
동의 철회와 마찬가지로 서비스 간 경합으로 남는다. 운영 DDL은 `marketing_delivery_status_check`에 `SKIPPED_CART_INACTIVE`를 더하는 제약 교체다
(`src/test/resources/ddl/marketing-delivery-cart-inactive.sql`). 새 작업 워커를 배포하기 전에 적용하고, 새 값이 기록된 뒤에는 제약을 구버전으로 좁히지 않는다.

### 회원별 발송 빈도 제한 (#230)

같은 회원에게 짧은 기간에 마케팅 메시지가 몰리지 않도록 실행 직전에 최근 채널 호출 수를 센다. **기본 OFF** 다.

- **설정** — `operations.marketing-delivery.frequency-cap.max-count`(`MARKETING_FREQUENCY_CAP_MAX_COUNT`, 1~100) ·
  `.window`(`MARKETING_FREQUENCY_CAP_WINDOW`, `PT1H` 이상 `P90D` 이하, 예 `P7D`). 둘 다 비우면 꺼진다(yml 기본값이 빈 문자열이고 null 로 바인딩된다).
  하나만 넣거나 범위를 벗어나면 기동하지 않는다(`MarketingDeliveryProperties.FrequencyCap`). 비밀이 아니다.
- **동작** — 동의 확인 · 장바구니 판정을 통과한 예약에만 PostgreSQL 트랜잭션 범위의 회원별 advisory 락을 건다. 락을 얻은 뒤 야간 창을 다시 확인하고,
  그 시각부터 `window` 만큼 거슬러 채널 호출을 시작한 같은 회원의 예약 수를 센다. `max-count` 미만이면 같은 트랜잭션에서 `OUTCOME_UNKNOWN` 을 저장하고
  커밋 뒤 채널을 호출한다. 같은 회원의 다음 실행은 먼저 커밋된 상태와 시각으로 집계한다.
  미동의 · 장바구니 무효 예약은 `SKIPPED_NO_CONSENT` · `SKIPPED_CART_INACTIVE` 로 끝난다. 이 두 경로와 빈도 제한이 꺼진 경로에서는 락 · 집계 쿼리를 부르지 않는다.
- **세는 상태** — `STUB_ACCEPTED` · `TEST_ACCEPTED` · `OUTCOME_UNKNOWN`(결과 미확정도 고객에게 닿았을 수 있어 보수적으로 포함)이다.
  `CHANNEL_REJECTED` · `SKIPPED_*` · `SCHEDULED` 는 세지 않는다. 시나리오와 무관하고 기준 시각은 `finished_at`(경계 포함 — 미확정이면 선점 시각, 확정이면 응답 기록 시각)이다.
  상태 집합의 정본은 `MarketingDeliveryStatus.countsTowardFrequencyCap()` 이다 — 새 상태를 더하면 컴파일이 멈춰 셀지 정하게 된다.
- **보류 방식** — 야간 제한과 같다. 예약은 `SCHEDULED` 그대로 두고 재시도 가능한 실패 `MARKETING_DELIVERY_FREQUENCY_CAPPED` 로 작업 재시도에 넘긴다.
  시도(3회)가 다하면 예약은 보내지 않은 채 남는다. 새 상태 · CHECK 변경은 없다.
  작업 재시도 간격(분 단위)은 `window`(최소 1시간)보다 훨씬 짧아, 실제로는 대개 몇 분 안에 작업 `FAILED` · 예약 미발송으로 끝난다(야간 창처럼 풀리기를 기다리지 않는다).
  배포 설정(`docker-compose-operations-service.yml`)이 두 키를 컨테이너에 넘긴다.
- **워커 배포** — 모든 실행 워커에 이 직렬화가 적용된 버전과 동일한 빈도 제한 설정을 적용한다.
  같은 PostgreSQL 데이터베이스에서 음수 단일 bigint advisory 키는 마케팅 회원별 선점에 사용한다.
- **운영 인덱스** — 집계는 `idx_marketing_delivery_member_id_finished_at (member_id, finished_at)` 를 탄다(스냅숏 `ddl/operations-schema.sql`).
  **켜기 전에** 운영에 `CREATE INDEX CONCURRENTLY IF NOT EXISTS` 로 트랜잭션 밖에서 먼저 적용한다. 실패해 INVALID 인덱스가 남으면
  `DROP INDEX CONCURRENTLY` 뒤 다시 만든다. 꺼져 있는 동안은 인덱스가 없어도 동작에 영향이 없다.
- **사용자 결정 항목** — ① 상한 · 기간 값 ② 상한 초과 시 지금처럼 보류(재시도 뒤 `SCHEDULED` 로 남음)할지, 건너뜀 상태(예: `SKIPPED_FREQUENCY_CAP`)를 신설해 끝낼지
  ③ 시나리오별 상한 · 정보성 안내(재입고 등) 제외 여부.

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
