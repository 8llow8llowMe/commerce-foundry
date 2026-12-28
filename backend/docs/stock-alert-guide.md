# 품절 임박 기준과 조회 (#229)

현재 구현은 SKU별 기준 수량 관리와 어드민·서비스 간 조회, 정기 점검 → 어드민 알림 센터(기본 OFF 게이트 `LOW_STOCK_ALERT_ENABLED`)를 제공한다.
SKU 단위 opt-in 으로 재주문 추천 스냅숏의 판매 속도 기준을 고정 기준과 함께 쓸 수 있다(아래 [판매 속도 기반 기준 (B안)](#판매-속도-기반-기준-b안)).
재주문 추천(② R1~R3)과 고객 재입고 신청·트리거(③)는 아래 절이다. 이 기능만으로 #229 전체 완료나 자동 발주를 의미하지 않는다.

## 어드민 API

아래 API는 조회가 `AdminAuthority.INVENTORY_READ`, 설정 · 해제가 `INVENTORY_MANAGE` 이며(ADMIN · OWNER 쓰기, MANAGER 조회, STAFF 불가) 고객·익명 요청은 기존 보안 봉투로 거절한다. 기존 `/api/v1/admin/stocks/**` 게이트웨이 경로를 사용한다.

| 경로 | 결과 |
|---|---|
| `GET /api/v1/admin/stocks/{skuId}/low-stock-policy` | `{skuId,enabled,thresholdQuantity,velocityThresholdEnabled,updatedAt}` |
| `PUT /api/v1/admin/stocks/{skuId}/low-stock-policy` | 본문 `{thresholdQuantity, velocityThresholdEnabled?}`로 기준 교체 후 같은 응답. `velocityThresholdEnabled`가 빠지거나 null이면 기존 값 유지 |
| `DELETE /api/v1/admin/stocks/{skuId}/low-stock-policy` | 기준 해제, 200 `dataBody:null`. 이미 미설정이어도 성공 |
| `GET /api/v1/admin/stocks/low?page=0&size=20` | `PageResponse` 품절 임박 목록. size 1~100 |

- 정책 미설정은 `enabled:false`, `thresholdQuantity:null`, `velocityThresholdEnabled:false`, `updatedAt:null`이다. 기준 수량은 long 정수 0 이상이며 0은 품절만 점검한다.
- SKU가 없거나 부모 상품이 없거나 삭제됐으면 정책 조회·설정·해제는 404 `STOCK_ALERT_001`이다. 숨김·판매 중지·무제한 SKU에도 미리 기준을 설정할 수 있다.
- 목록은 정책이 설정된 SKU 중 `판매 가능 수량 <= 적용 기준`인 항목이다. 적용 기준은 고정 기준이며, 판매 속도 기준을 켠 SKU 만 신선한 재주문 추천 스냅숏이 있을 때
  max(고정 기준, 재주문 시점 수량)이다(B안 절). 재고 행이 없으면 기존 재고 규칙대로 관리=true·수량=0이다.
  무제한 재고와 삭제 상품은 제외한다. 숨김·판매 중지 상품/SKU는 운영자가 확인하도록 포함하고 노출·판매 상태를 함께 반환한다.
- 목록 칸은 `skuId`, `productId`, `productName`, `optionValueKey`, `availableQuantity`, `thresholdQuantity`(적용 기준),
  `configuredThresholdQuantity`(저장된 고정 기준), `velocityThresholdQuantity`(판매 속도 기준, 없으면 null), `thresholdBasis`(기준 출처),
  `productVisible`, `productSaleStatus`, `skuSaleStatus`, `policyUpdatedAt`이다. ID는 문자열, 판매 상태·기준 출처는 metadata 객체다.
  판매 속도 기준을 켜지 않은 SKU 의 `thresholdQuantity`는 이전과 같은 고정 기준 값이다.
  `optionValueKey`는 SKU의 옵션 값 ID 조합이며 옵션이 없으면 빈 문자열이다.
- 판매 가능 수량은 이미 결제 전 선점분을 뺀 값이다. 이 API에서 선점량을 다시 차감하거나 실물 수량으로 표시하지 않는다.
- 정렬은 판매 가능 수량 → SKU ID 오름차순으로 고정한다. 상품명·SKU 수와 무관하게 재주문 스냅숏 상태 1회·목록 1회·count 1회로 조회하며 count는 같은 조건을 쓴다.
  페이지·count는 읽기 전용 REPEATABLE_READ 트랜잭션의 같은 스냅숏이다. 화면의 수량은 조회 시점 값이며 구매 가능 여부를 예약하지 않는다.
- 오류: `STOCK_ALERT_002` 잠금/트랜잭션 시간 초과 409. 필드 검증은 `STOCK_ALERT_101` 필수 기준,
  `102` 기준 0 이상, `103` SKU ID 양수, `104` page 0 이상, `105` size 1~100이다.
  깨진 JSON·타입 불일치는 기존 서비스 공용 `PRODUCT_100/198` 봉투다.

## 서비스 간 커서 조회 (PR-2)

`GET /internal/v1/stocks/low?afterSkuId=0&size=100`은 operations-service의 조회 기반이다.
`@Hidden`이며 게이트웨이를 경유하지 않는다. `SERVICE_operations-service` 하나만 허용하고 쓰기 엔드포인트는 없다.
서비스 토큰 없음·잘못된 토큰·회원/ADMIN 액세스 토큰은 internal 체인이 401 `SECURITY_007`, 다른 유효 서비스 호출자는 403 `SECURITY_005`로 거절한다.
인증 통과 후 MVC 바인딩·검증이 메서드 인가보다 먼저 실행되는 기존 internal 규칙을 따른다.

- `afterSkuId`는 long 0 이상(기본 0), `size`는 1~100(기본 100)이다. 음수 커서는 400 `STOCK_ALERT_106`, 크기 오류는 `STOCK_ALERT_105`,
  숫자 형식·long 범위 오류는 기존 `PRODUCT_198`이다. `Long.MAX_VALUE` 커서는 정상 빈 결과다.
- `Response`의 `dataBody`는 `{observedAt,contents,hasNext,nextAfterSkuId}`다. 각 contents 항목의 칸·정책 포함 조건은 어드민 목록과 같지만
  internal DTO는 독립 정의한다. 아이디와 다음 커서는 문자열, 판매 상태는 metadata다.
- 정렬은 수량과 무관한 SKU 아이디 오름차순이다. `skuId > afterSkuId`로 `size+1`개(최대 101개)만 SELECT 한 번으로 읽고 count는 하지 않는다.
  추가 행이 있으면 `hasNext=true`, `nextAfterSkuId`는 마지막 **반환** 행의 아이디다. 끝·빈 결과는 `hasNext=false`, 다음 커서 null이다.
- `observedAt`은 Clock으로 SELECT 직전 기록한 **페이지 관측 시작 시각**이며 조회 종료 시각이나 데이터 버전이 아니다.
  각 페이지는 독립적인 현재 관측이며 전체 스캔의 단일 스냅숏을 보장하지 않는다. 동시 정책·수량 변경은 뒤 페이지의 포함 결과를 바꿀 수 있다.
  이미 지나간 아이디가 이후 품절 임박으로 바뀌면 이번 순회에서 빠질 수 있다.
- 소비자는 빈 페이지나 EOF만으로 모든 SKU의 재고 회복을 확정해서는 안 된다. 알림 해제 같은 전체 SKU 복구 판정은 후속 설계에서 별도 근거를 정한다.
  조회는 재고 쓰기·잠금·선점을 하지 않고 DDL·추가 인덱스도 필요 없다.

operations 소비 쪽(클라이언트·판정 정책·상태 저장 PR-3a, 스케줄러·수신자 조회·커밋 뒤 SSE 전달·활성화 게이트 PR-3b)은 아래 절이다.
재주문 추천은 아래 ② 절, 고객 재입고 알림은 ③ 절이다. FE의 어드민 계약과 정렬·페이지/count 스냅숏은 그대로다.

## 정기 점검 → 어드민 알림 센터 (① PR-3a · PR-3b)

operations-service notification 컨텍스트가 위 커서 조회를 주기적으로 읽어 **새로 품절 임박이 된 SKU 건수**를 어드민 알림 센터에 남긴다.
product 변경은 없다. PR-3a는 원천 클라이언트·순수 판정·상태 저장, PR-3b는 스케줄러·ShedLock·수신자 조회·SSE 전달·설정·활성화 게이트다.

- 실행(`LowStockAlertScheduler` → `LowStockAlertSchedulerFacade`): 게이트가 켜진 인스턴스마다 전용 1스레드 스케줄러(`low-stock-alert-`)가
  `initial-delay` 뒤 `fixed-delay` 간격으로 돈다. 한 점검의 순서는 ① ShedLock `operations-low-stock-alert`(`lock-at-most`, 못 얻으면 INFO 로그 후 건너뜀)
  → ② 수신자 조회 → ③ product 커서 순회(커서 0, `size=100`, `maxPages`까지) → ④ 저장 트랜잭션 → ⑤ 커밋 뒤 SSE 전달이다.
  ②·③은 모두 DB 트랜잭션 밖이며 Facade는 호출자 트랜잭션도 중단(NOT_SUPPORTED)한다. 점검 시작 시각은 락을 얻은 직후 `lowStockAlertTicker`로 잰다.
- 수신자: 기존 `NotificationRecipientPort`(auth 활성 대표 관리자 ADMIN·OWNER, MANAGER 제외, 최대 1,000명). 조회 실패·0명·상한 초과면
  원천을 읽지 않고 저장도 부르지 않는다 — 받을 사람이 없을 때 추적 행을 만들지 않아, 수신자가 생긴 뒤 첫 점검이 새 알림을 낸다.
  실제 auth 어댑터(`NotificationRecipientAdapter`)는 0명·1,000명 초과를 모두 `RECIPIENTS_UNAVAILABLE`로 던지므로 운영 로그는 셋 다
  `low_stock_alert_failed reason=recipient`다. **활성 대표 관리자가 0명이어도 이 로그로 보인다** — 매 점검마다 이 로그가 반복되면 auth 장애와 함께
  ADMIN·OWNER 계정이 남아 있는지 확인한다. `reason=recipient_limit`·`no_recipient`는 포트가 예외 대신 목록을 돌려줄 때를 위한 방어 분기다.
- 실패: 어느 단계든 첫 실패에서 그 점검 전체를 버린다(앞 페이지만 반영하지 않음, HTTP 재시도 없음). 다음 주기가 커서 0부터 다시 읽는다.
  로그는 고정 사유만 남긴다 — `low_stock_alert_failed reason=lock|recipient|recipient_limit|source|storage`,
  `low_stock_alert_skipped reason=lock_busy|no_recipient`, `low_stock_alert_unlock_failed`(점검은 끝났고 lease 만료로 풀림),
  `low_stock_alert_push_failed reason=postcommit`, 스케줄러 진입부의 `low_stock_alert_tick_failed`. SKU 아이디·상품명·원격 본문·예외 원문은 넣지 않는다.
- SSE(#800): 저장 트랜잭션이 커밋되어 돌아온 알림을 `LowStockAlertPushProcessor → LowStockAlertPushPort → LowStockAlertPushAdapter`로 넘긴다.
  품절 임박 전용 worker 1개와 대기 16배치로 제출 순서를 유지한다(배치당 최대 5,000건). 결제 이상과 각각 대기열을 가지므로 어느 한쪽이 포화되어도 다른 쪽은 제출할 수 있다.
  같은 어드민 SSE 연결로 향하는 전송은 연결에서 직렬화되며, 두 업무 사이의 전달 순서는 보장하지 않는다.
  - 최선 전달이다. 제출 거절은 `low_stock_push_rejected reason=capacity|closed`, 건별 실패는 `low_stock_push_failed reason=delivery`,
    종료 잔류는 `low_stock_push_shutdown reason=timeout|interrupted`로 기록한다. 전달 실패에도 저장된 알림은 목록에서 확인할 수 있다.

- 원천: `LowStockObservationClient`(`afterSkuId`·`size` 최대 100). 응답에서 `observedAt`·`contents[].skuId`·`hasNext`·`nextAfterSkuId`만 읽는다.
  서킷 `product-service`는 다른 product 호출과 공유하므로 서킷 안에서는 원격 호출만 하고 **계약 검증은 서킷 밖**에서 한다. 4xx는 서킷 실패로 세지 않는다.
  원천 장애·서킷 열림·계약 위반(봉투 실패, 커서 앞 SKU, 비오름차순, `hasNext`와 커서 불일치, 문자열이 아닌 ID 등)은 모두 503 `NOTIFICATION_053`이며
  빈 결과나 정상으로 바꾸지 않고 재시도하지 않는다. 그 점검은 상태·알림을 쓰지 않는다.
- 판정(`LowStockAlertPolicy`): 커서 순서대로 `maxPages`(기본 20, 상한 40)까지 읽은 페이지를 묶는다. 각 페이지는 요청 커서를 함께 싣고,
  첫 페이지는 커서 0, 뒤 페이지는 앞 페이지의 `nextAfterSkuId`로 요청한 것이어야 한다(건너뜀·되감기는 계약 위반). 마지막 페이지 `hasNext=false`면 완전 스캔,
  아니면 잘린 스캔이다. 워터마크는 첫 페이지 `observedAt`만 쓴다(product 인스턴스 간 시계 차). 시각은 마이크로초로 내려 비교·저장한다(나노초 거부 없음).
  - 추적 행이 없는 SKU는 신규 — 추적 행을 만들고 신규 건수로 알린다. 추적 중이고 이번에도 본 SKU는 부재 표시가 있을 때만 지운다(계속 임박이면 쓰기 0).
  - **완전 스캔일 때만** 부재를 판정한다. 처음 빠지면 `missing_since`를 남기고, `resolve-after`(기본 6시간, 선점 TTL 30분보다 길게) 이상 지나 또 빠지면
    추적 행을 지운다. 그 뒤 다시 품절 임박이 되면 새 알림이다. 잘린 스캔은 본 SKU만 반영하고 부재 판정을 건너뛴다(WARN).
  - 새 SKU가 없고 품절 임박이 남아 있으며 마지막 알림 뒤 `reminder-interval`(기본 7일)이 지나면 재알림 1건이다. 해소 알림은 없다.
  - 첫 페이지 `observedAt`이 저장값보다 늦지 않거나, 로컬 시계가 마지막 수락보다 뒤로 갔거나, 점검 시작부터 `lock-at-most`(기본 5분)를 넘겼으면 쓰지 않는다.
- 저장(`LowStockAlertStateProcessor`, 15초 트랜잭션 하나): 워터마크 단일 행을 `PESSIMISTIC_WRITE NOWAIT`로 잠근 뒤 추적 행 전체를
  (`sku_id`, `missing_since`) 두 칸 projection으로 읽고, 바뀌는 행만 엔티티로 올려(IN 절 1000개씩) 상태·추적 행·알림을 함께 저장한다.
  첫 점검 경합은 PK 충돌로 한쪽만 커밋한다(upsert 없음). 추적 행 수는 기준을 설정한 SKU 수로 제한된다.
  점검 경과는 `lowStockAlertTicker`(단조 시계 빈) 차이로 잰다.
- 알림: kind `LOW_STOCK`, sourceType `LOW_STOCK_ALERT`, 링크 `/admin/stocks`, **점검당 수신자별 요약 1건**. 신규는 WARNING
  "품절 임박 상품 옵션 N개가 새로 생겼습니다. 재고를 확인해 주세요.", 재알림은 INFO "… N개(잘린 스캔이면 N개 이상)가 아직 남아 있습니다 …".
  상품명·SKU 아이디·수량·기준값은 알림·로그에 넣지 않는다. 로그는 건수와 고정 사유만 남긴다.
  저장 경계는 1~1,000명의 수신자 ID를 받기만 하고, 조회는 위 실행 절의 수신자 규칙을 따른다.
- 테이블: `operations.low_stock_alert_state`(`source` PK, CHECK `'PRODUCT'`, `last_observed_at`·`last_accepted_local_at`·`last_alert_at`, `version`),
  `operations.low_stock_alert_sku`(`sku_id` PK — 외부 FK product `sku.id`, `missing_since`, `version`, 보조 인덱스 없음). 배포 순서는 `deploy-guide.md`.
- 설정(`operations.notifications.low-stock-alert.*`, `LowStockAlertProperties`): 값이 빠지면 기본값, 범위를 벗어나면 기동하지 않는다. 비밀이 아니다.

  | 키 | 기본 | 범위 · 의미 |
  |---|---|---|
  | `enabled` | `${LOW_STOCK_ALERT_ENABLED:false}` | 닫힌 기본값. 꺼져 있으면 스케줄러·전용 스레드를 만들지 않는다 |
  | `initial-delay` | 2m | 1초~1일. 기동 뒤 첫 점검까지 |
  | `fixed-delay` | 10m | 1초~1일. 앞 점검이 끝난 뒤 다음 점검까지 |
  | `max-pages` | 20 | 1~40. 한 점검이 읽는 페이지 수(페이지당 SKU 100개) |
  | `resolve-after` | 6h | 1초~30일. 완전 스캔에서 이만큼 연속으로 빠지면 해소 |
  | `reminder-interval` | 7d | 1초~365일. 새 SKU 없이 임박이 남아 있을 때 재알림 간격 |
  | `lock-at-most` | 5m | 1초~30분. ShedLock lease이자 점검 한 번의 상한. 저장 트랜잭션이 워터마크를 잠근 시점에 점검 시작부터 이 상한을 넘었으면 쓰지 않는다(겹침은 NOWAIT·관측 시각 증가로 차단) |

- 켜는 순서: ① 운영 DDL(`low_stock_alert_state`·`low_stock_alert_sku`) 적용 → ② operations를 모든 인스턴스에 배포(게이트 OFF) →
  ③ operations 프로세스에 `LOW_STOCK_ALERT_ENABLED=true` 주입 후 재기동. 롤백은 게이트 OFF이며 테이블·추적 행은 남겨도 무해하다.
  product PR-2 internal API와 operations 서비스 토큰 허용, auth 수신자 API가 먼저 배포돼 있어야 한다. 새 Vault 비밀·FE 계약 변경은 없다.
- 알려진 한계
  - 품절 임박 SKU가 계속 `maxPages`×100개를 넘으면 완전 스캔이 오지 않는다. 그동안 부재·해소 판정이 멈추고, 커서 뒤쪽(아이디가 큰) SKU는
    점검 범위 밖이라 신규 알림을 받지 못한다. 매 점검마다 `low_stock_alert_scan_truncated` WARN 로그가 남는다.
  - 200 응답의 JSON 자체가 깨지면 Feign 디코딩이 서킷 안에서 실패해 `product-service` 서킷 실패로 집계된다(결제 이상 관측 선례와 같음).
    봉투·칸 수준의 계약 위반은 서킷 밖에서 판정하므로 집계되지 않는다.

## 저장·동시성·감사

`stock_alert_policy`는 `sku_id` PK, `threshold_quantity >= 0`, 판매 속도 opt-in `velocity_threshold_enabled`(기본 false), 감사 시각을 보관한다.
원본 재고 수량·관리 여부는 기존 `stock`이 계속 소유한다.
정책 설정·해제는 재고 행을 INSERT/UPDATE하거나 선점·확정·해제·복원을 호출하지 않는다. 신규 보조 인덱스는 없다.
목록은 정책→SKU→상품 PK JOIN과 재고 PK LEFT JOIN이며 각 SKU당 최대 한 행이다. 판매 속도 기준을 쓸 때만 `reorder_suggestion` PK LEFT JOIN 이 더해진다.

모든 PUT/DELETE는 기존 SKU 행을 먼저 잠근 뒤 부모 상품 삭제 여부를 읽고 정책을 저장/삭제한다. `@Version` 대신 이 공통 진입점으로
첫 동시 등록·수정·삭제를 직렬화한다. 잠금 대기 2초, Facade 트랜잭션 상한 5초이며 원가 기준 쓰기와도 같은 SKU 잠금에 줄을 선다.
상품 행은 추가로 잠그지 않는다. 기존 상품 변경의 상품→SKU 잠금과 역순이 되는 것을 피한다.
검증 직후 부모 상품이 삭제되면 정책이 남을 수 있지만 목록에서 제외한다. 정책은 구매/재고 정합성의 근거가 아니다.

PUT/DELETE는 설정 상태 기준 멱등이라 별도 멱등 키가 없다. 같은 값 재전송도 마지막 설정 시각과 감사 줄은 갱신될 수 있다.
Facade는 JWT 운영자와 SKU ID로 `STOCK_ALERT_POLICY_SET`·`STOCK_ALERT_POLICY_CLEAR`를 기록하고,
`@AdminAudited`가 선언을 검증한다. `StockAlertAuditProcessor`는 기존 상품 감사 파일과 분리한다.
`AdminAuditLog`는 커밋 후에만 성공을 기록하고 롤백/업무 실패는 FAILURE로 기록한다. 기준 값·상품명·수량·요청 본문은 로그에 넣지 않는다.

운영에는 신규 테이블 DDL을 먼저 적용한 뒤 앱을 배포한다. DDL의 정본은 Hibernate PostgreSQL 17 스냅숏이며 PR 본문에 적용문을 포함한다.
기존 재고 데이터의 변환·복사는 필요하지 않다. 최초 배포 시 정책은 없으며 운영자가 기준을 설정한 SKU만 목록에 나타난다.

## 재주문 설정 (② R1)

재주문 추천(#229 ②)은 판매 속도 · 납기 · 현재고 · 입고 예정 수량으로 추천 수량을 계산하며 자동 발주하지 않는다(설계 결정은 #229 2026-11-29 댓글).
R1 은 그 입력 중 저장소에 담을 곳이 없던 **SKU별 납기와 입고 예정 수량**만 다룬다. 추천 계산 · 스냅숏 · 목록 API 는 R2 · R3 이다.

| API | 내용 |
|-----|------|
| `GET /api/v1/admin/stocks/{skuId}/reorder-setting` | `{skuId,configured,leadTimeDays,incomingQuantity,incomingUpdatedAt,updatedAt}`. 미설정은 `configured:false` |
| `PUT /api/v1/admin/stocks/{skuId}/reorder-setting` | 본문 `{leadTimeDays, incomingQuantity}` 로 전체 교체. 둘 중 하나 이상 필수(둘 다 null 이면 400 `STOCK_REORDER_003`) |
| `DELETE /api/v1/admin/stocks/{skuId}/reorder-setting` | 설정 삭제, 200 `dataBody:null`. 미설정이어도 성공 |

- 납기 `leadTimeDays`: 주문부터 입고까지 1~365일. null 이면 추천 계산이 배포 기본 납기를 쓴다(기본값 설정은 R2 · R3).
- 입고 예정 수량 `incomingQuantity`: 이미 주문해 입고를 기다리는 수량(0 이상). null 은 "모름"이다. 입고 처리(재고 PATCH)와 자동 연동하지 않으므로
  운영자가 입고 뒤 직접 지우거나 고친다. `incomingUpdatedAt` 은 수량이 바뀐 시각이고, 같은 수량을 다시 보내면 보존된다(입력 뒤 입고 조정이 있었는지 판정 기준).
- 공급처 · 발주서 · 입고 예정일 · 부분 입고는 두지 않는다. 필요해지면 #229 10-27 댓글의 단계별 이슈로 분리한다.
- 저장은 품절 임박 기준과 같다: SKU 행 잠금 → 부모 상품 삭제 확인 → 설정만 저장(재고 행은 잠그거나 바꾸지 않음), 트랜잭션 상한 5초, 잠금 경합 409 `STOCK_REORDER_002`,
  없는 SKU · 삭제 상품 404 `STOCK_REORDER_001`, 검증 `STOCK_REORDER_101~103`. 테이블 `product.sku_reorder_setting`(PK `sku_id`) CHECK 가 범위 ·
  "수량과 변경 시각은 함께" · "빈 행 금지"를 한 번 더 막는다.
- 감사는 `STOCK_REORDER_SETTING_SET` · `STOCK_REORDER_SETTING_CLEAR`(`StockReorderAuditProcessor`, 운영자 · SKU ID · 성공 여부만). 설정 값 · 수량은 로그에 넣지 않는다.
- 운영 DDL 은 `sku_reorder_setting` 신규 테이블 하나이며 앱 배포 전에 적용한다(`deploy-guide.md`).

## 재주문 추천 산식 · 판매 집계 · 스냅숏 (② R2)

R2 는 계산과 저장까지다. 주기 실행(스케줄러 · 기능 플래그 · 설정 키)과 목록 API 는 R3 이며, R2 만으로는 아무것도 자동 실행되지 않는다.

**판매 수량(원천은 product 스키마 하나, 다른 서비스 호출 없음)**

- 순판매 = 결제 확정 시각(`stock_reservation.confirmed_at`)이 판매 기간 `[now − W, now)` 인 선점 항목 수량 − **그 선점들**에서 결제 후 취소 · 반품으로
  복원된 수량(`stock_restoration` → `reservation_id`, 코호트). 늦게 들어온 옛 주문 반품이 이번 기간 속도를 깎지 않는다.
- 결제 전 해제 · 만료(RELEASED)는 확정 시각이 없어 빠진다. 복원하지 않은 반품(파손 등)은 재고가 돌아오지 않았으므로 판매로 남는다.
- 최근 7일 `[now − 7일, now)` · 직전 7일 `[now − 14일, now − 7일)` 합계를 추세 칸으로 함께 남긴다(후속 AI 설명 #815 의 입력, 수량 계산에는 쓰지 않음).
- 대상 SKU = 삭제 안 된 상품의 재고 관리 SKU(재고 행이 없으면 수량 0 으로 대상) 중 기간 순판매 > 0 이거나 재주문 설정이 있는 것. 무제한 SKU 는 제외한다.
- 조회는 판매 합계 · 복원 합계 · 설정 · 입고 조정 · 대상 SKU(1,000개씩) 를 각각 한 번씩 읽고 SKU별 단건 조회를 하지 않는다. `confirmed_at` 전용 인덱스는 없다
  (데이터가 늘면 인덱스 추가를 검토 — 위험 항목).

**산식** — `StockReorderPolicy`(순수 도메인, long 정수, 금액 없음)

```text
D = min(W, SKU 생성 후 일수), 최소 1        L = SKU 납기 ?? 기본 납기 ?? 없음
reorderPoint = ceil(sold × (L + S) / D)     target = ceil(sold × (L + S + C) / D)
position = 가용 재고 + (입고 예정 ?? 0)      recommended = L 없음 → null, 아니면 max(0, target − position)
daysOfCover = sold = 0 → null, 아니면 floor(가용 재고 × D / sold)
```

| 상태(정렬 순위) | 조건 |
|-----------------|------|
| `REORDER_NOW`(0) | 납기 있음 · 판매 있음 · position ≤ reorderPoint |
| `LEAD_TIME_MISSING`(1) | 판매 있음 · 납기 없음 — 수량을 내지 않는다 |
| `SUFFICIENT`(2) | 납기 있음 · 판매 있음 · position > reorderPoint |
| `NO_RECENT_SALES`(3) | 기간 순판매 0 |

불확실성(복수): `LEAD_TIME_DEFAULTED`(기본 납기 사용) · `INCOMING_UNKNOWN` · `INCOMING_POSSIBLY_STALE`(입고 예정 입력 뒤 "입고" 조정 있음) ·
`SHORT_HISTORY`(D < W) · `LOW_SAMPLE`(0 < sold < 표본 기준) · `STOCKOUT_NOW`(가용 0 — 품절 기간만큼 속도가 낮게 나올 수 있음).
설정 값(W · 기본 납기 · S · C · 표본 기준)은 `StockReorderPolicy.Settings` 로 받으며 범위는 W 14~365, 기본 납기 null 또는 1~365, S 0~365, C 1~365 다.

**스냅숏 저장**

- `product.reorder_suggestion`(SKU별 계산 결과, `status_rank` · 불확실성 쉼표 목록) + `product.reorder_snapshot_state`(단일 행 `name='DEFAULT'`, 계산 시각 · 사용한 설정 · 행 수).
- 재계산 = 기준 시각을 한 번 정함 → 읽기 트랜잭션(READ ONLY · REPEATABLE_READ, 60초)에서 집계 · 산식 → 쓰기 트랜잭션(30초)에서 상태 행 `NOWAIT` 잠금,
  계산 시각이 마지막 값보다 클 때만 스냅숏 전체 삭제 · 삽입과 상태 갱신. 다른 인스턴스가 잠갔거나 첫 실행 상태 행 PK 가 겹치면 `BUSY`,
  더 새 스냅숏이 있으면 `STALE` 로 아무것도 쓰지 않고 다음 주기에 다시 계산한다. 재고 · 선점 · 주문 상태는 바꾸지 않는다.
- 운영 DDL 은 두 신규 테이블이며 앱 배포 전에 적용한다(`deploy-guide.md`).

## 재주문 추천 정기 실행 · 어드민 목록 (② R3)

**정기 재계산** — `StockReorderSnapshotScheduler` 가 R2 재계산을 주기 실행한다. 게이트 `stock.reorder.enabled`(`REORDER_SUGGESTION_ENABLED`, 기본 false)가
꺼져 있으면 스케줄러와 전용 스레드(`stockReorderTaskScheduler`, 1개)를 만들지 않는다. 전용 스레드는 기본 스케줄러(1개)를 쓰는 선점 만료 스윕을 밀어내지 않게 나눈 것이다.
분산 락(ShedLock)은 두지 않는다 — 인스턴스 여럿이 겹쳐도 상태 행 `NOWAIT` 잠금과 계산 시각 엄격 증가로 한 인스턴스만 스냅숏을 바꾸고 나머지는
`BUSY` · `STALE` 로 아무것도 쓰지 않는다(R2 PostgreSQL 시험). 실패는 예외 종류만 WARN 으로 남기고 다음 주기에 처음부터 다시 계산한다.

| 설정 키 (`stock.reorder.*`) | 기본값 | 범위 · 뜻 |
|------------------------------|--------|-----------|
| `enabled` | `false` | 게이트. 운영 DDL(R1 `sku_reorder_setting` · R2 `reorder_*`) 적용 뒤 켠다 |
| `initial-delay` · `fixed-delay` | 5분 · 1시간 | 0 보다 큼 |
| `stale-after` | 3시간 | 마지막 계산이 이보다 오래되면 목록 `stale=true` |
| `sales-window-days` · `safety-days` · `cover-days` | 28 · 7 · 14 | 14~365 · 0~365 · 1~365 — **업무 결정 대기 값**(#229 결정 댓글) |
| `default-lead-time-days` | 없음 | 1~365. 두지 않으면 납기 없는 상품은 "납기 입력 필요"로 수량을 내지 않는다 — **업무 결정 대기 값** |
| `low-sample-quantity` | 5 | 0 이상. 순판매가 이보다 적으면 "판매 적음" |

값이 범위를 벗어나면 게이트가 꺼져 있어도 기동하지 않는다.

**어드민 목록** — `GET /api/v1/admin/stocks/reorder-suggestions?status=&page=0&size=20`(`INVENTORY_READ`, 검증 `STOCK_REORDER_104~105`).
조회할 때 다시 계산하지 않고 스냅숏을 읽는다(상태 행 · 목록 · count 를 REPEATABLE_READ 한 스냅숏으로).

- 본문 `{calculatedAt, stale, salesWindowDays, defaultLeadTimeDays, safetyDays, coverDays, suggestions: PageResponse}`. 계산 전이면 `calculatedAt` · 계산 기준이 null,
  `stale=true`, 빈 목록이다. 계산 기준은 그 스냅숏을 만들 때 쓴 값이라 설정을 바꾼 직후에는 다음 계산 전까지 이전 값이 보인다.
- 항목: SKU · 상품 아이디(문자열) · 상품명 · 옵션 키 · 가용 재고 · 순판매 · 계산 일수 · 버틸 일수 · 납기 · 납기 출처 · 입고 예정 · 재주문 시점 수량 · 추천 수량 ·
  최근 7일 / 직전 7일 판매 · 상태 · 확인할 점(불확실성 배열). 상태 · 납기 출처 · 확인할 점은 `{code, name, description}` 이고 name · description 은 운영자 업무 문구다.
  **원가 · 공급처 · 금액은 싣지 않는다.** 계산 뒤 삭제된 상품의 행은 뺀다.
- 옵션 표시명(#914) `optionName`은 옵션이 없으면 null이다. 추천 목록 조회에서 SKU의 기존 `optionValueKey`와 현재 카탈로그의 옵션 이름·진열 순서를 같은 읽기 스냅숏으로 본다.
  어드민 상품 상세와 같이 그룹 진열 순서·그룹 아이디 순으로 `색상: 빨강 · 사이즈: M`처럼 표시한다. 은퇴한 그룹·값도 이름을 유지하며 찾을 수 없는 값이 있으면
  `알 수 없는 옵션`을 끝에 한 번 붙인다. 이름·순서 변경은 다음 조회에 반영되고, 추천 수치·상태·계산 시각은 기존 스냅숏을 따른다.
  옵션 값과 그룹은 페이지 안에서 각 한 번 이하로 벌크 조회한다.
- 정렬: 상태(지금 주문 필요 → 납기 입력 필요 → 재고 충분 → 최근 판매 없음) → 버틸 일수 짧은 순(없으면 뒤) → SKU 아이디. `status` 로 한 상태만 거를 수 있다.

**설명 요청 (#815)** — `POST /api/v1/admin/stocks/reorder-suggestions/explanations`은 조회한 추천의 SKU와 계산 시각을 받는다.
같은 운영자·세대의 영수증은 작업 종료나 추천 교체 뒤에도 같은 작업 ID를 돌려준다.
새 등록을 여는 환경은 기존 재주문 설명 작업 핸들러와 기능별 OpenAI 설정이 필요하다. 모든 워커에서 실행 구성을 먼저 배포한다.
설명은 추천 수량과 상품·재고 데이터를 변경하지 않는다.

**설명 목록 표시 (#815)** — 각 추천 행의 `explanation`과 `explanationGeneratedAt`은 같은 활성 세대·SKU·요청자의 완료 결과를 읽는다.
페이지당 한 번 읽으며, 오래된 추천 또는 새 세대로 교체된 조회에는 설명을 붙이지 않는다. 실행 게이트가 꺼졌거나 저장 결과 조회를 할 수 없으면 두 필드는 null이다.

**설명 입력 internal (#815 P1)** — `GET /internal/v1/stocks/reorder-suggestions/{skuId}/explanation-input?calculatedAt=<ISO instant>`.
계산 상태 행과 SKU 단건 추천을 읽기 전용 REPEATABLE_READ 트랜잭션으로 읽는다. 현재 저장된 계산 시각에만 일치해야 하므로 계산된 지 오래된 현재 스냅숏도 읽을 수 있다.

- `skuId`(문자열), `calculatedAt`, `productName`, `salesWindowDays`, `safetyDays`, `coverDays`, `availableQuantity`, `netSoldQuantity`, `effectiveDays`,
  `recentSoldQuantity`, `previousSoldQuantity`, `daysOfCover`, `leadTimeDays`, `leadTimeSource`, `incomingQuantity`, `reorderPointQuantity`, `recommendedQuantity`, `status`, `uncertainties`만 반환한다.
- 상품명은 조회 시점 카탈로그의 이름이다. 수치와 상태는 저장한 추천 그대로 쓰고 납기 등 미상 수치는 null을 유지한다. 납기 출처와 상태는 코드, 불확실성은 코드 배열이다.
- 이름과 추천 수치 조회에 주문·고객 원본, 상품 아이디, 옵션, 금액, 공급처를 쓰지 않는다. SKU 아이디와 계산 시각은 작업 연결에 쓰며 후속 AI 입력에는 SKU 아이디를 보내지 않는다.
- 이 API의 책임은 입력 조회다. 추천 수량의 정본은 기존 산식과 저장 스냅숏에 있다.

**설명 준비 입력 저장 (#815 P2a)** — operations는 SKU 아이디, product가 반환한 정확한 마이크로초 계산 시각, 설명 레시피 버전으로 최초 입력을 고정한다.
조회 시점의 카탈로그 상품명을 한 줄로 정제하고 인식 가능한 개인정보 패턴을 마스킹한다. 판매·재고 집계, 납기·미입고와 불확실성 코드만 함께 저장한다.
같은 요청자가 같은 키로 재시도하면 카탈로그 이름이 바뀌어도 최초 입력을 재사용한다. 다른 요청자에게는 소유자나 작업 식별자 없이 충돌을 반환한다. 새 스냅숏의 입력은 별도 키로 저장한다.

P2a에서는 준비 입력의 저장 계약만 배포한다. 실제 핸들러와 작업별 소유권 정책을 마련한 뒤 작업 등록과 영수증을 같은 트랜잭션으로 확정하고 product의 어드민 요청을 활성화한다.
실행 전에 계산 시각을 재검증하고 설명은 같은 세대의 추천 행에만 표시한다.

**켜는 순서**: ① R1 · R2 운영 DDL 적용 → ② product 배포(게이트 OFF) → ③ 업무 결정 값 확인 후 `REORDER_SUGGESTION_ENABLED=true` 로 재기동 →
④ 첫 계산은 5분 뒤, 목록의 `calculatedAt` 확인. 롤백은 게이트 OFF(마지막 스냅숏은 남아 `stale=true` 로 보인다).

## 판매 속도 기반 기준 (B안)

고정 기준(`threshold_quantity`)은 그대로 두고, **SKU 단위 opt-in** 으로 판매 속도 기준을 함께 쓴다(#229 B안 결정). 켜지 않은 SKU 는 쿼리 결과 · 정렬 · 칸 값이 이전과 같다.

```text
적용 기준 = opt-in 이고 신선한 스냅숏에 재주문 시점 수량이 있으면 max(고정 기준, 재주문 시점 수량), 아니면 고정 기준
재주문 시점 수량 = reorder_suggestion.reorder_point_quantity = ceil(sold × (L + S) / D)   (R2 산식 그대로)
```

- 판매 속도 항은 새로 계산하지 않고 재주문 추천 스냅숏(R2 · R3)을 재사용한다. 판매 기간 W · 안전 일수 S · 기본 납기는 `stock.reorder.*`, L 은 SKU 납기 ?? 기본 납기다.
  비교 대상은 현재 **판매 가능 수량만**이다 — 재주문 추천의 position(가용 + 입고 예정)과 달리 입고 예정 수량을 더하지 않으므로, 추천 화면이 "재고 충분"이어도
  품절 임박 목록에는 오를 수 있다(입고 전 품절 위험을 알리는 쪽을 택함).
  별도 산출 설정은 없다. 납기가 없어 재주문 시점 수량이 null 이거나 스냅숏에 그 SKU 행이 없으면 고정 기준만 쓴다. 판매가 0 이면 재주문 시점 수량이 0 이라 고정 기준이 된다.
- opt-in: 어드민 `PUT .../low-stock-policy` 본문의 선택 칸 `velocityThresholdEnabled`. **빠지거나 null 이면 기존 값을 유지**하고 처음 만드는 정책은 꺼짐이다 —
  기존 FE 가 기준 수량만 다시 저장해도 opt-in 이 풀리지 않는다. 유지 값은 SKU 잠금 안에서 기존 정책을 읽어 정한다. 새 오류 코드는 없다.
- 신선도: 스냅숏 상태 행(`reorder_snapshot_state`)의 계산 시각이 `지금 − stock.alert.velocity-threshold.max-snapshot-age` 이상일 때만 판매 속도 기준을 쓴다
  (기본 6h, 1분~7일이고 `stock.reorder.fixed-delay` 보다 길어야 함, 벗어나거나 빠지면 기동하지 않음 — `StockAlertVelocityThresholdProperties` · `StockAlertVelocityThresholdConfig`).
  상한이 재계산 간격 이하이면 정상 주기에서도 판매 속도 기준 ↔ 고정 기준이 바뀌어 operations 가 해소 뒤 새 알림을 반복하므로 기동 시 막는다. 상태 행이 없거나 오래되면(재계산 게이트 OFF · 장애)
  **모든 SKU 가 고정 기준만** 쓰고 목록 쿼리는 스냅숏 테이블을 조인하지 않는 기존 쿼리 그대로다. 판정은 `StockAlertProcessor` 가 하고 포트에 boolean 으로 넘긴다.
- 조회: 신선할 때만 `reorder_suggestion`(PK `sku_id`)을 LEFT JOIN 하고 `case when opt-in and 재주문 시점 수량 > 고정 기준 then 재주문 시점 수량 else 고정 기준 end` 를
  적용 기준으로 쓴다(QueryDSL, SKU 당 한 행). 어드민 목록 · count · internal 커서가 같은 적용 기준을 쓰며 정렬(어드민 수량 → SKU 아이디, internal SKU 아이디)은 그대로다.
  어드민 목록은 상태 행 · 목록 · count 를 같은 REPEATABLE_READ 읽기 트랜잭션에서 읽는다(쿼리 3회, SKU별 단건 조회 없음). 재고 · 선점 행은 읽기만 한다.
- 응답 칸(어드민 · internal 목록 공통): `thresholdQuantity` = 적용 기준, `configuredThresholdQuantity` = 저장된 고정 기준,
  `velocityThresholdQuantity` = opt-in 이고 신선한 스냅숏에 값이 있을 때의 재주문 시점 수량(고정 기준보다 작아도 싣는다, 없으면 null),
  `thresholdBasis` = `{code,name,description}` — `SALES_VELOCITY`("판매 속도 기준")는 적용 기준이 판매 속도 값에서 왔을 때(고정 기준보다 클 때)만, 그 밖은 `FIXED`("고정 기준").
  정책 GET/PUT 응답에는 `velocityThresholdEnabled` 가 더해진다. operations 품절 임박 점검은 `skuId` 만 읽으므로 바뀌지 않고, opt-in SKU 가 판매 속도 기준으로
  새로 품절 임박이 되면 기존 규칙대로 새 알림 대상이 된다(스냅숏이 오래돼 고정 기준으로 돌아가면 부재 · 해소 판정 대상).
- 알려진 한계: 재계산이 `max-snapshot-age` 넘게 멈추면 판매 속도 기준으로만 들어온 SKU 가 목록에서 빠지고, operations `resolve-after`(기본 6h) 뒤 해소된 다음
  스냅숏이 돌아오면 새 알림이 한 번 더 난다. internal 커서 조회는 페이지마다 신선도를 따로 판정하므로 한 순회 안에서 경계를 넘으면 페이지별 기준이 다를 수 있다 —
  operations 는 처음 빠진 SKU 를 표시만 하고 `resolve-after` 동안 연속으로 빠져야 해소하므로 중복 · 누락 알림으로 이어지지 않는다.
- 운영 DDL(앱 배포 전, 스냅숏 `ddl/product-schema.sql` 과 같음):

  ```sql
  set client_encoding = 'UTF8';
  begin;
  alter table if exists product.stock_alert_policy add column if not exists velocity_threshold_enabled boolean default false not null;
  comment on column product.stock_alert_policy.velocity_threshold_enabled is
      '판매 속도 기준 opt-in. 켜면 적용 기준 = max(고정 기준, 신선한 재주문 추천 스냅숏의 재주문 시점 수량)';
  commit;
  ```

- 켜는 순서: ① 위 DDL 적용 → ② product 배포(기존 정책은 모두 opt-in false 라 동작 변화 없음) → ③ 재주문 추천 정기 재계산
  `REORDER_SUGGESTION_ENABLED=true`(R3 켜는 순서)가 켜져 있어야 스냅숏이 신선하게 유지되어 판매 속도 기준이 실제로 동작한다 → ④ 운영자가 SKU 별로 opt-in.
  롤백은 이전 이미지(컬럼은 남겨도 무해) 또는 재계산 게이트 OFF(스냅숏이 오래되면 자동으로 고정 기준만 쓴다). 새 Vault 비밀은 없다.

## 고객 재입고 알림 신청 (③-1)

로그인 고객이 품절 옵션(SKU)에 재입고 알림을 신청 · 취소한다. product 는 **신청을 저장하고, 재입고 때 트리거만 낸다**(아래 ③-2b) —
발송 · 마케팅 수신 동의 판정 · 야간 제한은 operations(#230) 몫이다.

| API (`hasRole('CUSTOMER')`) | 내용 |
|-----------------------------|------|
| `PUT /api/v1/products/{productId}/restock-alerts/{skuId}` | 신청. 이미 신청했으면 처음 신청을 그대로 돌려준다(멱등, 재고가 바뀌었어도) |
| `DELETE /api/v1/products/{productId}/restock-alerts/{skuId}` | 내 신청 취소. 없어도 200 |
| `GET /api/v1/products/{productId}/restock-alerts` | 이 상품에서 내가 신청한 옵션 목록(SKU 아이디 순, 상품 상세 버튼 상태) |

- 응답 `{productId, skuId, subscribedAt}`(목록은 `{subscriptions:[…]}`), 아이디는 문자열. 회원 아이디는 토큰에서만 받고 응답 · 로그에 싣지 않는다.
- 새 신청 조건: 노출 상품(숨김 · 삭제 404 `RESTOCK_ALERT_001`) · 그 상품의 옵션(404 `002`) · 상품과 옵션 모두 판매 중(판매 종료 409 `003`) ·
  재고 관리 옵션이고 판매 가능 0(재고 행이 없으면 품절, 무제한 · 재고 있음 409 `004`) · 회원당 신청 100개 미만(409 `005`). 검증 `RESTOCK_ALERT_101~102`.
- 회원당 상한은 **삭제된 상품(soft delete)의 SKU 신청을 세지 않는다**. 상품 삭제는 되돌리는 경로가 없어 그 신청은 다시 발송될 수 없고, 상품 상세도 404 라
  고객이 화면에서 찾아 지울 수 없다 — 세면 상한 칸만 영구히 차지한다. 숨김 · 판매 종료 상품의 신청은 판매를 다시 열면 발송되므로 그대로 센다.
  SKU · 상품 행을 찾지 못한 신청은 보수적으로 센다. 삭제된 상품의 신청 행은 지우지 않고(본인 DELETE 는 그대로 동작), 트리거도 내지 않는다(삭제 상품은 판매 종료).
  조회는 `count + not exists(SKU · 상품 PK)` 한 번이며 DDL 은 없다(`RestockAlertSubscriptionRepository#countLimitedByMemberId`).
- 저장: `product.restock_alert_subscription`(아이디 Snowflake, 회원 · SKU, 유니크 `(member_id, sku_id)`, 인덱스 `sku_id`). 같은 회원 × 옵션 동시 신청은 유니크 키로
  한 행만 남고, 진 쪽은 새 읽기 트랜잭션으로 이긴 신청을 돌려준다. 재고는 읽기만 하고 잠그거나 바꾸지 않는다. 이름 · 연락처 · 이메일은 저장하지 않는다.
## 재입고 알림 트리거 (③-2b)

어드민 재고 조정(`PATCH /api/v1/admin/stocks/{skuId}`)이 **품절(재고 관리 · 판매 가능 0 이하) → 판매 가능(재고 관리 · 양수 또는 무제한)** 전이일 때만,
그 조정 트랜잭션 안에서 SKU 신청자마다 마케팅 트리거를 outbox(`product.outbox`)에 쓰고 신청 행을 지운다(`RestockTriggerProcessor`). 조정 사유(입고 · 실사 · 관리 전환)와 무관하다.
재고 변경 · 조정 이력 · outbox · 신청 삭제가 함께 커밋되거나 함께 롤백된다 — outbox 쓰기가 실패하면 조정도 실패한다(알림만 빠진 재입고가 생기지 않는다).

- 계약: 토픽 `<ns>.product.marketing-trigger`, 키 회원 아이디, 페이로드 v1 `{scenario:"RESTOCK", memberId(문자열), subjectKey, occurredAt}`
  ([marketing-consent-guide.md](marketing-consent-guide.md) 트리거 계약). 이름 · 연락처 · 상품명 · 금액은 싣지 않는다. 발송 · 수신 동의 · 야간 제한은 operations(#230) 몫이다.
- 대상 키 `sku:<skuId>:s:<신청 아이디>` — operations 의 (시나리오, 회원, 대상 키) 유니크는 영구라, 신청마다 다른 키를 써서 다시 품절 → 재신청 → 재입고 때 새 알림이 된다.
- 판정 기준은 조정 이력에 남는 조정 전 · 후 값이다. 판매 가능 → 판매 가능(수량만 늘림) · 품절 → 품절은 보내지 않는다.
- 상품이 숨김 · 삭제 · 판매 종료이거나 옵션이 판매 종료면 보내지 않고 **신청을 남긴다** — 판매를 다시 열고 다음에 품절 → 판매 가능이 될 때 보낸다.
  삭제된 상품은 다시 열 수 없어 그 신청은 발송되지 않고 행만 남는다(회원당 상한에는 세지 않는다 — ③-1 절).
- **결제 후 취소 · 반품의 재고 복원으로 판매 가능해져도 `RESTOCK` 트리거를 발행하지 않는다**(#856 정책 결정). 결제 전 선점 해제 · 만료도 마찬가지다.
  - 소량 복원된 재고는 알림이 도착하기 전에 다시 품절될 수 있다. 복원에도 현행 트리거를 적용하면 outbox 기록 시 신청이 삭제되므로, 다시 품절되면 고객이 다음 알림을 받기 위해 재신청해야 한다.
  - 환불 확정 후 재고 복원은 재고 증가와 복원 기록을 한 트랜잭션에서 처리한다([order-flow-guide.md](order-flow-guide.md) §3-1).
    같은 트랜잭션에 신청자별 outbox 기록과 신청 삭제를 추가하면, 쓰기 실패가 재고 복원까지 롤백시키고 신청자 수에 따라 복원 지연과 재시도 부담이 늘 수 있다.
- 규모: 한 SKU 신청자 수에 상한을 두지 않는다. outbox 는 배치 INSERT(`batch_size` 50), 신청 삭제는 IN 1,000개씩이다. PostgreSQL 17 시험(`RestockTriggerPostgresTest`)이
  신청자 1,000명을 한 트랜잭션에서 쓰고 지우는 시간을 `RESTOCK_TRIGGER_PROBE` 로 남기고 5초 미만을 단언한다. **신청자가 수만 명이면 어드민 조정 응답이 그만큼 길어지고
  outbox 가 한꺼번에 쌓인다** — 그 규모가 보이면 비동기 팬아웃(재입고 사건만 기록하고 스케줄러가 나눠 발행)으로 바꾼다.
- 메시징이 꺼져 있으면(`MESSAGING_ENABLED=false`) outbox 행은 쌓이기만 하고, 켜면 쌓인 것부터 나간다. 켜려면 토픽 `product.marketing-trigger` 와 `.dlt` 가 먼저 있어야 한다
  (`required-topics` — 없으면 product 가 뜨지 않는다).

## 탈퇴 회원 신청 정리 (#1927)

고객 탈퇴 이벤트(`<ns>.auth.member-withdrawn` v1, #884)를 `MemberWithdrawnEventListener` 가 그룹 `<ns>.product.member-withdrawn` 으로 받아 **그 회원의 재입고 알림 신청을 모두 지운다**.
신청이 없어도 정상 처리다. 처리 기록(`processed_event`)과 삭제가 한 트랜잭션이라 같은 이벤트가 다시 와도 한 번만 처리한다. 재고 · 선점은 읽지도 쓰지도 않는다.

- 스위치: `commerce.messaging.enabled` 와 `product.member-withdrawn.consumer.enabled`(`PRODUCT_MEMBER_WITHDRAWN_CONSUMER_ENABLED`, 기본 false)가 모두 true 일 때만 리스너와
  토픽 · DLT 확인을 등록한다. 공용 `required-topics` 에는 넣지 않는다. 켜는 순서는 [deploy-guide.md](deploy-guide.md) 탈퇴 회원 신청 정리 절.
- 계약 정본은 auth-service `MemberWithdrawnMessage` 다. product 는 `memberId` 만 읽는다. 종류 · 생산자 · aggregateType · 버전이 다르거나 아이디가 양의 정수 문자열이 아니거나
  페이로드 · aggregateId · Kafka 키의 회원이 서로 다르면 지우지 않고 바로 DLT 다. DB 오류는 재시도 뒤 DLT 다. 로그 · 예외에는 eventId 와 지운 건수만 남긴다.
- auth 재조회는 하지 않는다. 돈 · 재고를 바꾸지 않고, 위조 이벤트의 최대 피해는 한 회원의 신청이 지워지는 것이라 다시 신청하면 된다.
- 재입고 트리거와 겹칠 때(PostgreSQL READ COMMITTED): 같은 신청 행을 지우는 쪽이 앞 트랜잭션의 커밋을 기다렸다가 이미 지워진 행을 건너뛴다. 정리의 대기는 쿼리 상한 5초까지이고
  넘으면 재시도한다. 트리거와 정리가 하나씩 겹치면 겹치는 행이 하나뿐이라 교착하지 않는다(`RestockTriggerPostgresTest`). 서로 다른 SKU 의 트리거 둘 이상과 서로 다른
  회원의 정리 둘 이상이 한꺼번에 겹치면 드물게 교착할 수 있다. PostgreSQL 이 한쪽을 롤백하며, 정리는 재시도되고 재고 조정은 어드민이 다시 한다.
- 탈퇴 정리 전에 트리거가 신청을 읽었으면 탈퇴 회원의 트리거도 `product.marketing-trigger` 로 나간다. 발송은 operations 가 막는다 — 예약할 때(`MarketingTriggerFacade#receive`)와
  보내기 직전(`MarketingDeliveryJobProcessor#execute`)에 auth 의 최신 동의를 다시 묻고, auth 는 탈퇴 회원을 동의 목록에서 뺀다(`MemberAgreementRepository#findLatestAgreed`).
- 남은 한계
  - 발송 직전 동의 확인과 채널 호출 사이에 탈퇴가 커밋되면 그 한 건은 나갈 수 있다.
  - 게이트웨이 고객 접속 차단(#1939, 기본 꺼짐)이 꺼져 있으면 다른 기기의 access 토큰(과 차단에 실패한 토큰)은 만료(기본 30분)까지 유효하다. 정리와 겹치거나 그 뒤에 그 토큰으로 신청하면 행이 남는다. 발송은 위 동의 확인이
    막지만 행을 다시 지우는 경로는 없다.
  - DLT 로 간 이벤트는 자동으로 다시 처리되지 않는다. 운영자 알림은 operations 의 `DLT_ALERT_MEMBER_WITHDRAWN_ENABLED` 를 켜야 온다(#1931,
    [anomaly-notifications.md](anomaly-notifications.md) "운영자 대응 절차" 4). ERROR 로그와 `commerce.messaging.consumer.dlt.total` 지표로도 확인하고, 원인을 고친 뒤
    보존 기간 안에 원 토픽으로 다시 보낸다.
  - 토픽 보존은 7일이다. 탈퇴 이벤트가 그보다 오래 소비되지 않으면 그 회원의 신청은 남는다.

## 검증 범위

H2 웹 흐름은 실제 저장·교체·해제, 정책 변경 전후 재고 수량 보존, ADMIN 인가 및 검증 오류 봉투를 확인한다.
PostgreSQL 테스트는 재고 미등록·0·기준과 같음·기준 초과·무제한·숨김·판매 중지·삭제·미설정,
페이지/count·정렬과 첫 동시 등록·설정 후 삭제의 SKU 잠금을 실제로 실행한다. 감사 단위 테스트는 성공/실패·운영자 전달을 확인한다.
Docker가 없는 로컬에서는 PostgreSQL 테스트를 건너뛰며 CI에서 실행한다.

판매 속도 기준(B안)은 `StockAlertPolicyTest`(opt-in 유지 규칙 · 기준 출처), `StockAlertProcessorTest`(신선도 없음 · 경계 포함 · 1µs 초과 · 커서),
`StockAlertVelocityThresholdPropertiesTest`(범위), 프레젠터 · 컨트롤러 시험(칸 · 요청 JSON), H2 흐름 `StockAlertFlowIntegrationTest` ·
`StockAlertInternalFlowIntegrationTest`(opt-in 아님 · max · 납기 null · 행 없음 · 경계 · count · 정렬 · 오래된 스냅숏)와
`StockAlertPolicyRepositoryAdapterTest`(PostgreSQL — 같은 판정과 쿼리 3회)로 확인한다.

탈퇴 회원 신청 정리는 `MemberWithdrawnFlowTest`(내장 Kafka · H2 — 삭제 범위 · 중복 · 계약 위반 DLT · 롤백 뒤 재시도), `MemberWithdrawnEventListenerTest`(아이디 대조 · 로그),
`MemberWithdrawnConsumerConfigTest`(스위치)와 `RestockTriggerPostgresTest`(트리거와 겹침)로 확인한다.

정기 점검은 `LowStockAlertPolicyTest`(판정), `LowStockObservationClientTest`(원천 계약), `LowStockAlertPersistenceH2Test`/`PostgresTest`(저장 계약),
`LowStockAlertSchedulerFacadeTest`(순서·실패 경계·잘린 스캔), `LowStockAlertActivationTest`(게이트·설정 범위),
`LowStockAlertFlowTest`(H2 — 기준 아래로 내려간 SKU 2개 → 수신자별 1건 → 다음 주기 0건 → 완전 스캔 부재·해소 → 재진입 1건 → 커밋 뒤 SSE),
`LowStockAlertPostgresTest`(실제 JDBC ShedLock·호출자 트랜잭션 롤백과 독립 커밋)로 확인한다. 흐름 시험은 전체 `@SpringBootTest`가 아니라 JPA slice다.
