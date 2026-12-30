# 일별 매출 요약 (#220)

operations-service `salesreport` 컨텍스트가 매장 시간대 하루 단위의 매출 요약을 쌓는다. 원천은 세 서비스의 operations 전용 internal 집계이고,
operations 는 그 결과를 날짜 단위로 저장만 한다 — 주문 · 결제 원장을 다시 계산하지 않는다. 기간(일 · 주 · 월) 리포트와 어드민 API 는 §7 (#220 PR3b) 이다.

## 1. 원천과 흐름

| 원천 | API | 쓰는 값 |
|------|-----|---------|
| order-service | `GET /internal/v1/orders/sales-summary?from=&to=` (`order-flow-guide.md` §2-6) | 통화 · 배송 범위별 매출, 상품별 항목 합, 정의 버전, 상품 행 잘림 여부 |
| payment-service | `GET /internal/v1/payments/approval-summary?from=&to=` (#550, `payment-guide.md`) | 통화 · 결제수단별 승인 건수 · 최초 승인 원금 |
| product-service | `GET /internal/v1/products/categories?ids=` (#220 PR2) | 상품의 현재 대표 · 최상위 카테고리 |

```text
SALES_DAILY_AGGREGATE (작업 엔진, 트랜잭션 밖)
  날짜마다(최신 먼저):
    checkpoint → order 1번 · payment 1번 · product 100개씩 → (취소면 멈춤)
    → SalesDailyReportWriteProcessor.replace (@Transactional: 세 테이블 그 날짜 DELETE → INSERT)
```

- 진입은 작업 핸들러 `SalesDailyAggregateJobProcessor`(JobHandler, 권한 `REPORT_READ`) 다. 원천 호출은 트랜잭션 밖이고 날짜마다 트랜잭션이 따로다 — 한 날짜의 실패가 앞서 끝낸 날짜를 되돌리지 않는다.
- 저장은 **날짜 단위 통째 교체**다. 원천 값이 같은 날짜를 다시 집계하면 집계값이 같고 행이 중복되지 않는다. 교체는 한 트랜잭션에서 완료한다.
  같은 날짜를 두 실행이 동시에 교체하면 늦은 쪽이 uk 위반으로 롤백되고 작업 엔진이 재시도한다. 인스턴스당 동시 실행은 1건이다.

## 2. 정의

- **하루는 매장 시간대**(`operations.sales-report.zone`, 기본 `Asia/Seoul`)의 [그날 00:00, 다음 날 00:00) 이다. 이 구간을 UTC Instant 로 바꿔 원천을 1일 창으로 부른다.
  서머타임이 있는 시간대면 23 · 25시간인 날이 생긴다 — 그대로 그날이다.
- **매출 코호트는 결제 승인일**이다 — order §2-6 정의 v1 그대로(현재 주문 상태로 거르지 않는다, 금액은 주문 스냅숏, 환불은 환불이 기록된 클레임의 예상 환불액).
  요약 · 상품 행에 원천 `definitionVersion` 을 함께 저장한다 — 정의가 바뀌면 같은 테이블의 서로 다른 버전 행을 구분할 수 있다.
- **재집계 창** — 코호트 지표라 결제일 뒤에 생긴 취소 · 반품 · 환불이 과거 날짜의 수치를 바꾼다. 정기 실행은 매장 시간대 어제부터 거꾸로
  `operations.sales-report.recompute-days`(기본 30, 1 ~ 62)일을 다시 집계한다.
  - 근거: order 에 반품 가능 기간 설정은 없고 반품은 구매 확정 전까지 받는다. 자동 구매 확정(`order.purchase-confirmation.auto.period`, 기본 7일)은 배송 완료 뒤부터라
    결제일로부터 배송 기간 + 7일 안팎에서 끝난다 — 여유를 두어 30일이다.
  - **이 창보다 늦게 확정된 환불 · 클레임은 과거 수치에 반영되지 않는다.** 필요하면 `{"date":"yyyy-MM-dd"}` payload 로 그 하루를 다시 집계한다(어드민 등록 경로는 아직 없다 — §7 의 API 는 리포트만 만든다).
- **상품명은 집계 당시 주문 스냅숏 이름**이다(그 묶음에서 가장 최근 주문 항목의 주문 시점 이름). 현재 상품명이 아니다.
- **일별 카테고리의 원천은 집계 시점의 상품 분류**다(결정 D5). 주문의 `OrderQuoteLine`과 `OrderItemEntity`에는 상품·SKU ID, 주문 시점의 이름, 금액·통화가 있고 판매 시점 카테고리나 카탈로그 버전은 없다.
  주문 서비스는 상품 ID와 줄 금액 통화별로 수량과 줄 금액을 집계한다.
  [주문 항목 저장](../service/order-service/src/main/java/com/commercefoundry/domainlayer/order/adapter/out/persistence/entity/OrderItemEntity.java) · [주문 상품 집계](../service/order-service/src/main/java/com/commercefoundry/domainlayer/order/adapter/out/persistence/repository/custom/OrderSalesSummaryCustomRepositoryImpl.java)
- operations는 상품 ID로 product의 현재 `product.category_id`와 현재 최상위 경로를 조회한다. 재집계하면 그때 조회한 분류를 기록한다.
  상품 행이 없거나 현재 경로를 풀 수 없어 응답에서 빠진 상품은 **미분류**로 저장하고 카테고리 네 칸을 null로 둔다.
  이 미분류는 집계 시점 조회의 결과다. 기존 일별 행과 현재 메뉴에는 판매 시점의 분류를 복원할 근거가 없다.
  판매 시점 기준 집계에는 당시 분류를 주문 항목에 연결할 수 있는 신뢰할 만한 이력이 필요하다.
  [대표 카테고리 조회](../service/product-service/src/main/java/com/commercefoundry/domainlayer/product/adapter/out/persistence/repository/ProductRepository.java) · [최상위 경로 조회](../service/product-service/src/main/java/com/commercefoundry/domainlayer/product/application/service/ProductCategoryInternalFacade.java)
- **결제수단 행은 #550 최초 승인 원금**이다. 부분 · 전액 취소 뒤에도 줄지 않는다 — 순매출 · 환불 · 정산액이 아니다. 기준일은 PG 승인일이라 주문 결제 승인일 코호트와 같은 날이지만
  늦은 승인(`LATE_APPROVED`)은 빠진다. 두 표의 합이 맞아야 한다고 가정하지 않는다.
- **통화는 섞지 않는다.** 금액은 최소 화폐 단위 정수(KRW 원, USD 센트)이고 행마다 통화가 하나다. 환산 · 통화 합산을 하지 않는다.
- **상품 행 상한** — order 가 통화별 1000행에서 자르면(`productsTruncated = true`) 그날 상품 행에 그 값을 함께 남기고 결과 JSON 의 `truncatedDays` 에 센다.
  잘린 날의 카테고리 합은 전체가 아니다.
- 주문 · 회원 식별자, 고객 정보는 저장하지 않는다.

## 3. 테이블 (스키마 `operations`)

| 테이블 | 키(uk) | 내용 |
|--------|--------|------|
| `sales_daily_summary` | (sales_date, currency, shipping_scope) | 결제 승인 주문 수 · 상품 합계 · 배송비 · 결제 금액 · 환불액 · 순매출 · 취소/반품 주문 수 · 정의 버전 · 집계 시각 |
| `sales_daily_product` | (sales_date, product_id, currency) | 상품명(스냅숏) · 수량 · 줄 금액 · 주문 수 · 카테고리 네 칸(null = 미분류) · 상품 행 잘림 · 정의 버전 · 집계 시각 |
| `sales_daily_payment_method` | (sales_date, currency, method) | 결제수단 코드 · 승인 건수 · 최초 승인 원금 · 집계 시각 |

- 아이디는 Snowflake, 행은 고치지 않는다(교체만). 엔티티는 `Persistable#isNew()` 가 언제나 true 라 Spring Data `delete(entity)` · `deleteAll()` 이 행을 건너뛴다 —
  지우기는 bulk DELETE(`deleteAllOfDate`) 만 쓴다.
- 금액 · 건수는 check 제약으로 음수를 막는다. 운영 DDL 은 스냅숏 `src/test/resources/ddl/operations-schema.sql` 의 세 테이블이다 (#220 PR3a 본문).

## 4. 실패 · 재시도

| 코드 | 재시도 | 언제 |
|------|--------|------|
| `SALES_REPORT_DISABLED` | 아니오 | 기능 플래그가 꺼져 있다 |
| `SALES_REPORT_PAYLOAD_INVALID` | 아니오 | payload 가 `{}` · 비어 있음 · `{"date":"yyyy-MM-dd"}` 가 아니거나 매장 시간대 오늘 이후 날짜 |
| `SALES_REPORT_SOURCE_UNAVAILABLE` | 예 | 서킷 열림 · 전송 실패 · 타임아웃 · 5xx |
| `SALES_REPORT_SOURCE_REJECTED` | 아니오 | 4xx — 서비스 토큰 · 허용 호출자 · 요청 창 문제 |
| `SALES_REPORT_SOURCE_INVALID` | 아니오 | 성공 봉투가 아님 · 본문 해석 실패 · 계약 위반(빠진 칸 · 음수 · 중복 키 · 행 안 통화 불일치 · 길이 초과) |

- 원격 실패 모델은 `SalesReportRemoteFailure`(`coding-conventions.md` §10) 이고, 서킷 · 계약 검사는 `SalesReportSourceInternalResponseSupport` 한 곳이다.
  서킷은 대상 공용 인스턴스(`order-service` · `payment-service` · `product-service`)를 쓴다. 계약 검사는 서킷 밖이다.
- 재시도는 실행할 때 대상 날짜를 다시 정한다. 날짜를 생략하면 매장 자정 뒤 재집계 창이 이동하고, `date`를 지정하면 그 날짜를 다시 읽는다.
  재시도 대상에 포함된 날짜는 앞선 시도에서 저장했어도 새로 읽은 원천 값으로 교체한다. 시도 횟수 · 백오프는 엔진 기본값(3회)이다.
- 운영자 안내 문구는 핸들러 `failureNotice` 에 있다. 오류 메시지에는 날짜만 남긴다.

## 5. 비용과 시간 상한

- 날짜 하나 = order 1번 + payment 1번 + product ⌈상품 수 / 100⌉번(상품 행은 통화별 최대 1000행 → 통화 하나면 최대 10번, 둘 다 잘리면 최대 20번).
- 기본 30일 정기 실행은 order 30번 · payment 30번 · product 보통 30번(상품이 100개 이하인 날) ~ 최대 300번이다.
- 서버 쪽 상한(order 읽기 트랜잭션 5초 · payment 2초 · product 짧은 조회 1초 안팎)으로 날짜당 최악 약 17초 → 30일 약 8.5분, 설정 상한 62일 약 17.6분.
  보통은 날짜당 1 ~ 3초(30일 1 ~ 2분)다. 한 시도의 실행 상한은 **20분**(`maxRunDuration`) 이다. 타임아웃이 나면 그 자리에서 재시도 가능 실패로 끝나 상한까지 늘어지지 않는다.
- Feign 읽기 타임아웃: `orderSalesSummaryClient` 10초, `paymentApprovalSummaryClient` 5초, `productCategoryClient` 기본 3초(모두 connect 2초).
- order · payment 집계는 `approved_at` 인덱스 없이 스캔한다(각 가이드의 스캔 주의). 30일 재집계는 하루 창 30번이라 31일 창 한 번보다 질의 수가 많다 —
  운영 데이터로 지연을 본 뒤 창 묶음 · 인덱스를 검토한다.

## 6. 운영

- 설정: `operations.sales-report.enabled`(`SALES_REPORT_ENABLED`, 기본 false) · `zone`(`SALES_REPORT_ZONE`, 기본 `Asia/Seoul`) · `recompute-days`(`SALES_REPORT_RECOMPUTE_DAYS`, 기본 30). 비밀이 아니다.
- 켜는 순서: 운영 DDL(세 테이블) 적용 → 배포 → 플래그 켜기 → `operations.jobs.planner.schedules` 에 `SALES_DAILY_AGGREGATE` DAILY(예: 06:00 Asia/Seoul, payload `{}`) 추가.
  핸들러는 플래그와 무관하게 늘 등록된다(플래너는 핸들러 없는 종류면 기동하지 않는다).
- 결과 JSON 은 `{"processedDays":30,"truncatedDays":0,"fromDate":"…","toDate":"…"}` 뿐이다.

## 7. 매출 리포트 (#220 PR3b)

일별 요약 세 테이블을 기간으로 합산해 `sales_report` 에 남긴다. 원천(order · payment · product)을 다시 부르지 않는다.
운영 비서의 매출 문장 문의([operations-assistant.md](operations-assistant.md#매출-문장-문의))는 리포트를 만들지 않고 같은 일별 행을 최대 31일 범위로 합산만 한다(`readRangeTotals`) — 아래 "끝난 기간" 규칙은 리포트에만 적용한다.

```text
SALES_REPORT (작업 엔진, 트랜잭션 밖)
  payload → 기간 확정 → SalesReportStoreProcessor.readGenerationRows (당기 요약 · 상품 합 · 결제수단 · 잘린 날짜 · 직전 요약)
          → SalesReportContent.assemble → save (@Transactional, 새 행)
          → 작업 성공 커밋 → SalesReportGeneratedEvent → (정기 생성만) 리포트 준비 알림
```

당기와 직전 기간의 생성 근거는 짧은 읽기 전용 `REPEATABLE READ` 트랜잭션 하나에서 같은 커밋 시점으로 읽는다. 합산과 저장은 이 읽기 트랜잭션이 끝난 뒤 수행한다.
일별 재집계는 날짜마다 독립적으로 커밋되므로, 같은 읽기 스냅숏에 날짜별로 다른 집계 실행의 결과가 들어갈 수 있다.

### 7-1. 기간 규칙

- 매장 시간대(`operations.sales-report.zone`) 날짜이고 시작일 · 종료일 모두 포함이다. 일간 = 하루, 주간 = 월요일 ~ 일요일, 월간 = 1일 ~ 말일.
- payload `{"period":"DAILY|WEEKLY|MONTHLY","date":"yyyy-MM-dd"(선택),"source":"REQUESTED"(선택)}`.
  date 가 없으면 오늘 바로 앞에 끝난 기간(어제 · 지난주 · 지난달), 있으면 그 날짜가 속한 기간이다.
  **끝나지 않은 기간**(종료일이 오늘 이후 — 오늘 · 이번 주 · 이번 달 포함)은 재시도 없는 실패다.
- `source` 는 어드민 요청 API 만 넣는다. 없으면 정기 생성(SCHEDULED)이다. 다른 칸이 있으면 형식 오류다.
- 어드민 요청은 **요청 시점에 기간을 확정해** payload 에 시작일을 넣는다 — 자정 무렵 대기하다 실행돼도 운영자가 본 기간이 바뀌지 않는다.
- 비교 기준(직전 기간)은 같은 단위의 바로 앞 기간이다 — 전날 · 전주 · 전월. 월간은 달력 월이라 길이가 다를 수 있다(3월 vs 2월).

### 7-2. 리포트 내용 (정의 `v1` · `v2`, `SalesReportContent`)

| 칸 | 내용 |
|----|------|
| `currencies[]` | 통화별(KRW · USD 따로, 환산 · 합산 없음). 이번 기간 · 직전 기간 · 상품 · 결제수단 행에 나온 통화 모두 |
| `totals` | 주문 수 · 결제 금액(gross) · 환불 · 순매출 · 객단가 · 취소/반품 주문 수 · 취소율 · 반품률 |
| `currencies[].dailyNetSales[]` | v2에서만 제공. 현재 기간에 해당 통화의 일별 요약이 있는 날의 `{date, netAmount}`를 날짜 오름차순으로 저장한다. |
| `shippingScopes[]` | 국내(DOMESTIC) · 해외(INTERNATIONAL) 별 주문 수 · 금액 |
| `comparison` | 직전 기간 주문 수 · 결제 금액 · 순매출과 그 차이 · 증감률 |
| `topProducts[]` | 줄 금액 합 순 상위 10개(같으면 수량 많은 순 · 상품 아이디 작은 순). 상품명은 기간 안 가장 늦은 날짜의 집계 당시 이름 |
| `categories[]` | 최상위 카테고리별 수량과 환불 차감 전 주문 줄 금액 합(저장된 상품 행 기준), 미분류는 `classified=false` 한 줄 |
| `paymentMethods[]` | 현재 기간에 통화와 결제수단이 같은 일별 행의 정상 승인 건수와 최초 승인 원금(#550)을 각각 합산 |
| `missingDates` | 기간 안에서 일별 요약도 결제수단 행도 없는 날짜 |
| `truncatedDates` | 원천이 상품 행을 상한에서 자른 날짜(`products_truncated`) — 그날 상품 · 카테고리 합은 전체가 아니다 |
| `previousMissingDateCount` | 직전 기간에서 요약이 없는 날짜 수 |
| `sourceDefinitionVersions` · `notices` | 합산한 일별 행의 원천 정의 버전 · 운영자 안내 문구 |

- **객단가** = 결제 금액 합 ÷ 주문 수를 최소 화폐 단위 정수로 반올림(HALF_UP — 0.5 는 올림). 주문이 없으면 null.
- **취소율 · 반품률** = 취소 · 반품 클레임이 있는 주문 수 ÷ 주문 수(결제일 코호트), 소수 넷째 자리 HALF_UP(0.1234 = 12.34%). 주문이 없으면 null.
- **증감** = 이번 값 - 직전 값, **증감률** = 증감 ÷ 직전 값(소수 넷째 자리). 직전 값이 0 이면 증감률 null.
- 환불은 통화·배송 범위별 환불액과 순매출에 반영한다. `categories[].lineAmount`는 클레임·환불을 차감하기 전 주문 줄 금액의 합이며, 환불을 카테고리에 배분하지 않는다.
  결제수단별 금액은 승인 당시 원금으로 집계한다. 각 합계는 KRW 원과 USD 센트로 따로 유지한다.
- DB에서 (통화, 상품, 상품명, 최상위 카테고리)별 상품 합을 읽는다. 리포트는 통화별로 각 상품의 기간 내 저장 행 중 `sales_date`가 가장 늦은 행의 이름과 분류를 사용한다.
  그 통화에서 상품의 기간 수량과 줄 금액을 모두 해당 최상위 카테고리에 더한다. 가장 늦은 행이 미분류면 기간 합도 미분류 한 줄에 더한다.
  재집계 뒤에도 이미 저장된 리포트는 생성 당시의 분류와 금액을 보존한다.
  [기간 상품·카테고리 합산](../service/operations-service/src/main/java/com/commercefoundry/domainlayer/salesreport/application/model/SalesReportContent.java)
- **매출 기록이 없는 날짜**는 "집계하지 않은 날"과 "매출이 0 인 날"을 구분하지 못한다 — 집계 작업이 매출 없는 날에 행을 남기지 않아서다. 안내 문구도 둘 다로 쓴다.
  AI 요약만 성공한 일별 집계 작업의 이력으로 둘을 가린다(§7-7). 리포트의 `missingDates`와 안내 문구는 그대로다.
- v2는 생성 시 이미 읽은 현재 기간의 일별 요약 순매출을 날짜 · 통화로 나누고 같은 날의 배송 범위를 합친다. 날짜는 매장 시간대 문자열, 금액은 KRW 원 · USD 센트 정수다.
  저장 행의 순매출이 0이면 0을 기록한다. 통화별 일별 요약이 없는 날은 생략한다. 결제수단만 있는 날은 기간 전체 `missingDates`에는 없지만 일별 순매출에도 값이 없다.
  해당 통화에 이번 기간 요약이 한 건도 없으면 빈 배열을 저장한다. v1의 기존 결과에는 일별 추이 칸이 없고, v2의 기간 합계 · 비교 · 원천 정의와 날짜 규칙은 기존과 같다.
- 안내 문구(고정): 결제한 날 기준 · 이후 취소 · 반품으로 바뀔 수 있음 / 30일이 지난 뒤의 취소 · 반품 미반영 / 상품명은 집계 당시 이름 / 카테고리는 지금 기준 /
  결제수단 금액은 순매출이 아님. 기록 없는 날짜 · 잘린 날짜가 있으면 문구가 하나씩 더 붙는다.
- 주문번호 · 회원 · 고객 정보는 결과에 없다. 아이디는 문자열, 날짜는 `yyyy-MM-dd` 문자열이다.

### 7-3. 저장 · 실패

- `sales_report`: id(Snowflake) · period_type · start_date · end_date(포함) · result_json(varchar(262144) — 256KiB 상한. H2 validate 시험과 타입을 맞추려고 text 대신 상한 길이를 둔다) · definition_version · generated_at · job_id · generation_source(SCHEDULED / REQUESTED).
  운영자 요청과 별도 생성 작업은 같은 기간이어도 독립 이력이다. 목록은 아이디 내림차순이며 전체는 PK, 단위별은 `idx_sales_report_period_type_id`를 사용한다.
  날짜를 고정한 정기 작업의 신규 결과는 `recovery_receipt=true`로 저장한다. `uk_sales_report_job_id_recovery_receipt`가 같은 작업의 동시 저장을 한 행으로 제한한다.
  기존 행의 표식은 null로 두고 같은 작업·기간의 정기 행이 여럿이면 가장 작은 리포트 ID를 재사용한다. 기존 행을 갱신하거나 삭제하지 않는다.
- 작업 결과 JSON 은 `{"reportId":"…","periodType":"WEEKLY","startDate":"…","endDate":"…","missingDateCount":0}` 뿐이다.
- 날짜를 고정한 정기 작업을 재개하면 집계 전에 저장 결과를 찾는다. 같은 작업·기간의 저장 스냅숏을 그대로 사용하고 기존 ID·기간·결측일 수로 작업 결과를 확정한다.
  날짜가 없는 기존 플래너 입력은 실행 시점 기준 기간을 사용한다. 운영자 요청은 기존 생성 이력을 유지한다.
- 배포할 때 스냅숏의 nullable 컬럼과 제약을 먼저 적용하고 구 버전 정기 워커 실행을 종료한 뒤 새 워커로 전환한다.
  구 버전이 준비 알림을 보낸 뒤 성공 기록을 잃은 작업은 새 워커가 재개할 때 기존 알림과 중복될 수 있으므로 전환 전에 확인한다.

| 코드 | 재시도 | 언제 |
|------|--------|------|
| `SALES_REPORT_DISABLED` | 아니오 | 기능 플래그가 꺼져 있다 (집계 작업과 같은 `operations.sales-report.enabled`) |
| `SALES_REPORT_PAYLOAD_INVALID` | 아니오 | payload 형식 오류 · 끝나지 않은 기간 |
| `SALES_REPORT_RESULT_TOO_LARGE` | 아니오 | 결과 JSON 이 256KiB 를 넘는다 |
| `SALES_REPORT_DAILY_NET_AMOUNT_OVERFLOW` | 아니오 | 통화별 하루 순매출을 합산한 값이 부호 있는 64비트 정수 범위를 넘어 저장할 수 없다 |
| `SALES_REPORT_PAYMENT_METHOD_TOTAL_OVERFLOW` | 아니오 | 현재 기간의 같은 통화 · 결제수단에서 승인 건수 또는 최초 승인 원금 합계가 부호 있는 64비트 정수 범위를 넘으면 저장 전에 실패한다 |

### 7-4. 어드민 API

| API | 권한 | 응답 | 오류 |
|-----|------|------|------|
| `POST /api/v1/admin/reports/sales?period=&date=` + `Idempotency-Key` | `REPORT_MANAGE`, `@AdminAudited(SALES_REPORT_REGISTER)` | 202 `{jobId, periodType, startDate, endDate}`, no-store | 400 `SALES_REPORT_002` · `103` · `198` · `199`, 409 `003` · `004`, 503 `501` · `502` |
| `GET /api/v1/admin/reports/sales?periodType=&page=&size=` | `REPORT_READ` | `PageResponse<{reportId, periodType, startDate, endDate, source, jobId, definitionVersion, generatedAt}>` 최신순, 결과 JSON 없음 | 400 `101` · `102` · `198` |
| `GET /api/v1/admin/reports/sales/{reportId}` | `REPORT_READ` | 목록 칸 + `notices` + `result`(저장한 JSON 그대로) | 404 `SALES_REPORT_001`, 400 `104` · `198` |
| `GET /api/v1/admin/reports/sales/scheduled-observation?period=&date=` | `REPORT_READ` | 200 `{periodType, startDate, endDate, status, reportId, jobId, sourceFailureDate}`, no-store | 400 `SALES_REPORT_002` · `198` · `199` |

- `operations.sales-report.daily-trend-enabled`(`SALES_REPORT_DAILY_TREND_ENABLED`, 기본 false)가 꺼져 있으면 신규 리포트도 v1으로 저장하며 일별 순매출 계산과 필드를 생략한다.
  이 기본값에서 어드민과 operations-service를 함께 배포할 수 있다. 환경별 모든 어드민에서 v1·v2 상세와 CSV를 읽는 것을 확인한 뒤 운영자가 가드를 켠다.
  가드를 켜면 이후 생성분만 v2로 저장하며 다시 끄면 이후 생성분만 v1으로 돌아간다. 기존 v1은 일별 값을 복원하지 않는다. 이미 저장된 v2를 읽는 어드민은 유지한다.
  조회 권한과 DB 스키마는 기존과 같고 백필은 필요 없다.
- 같은 요청 키는 작업 엔진 멱등 키 `sales-report:{memberId}:{key}` 로 묶는다. 같은 키의 작업이 **대기 · 실행 중이면** 그 작업을 돌려주고(다른 기간이면 409 `003`),
  끝난 뒤 다시 보내면 새 리포트를 만든다. 동시 등록에서 진 쪽은 새 트랜잭션에서 이긴 작업을 읽는다 — 그 사이 끝났으면 409 `004`(다시 시도).
- 진행 · 실패 안내는 어드민 작업 API(`/api/v1/admin/jobs/{jobId}`)로 본다. 게이트웨이 라우트는 `ServiceRoute.OPERATIONS` 의 `/api/v1/admin/reports/**` 다.
- 작업 상세 GET은 기존 `REPORT_READ`와 작업 가시성을 확인한다. 성공한 매출 리포트 작업은 확정된 시도의 결과가 가리키는 리포트 행의 `jobId`가 맞을 때만
  `salesReportId`(문자열)를 제공한다. 같은 작업의 이전 시도가 저장한 행이 있어도 선택 기준은 성공 결과다. 값이 생략되면 FE에서 저장 목록을 안내한다.

#### 정기 리포트 관측 (#220)

`period`는 `DAILY` · `WEEKLY` · `MONTHLY` 중 하나다. `date`에는 매장 시간대의 날짜를 `yyyy-MM-dd` 10자로 넣는다. 연도 범위는 `0001`~`9999`다.
생략하면 매장 시간대의 어제 · 지난주(월~일) · 지난달, 지정하면 그 날짜를 포함하는 완료 기간을 조회한다. 시작일과 종료일은 모두 포함한다.
기간이 끝나지 않았으면 400 `SALES_REPORT_002`다. 집계·리포트 기능이 꺼져 있어도 조회할 수 있다.

`periodType`과 `status`는 `{code, name, description}` 메타데이터다. 아래 표를 위에서부터 적용해 처음 해당하는 상태를 반환한다.
ID의 JSON 타입은 문자열이며, 상태에 해당하는 기록이 없는 칸에는 `null`을 반환한다.

| 상태 | 저장 근거 | 응답의 ID · 실패일 |
|------|----------|--------------------|
| `GENERATED` | 기간 단위·시작일·종료일이 모두 같은 `SCHEDULED` 리포트가 저장됐다. 여러 행이면 ID가 가장 큰 행을 반환한다. 작업 성공 커밋 전에도 저장 행을 관측할 수 있다. | `reportId`, 저장 행의 `jobId`(예전 행은 `null` 가능) |
| `SOURCE_UNAVAILABLE` | 조회 기간 안의 `salesDate=yyyy-MM-dd`와 `SALES_REPORT_SOURCE_UNAVAILABLE`를 보유한 시스템 `SALES_DAILY_AGGREGATE` 작업 중, 해당 날짜에 대한 이후 성공 기록이 없는 가장 최근 작업이다. 실패 근거는 대기·실행·실패 상태에서 읽는다. | 집계 `jobId`, `sourceFailureDate` |
| `IN_PROGRESS` | 해당 기간의 날짜 고정 시스템 `SALES_REPORT` 작업이 대기 또는 실행 중이다. | 리포트 작업 `jobId` |
| `FINISHED_WITHOUT_REPORT` | 해당 기간의 날짜 고정 시스템 `SALES_REPORT` 작업이 끝났고 일치하는 정기 리포트 저장 행이 없다. | 리포트 작업 `jobId` |
| `NOT_RUN` | 일치하는 정기 리포트와 날짜 고정 작업 기록이 없고 위 집계 실패 조건도 충족하지 않는다. | 없음 |

작업의 최신 순서는 ID 내림차순이다. 날짜 고정 작업은 종류와 `sales-report:scheduled:{기간 단위}:{시작일}` 키가 정확히 일치해야 한다.
과거 날짜 없는 플래너 작업의 실행 여부는 `NOT_RUN`으로 판단할 수 없다. 그 작업이 남긴 정확한 기간의 정기 리포트는 관측할 수 있다.
운영자 요청으로 만든 리포트와 공헌이익 작업 기록은 집계와 리포트 상태 판정에 포함하지 않는다.

원천 실패 판정은 최근 시스템 집계 기록에 한정한다. 성공 결과를 보유한 행과 위 원천 실패 코드를 보유한 대기·실행·실패 행을 ID 내림차순으로 최대 128개 읽는다.
실패일을 포함하는 더 최신 집계의 유효한 성공 결과가 있으면 해당 날짜의 이전 실패는 해소된 것으로 본다. 성공 결과의 시작일·종료일과 처리 일수가 일치해야 하며,
지원하는 1~62일 범위를 사용한다. 빈 집계 성공도 해당 날짜를 해소한다. 다른 날짜의 실행이나 새 작업 등록은 해당 실패를 해소하지 않는다.
같은 작업의 재시도가 성공하면 그 행의 실패 기록이 지워진다. 이미 덮어쓴 기록과 조회 상한 밖의 이력은 판정에 사용할 수 없다.
일별 요약 행이 없어도 매출이 없었거나 아직 집계되지 않았을 수 있다. 현재 원천 가용 여부는 별도로 확인한다.
관측은 하나의 읽기 전용 DB 스냅숏에서 수행하며 원천을 호출하거나 작업을 등록하지 않는다.
합성 PostgreSQL 복구 시험은 기존 날짜 지정 집계와 날짜 고정 리포트 트리거로 실패·재시도·저장·재사용을 검증한다.
어드민에서 관측 상태를 표시할 때는 위 상태의 의미와 각 ID의 대상을 따른다. FE 계약 검토자는 `seonghoho`다.

### 7-5. 알림

- **정기 생성(요청자 없음)만** 작업 성공 커밋 뒤 확정 결과가 가리키는 정기 리포트 행을 읽어 `REPORT_READY` 알림을 보낸다.
  auth 활성 대표 관리자(ADMIN · OWNER)마다 하나씩 남긴다. 수신자 조회 · 일괄 저장 · 커밋 뒤 푸시는 기존 알림 경로를 사용한다.
  제목 "주간 매출 리포트가 준비되었습니다 (2026-11-23 ~ 2026-11-29)", 링크 `/admin/reports/sales/{reportId}`, 심각도 INFO.
- 운영자가 요청한 리포트는 요청자에게 기존 작업 완료 알림(`/admin/jobs/{jobId}`)만 간다 — 중복으로 보내지 않는다.
- MANAGER 도 `REPORT_READ` 가 있지만 수신자 조회 API 가 대표 관리자만 돌려줘 알림을 받지 않는다(목록에서 본다). 역할별 수신자가 필요하면 auth internal API 를 넓힌다.
- 알림 실패는 리포트 작업을 실패시키지 않는다. 성공 커밋 직후 프로세스 종료나 알림 전달 실패를 복구하는 재전달 경로는 별도다.

### 7-6. 정기 생성

**권장 경로 — 날짜 고정 스케줄러** (`operations.sales-report.schedule`, `SalesReportScheduler`). 기본 OFF.
켜는 순서: 운영 DDL(`sales_report` · notification check) → 배포 → `operations.sales-report.enabled` → `operations.sales-report.schedule.enabled=true`(`SALES_REPORT_SCHEDULE_ENABLED`).

- 주기(`fixed-delay`, 기본 1m)마다 단위별로 기준 날짜를 정한다 — 매장 시간대 현재 시각이 단위 시각(`daily-at` 07:00 · `weekly-at` 07:30 · `monthly-at` 08:00) 이상이면 오늘, 아니면 어제.
  기준 날짜 자정으로 트리거(`SalesReportTriggerUseCase` 와 같은 요청 구성)를 불러 그 직전 완료 기간(어제 · 지난주 · 지난달)을 날짜 고정 payload와 `sales-report:scheduled:{단위}:{시작일}` 키로 등록한다.
  시각은 일별 요약 집계(06:00) 뒤에 둔다. 집계가 늦으면 그 날은 `missingDates` 로 드러난다.
- 기간이 payload 에 고정돼 대기 · 재시도로 실행이 밀려도 기간이 바뀌지 않는다. 같은 키는 끝난 작업까지 다시 등록하지 않는다(planner 락 안 `dedup_key` 확인).
- 서비스가 멈췄다 돌아오면 **가장 최근 완료 기간 하나만** 등록한다. 그 이전 누락분은 관측 API(`scheduled-observation`)로 확인하고 어드민 요청(§7-4)으로 만든다.
- 단위 시각 전에 처음 켜면 그 단위는 하나 앞 완료 기간(그제 · 지지난주 · 지지난달)을 먼저 등록하고, 시각이 지나면 최근 기간을 등록한다 — 대표 관리자가 준비 알림을 한 번 더 받을 수 있으니 단위 시각 뒤에 켠다.
- 실패로 끝난 기간은 같은 키가 남아 자동으로 다시 등록되지 않는다 — 관측 상태 `FINISHED_WITHOUT_REPORT` 를 보고 어드민 요청으로 만든다.
- 단위마다 독립이다. 한 단위의 예외 · 락 경합은 warn(같은 원인은 주기마다 한 번) 뒤 다음 주기에 다시 시도한다.
- `operations.sales-report.enabled=false` 이거나 `operations.jobs.planner.schedules` 에 `SALES_REPORT` 항목이 있으면 **기동하지 않는다** —
  두 경로는 중복 방지 키가 달라 같은 기간 리포트가 두 번 생긴다. 둘 중 하나만 쓴다.
- 검증: 합성 PostgreSQL 시험 `SalesReportSchedulerPostgresTest` 가 실제 빈 · planner 락으로 서울 월요일 · 1일의 단위 시각 전후 주기, 늦은 기동(최근 기간만 등록 · 누락일 `NOT_RUN`),
  성공 · 실패로 끝난 기간의 재등록 없음(`GENERATED` · `FINISHED_WITHOUT_REPORT`), 락 경합(`BUSY`) 뒤 다음 주기 등록을 확인한다.
  planner 락(ShedLock)은 리스 만료를 자체 시스템 시계로 판정하므로 주입 시계를 과거로 옮긴 시험에서는 경합이 재현되지 않는다 — 경합 시험만 실제 시각에서 돈다.

**대안 — 플래너 항목(실행 시점 기준 기간)**. `operations.jobs.planner.schedules`(기본 `[]`)에 아래 항목을 더한다. payload 에 날짜가 없어 실행 시점의 어제 · 지난주 · 지난달을 만든다 —
대기 · 재시도로 실행이 자정을 넘기면 기간이 밀리고, 관측 API 의 `NOT_RUN` 판정에도 쓰이지 않는다.

```yaml
- { type: SALES_REPORT, cadence: DAILY, time: "07:00", zone: Asia/Seoul, payload-json: '{"period":"DAILY"}' }
- { type: SALES_REPORT, cadence: WEEKLY, day-of-week: MONDAY, time: "07:30", zone: Asia/Seoul, payload-json: '{"period":"WEEKLY"}' }
- { type: SALES_REPORT, cadence: MONTHLY, day-of-month: 1, time: "08:00", zone: Asia/Seoul, payload-json: '{"period":"MONTHLY"}' }
```

- 같은 종류의 서로 다른 주기는 함께 둘 수 있다 — 플래너의 중복 판정은 (종류, 주기, 시간대, 시각, 요일, 일자)이고 payload 는 보지 않는다(`JobProperties.Planner`).
  슬롯 멱등 키도 `planner:{주기}:{시간대}:{로컬 시각}` 이라 1일 07:00 일간과 1일 08:00 월간이 겹치지 않는다. 같은 주기 · 시각에 payload 만 다른 두 항목은 기동 실패다.

### 7-7. 선택적 AI 요약 (#220)

`operations.sales-report.ai-summary-enabled`는 기본 `false`다. 호출에는 기존 `ai.enabled`와 사용량 계량·예산 준비가 필요하다. 리포트 요약 플래그가 OFF이면 새 요약 작업 등록과 실행을 건너뛴다. 공용 AI만 OFF인 경우 기존 비활성 클라이언트가 외부 전송을 차단하며 새 요약은 없다. 이미 저장된 요약은 계속 조회할 수 있다.

요청·정기 `SALES_REPORT`가 성공으로 커밋된 뒤에만 내부 `SALES_REPORT_AI_SUMMARY`를 등록한다. 확정 부모 작업 행은 기다리지 않고 잠근다. Spring 등록 트랜잭션 타임아웃은 5초이며 `sales-report-ai-summary:{부모 작업 ID}`의 종료 작업까지 조회한다. 같은 성공 이벤트가 동시에 처리되거나 다시 전달돼도 기존 자식 행이 남아 있는 동안 하나만 등록된다. 원래 리포트의 요청 키 규칙은 §7-4와 같다. 종료된 리포트 작업의 요청 키로 이후 새 보고서를 만들면 별개 부모 작업으로 처리한다.

요약 작업은 확정 부모 결과의 리포트 ID와 저장 리포트의 `jobId`를 양쪽에서 대조한다. 모델이 허용된 후보 ID를 중복 없이 3~5개 선택하면 서버가 KRW 원·USD 센트에서 정확한 국문 문장을 렌더링해 저장한다. 통화 섹션이 없으면 요약을 생략한다.

**후보**

| 후보 ID (`{통화}_…`) | 만드는 조건 |
|------|------|
| `ORDER_COUNT` · `GROSS_AMOUNT` · `REFUNDED_AMOUNT` · `NET_AMOUNT` | 통화 합계가 맞고 기록이 없는 날이 모두 매출 0으로 확인됐다. 합계가 모두 0인 통화는 기간의 모든 날짜가 매출 0으로 확인됐을 때만 만든다 |
| `NET_AMOUNT_CHANGE` | 통화가 하나이고, 직전 기간에 기록이 없는 날이 없거나 직전 기간 전체가 집계 완료로 확인됐으며, 저장 비교 섹션의 수치가 일치한다. 정의 v2는 일별 순매출이 매출 0으로 확인한 날만 빼고 이어져야 한다. 현재 기간에 결제수단 행만 있는 날이 있으면 만들지 않는다. 직전 기간은 주문 행의 유무만 저장하므로 결제수단 행만 있는 날도 집계가 끝났으면 주문 매출 0으로 본다 |
| `NET_AMOUNT_CHANGE_RATE` | 증감액이 확인되고 직전 순매출이 0보다 크며 저장 `netAmount.rate`가 증감액 ÷ 직전 순매출(소수 넷째 자리 HALF_UP)과 같다. 감소는 `-`, 변화 없음은 `0.00%`로 쓴다 |
| `TOP_PRODUCT` | 저장된 `topProducts`의 1위가 하나로 정해진다. `truncatedDates`가 있거나, 금액·수량이 0 이하이거나, 공동 1위이거나, 형식이 틀리거나, 정리한 이름이 비었거나, 문장이 160자를 넘으면 이 후보만 뺀다 |

- 상품 문장은 `저장 집계 기준 KRW 상품 주문 금액(환불 차감 전) 1위는 ‘상품명’(3개, 120,000원)입니다.` 꼴이다. 매출이 늘거나 준 원인으로 쓰지 않는다.
- 상품명은 제어·양방향 서식 문자와 빈칸으로 보이는 채움 문자(U+115F·U+1160·U+3164·U+FFA0·U+2800)를 없애고, `‘`·`’`를 `'`로 바꾸고, 연속 공백과 줄바꿈을 한 칸으로 줄인 뒤 40자(UTF-16)에서 자르고 `…`를 붙인다. 상세 조회가 저장 리포트에서 같은 문장을 다시 만들어 대조하므로 이 규칙을 바꾸면 이미 저장된 요약이 보이지 않을 수 있다.

**외부로 보내는 값** — 모델은 후보 ID와 근거 문장만 받는다. 상품 후보의 근거는 이름과 상품 ID가 없는 통화·수량·금액이고 나머지 후보는 저장할 문장과 같다. 포트 입력(`SalesReportSummaryCandidate`)에 서버 문장을 담을 칸이 없다. 고객·주문·상품 식별자, 상품명, 자유 문구는 보내지 않는다. 플래그를 켜면 통화별 주문 수·결제·환불·순매출·증감과 1위 상품의 이름 없는 수량·금액이 외부 AI 공급자로 전송되므로, 운영 활성화는 운영자 확인 절차를 거친다. 프롬프트는 `sales-report-summary` v2를 쓴다.

**매출 0인 날** — `missingDates`가 있으면 모든 날짜가 "집계가 끝난 매출 0"으로 확인돼야 요약한다. 하나라도 확인되지 않으면 AI를 부르지 않고 생략한다. 날짜 하나의 근거는 아래를 모두 만족하는 시스템 `SALES_DAILY_AGGREGATE` 성공 작업이다.

1. 결과의 시작일·종료일과 처리 일수가 맞고 1~62일이며 그 날짜를 포함한다(§7-4 관측과 같은 판정).
2. 성공한 시도가 매장 시간대에서 그 날짜의 다음 날 00:00 이후에 시작했다. 하루가 끝나기 전에 읽은 0은 근거가 아니다.
3. 부모 `SALES_REPORT` 작업이 시작하기 전에 끝났다. 뒤에 끝난 집계는 그 리포트의 빈 날을 설명하지 못한다.

- 리포트의 `generatedAt`은 일별 행을 읽기 직전의 시각이다. 부모 작업의 시작보다 이르면 앞선 시도가 읽은 스냅숏을 재사용한 것이라 근거를 찾지 않는다. 앞선 시도가 lease를 잃고 늦게 저장한 경우도 여기서 걸러진다.
- 직전 기간은 리포트가 개수만 저장하므로 `previousMissingDateCount`가 0보다 크면 직전 기간의 모든 날짜가 확인돼야 비교 후보를 만든다. 확인되지 않으면 비교 후보만 빠진다.
- 조건 3을 만족하는 성공 작업을 ID 내림차순으로 최대 128개 읽는다. 리포트와 같은 읽기 트랜잭션에서 읽고, 기록이 없는 날이 없으면 조회하지 않는다. 상한 밖의 이력은 근거로 쓰지 못한다.

**저장 결과** — 근거가 필요 없는 요약은 결과 v1(`version`·`parentJobId`·`reportId`·`lines`)이다. 매출 0을 확인했으면 결과 v2로 `zeroSalesDates`(현재 기간에서 확인한 날짜)와 `previousPeriodConfirmed`(직전 기간 확인 여부)를 더 저장한다. 상세 조회는 작업 이력을 다시 읽지 않고 이 근거로 문장을 대조하므로 집계 이력이 조회 상한 밖으로 밀려나도 같은 요약이 보인다. `zeroSalesDates`가 리포트의 `missingDates`와 정확히 같지 않거나 칸·형식이 다르면 요약을 보여주지 않는다. 이 버전은 리포트 정의 v1/v2와 별개다.

호출에는 operations의 기존 구조화 출력과 로컬 계량을 사용한다. 기본 공급자는 Claude이며 운영 환경의 기존 공급자 설정을 따른다. 요약 작업의 실행 시도는 1회이며 공통 SDK의 내부 재시도 설정은 적용된다. 시간 초과, 한도 초과, 호출 전 계량 실패, 거절, 유효하지 않은 모델 결과, 잠금 경합을 포함한 후속 작업 등록 실패는 기존 리포트와 알림의 성공과 독립적이다. 응답을 받은 뒤의 원장 정산 오류는 공통 계량의 기록·복구 경로에 따르며 요약 작업까지 전파되지 않는다. 부모 커밋 뒤 후속 작업 등록 전에 프로세스가 끊기면 요약이 생략될 수 있다. 자동 보정·백필은 없다. 실행 중 플래그 OFF·AI 실패·결과 거절로 요약을 못 만든 자식 작업도 결과 없는 `SUCCEEDED`로 끝나 같은 키의 재등록을 막으므로, 플래그를 다시 켜도 그 리포트의 요약은 다시 생성되지 않는다. 운영자는 작업 목록의 `SALES_REPORT_AI_SUMMARY` 상태와 서버 warn 로그로 확인한다. 작업 결과 파일 만료는 별개다. 자식 작업 행 자체를 별도로 삭제하면 중복 확인 근거와 저장 요약이 함께 사라진다. 부모 작업 행이 삭제되면 보고서와 요약의 연결을 검증할 수 없어 요약을 생략한다.

`GET /api/v1/admin/reports/sales/{reportId}`는 기존 `REPORT_READ`를 적용하며, 부모·자식 결과가 모두 요청 리포트와 일치하고 각 문구도 저장 집계에서 다시 검증된 요약에 한해 응답 봉투의 `data.aiSummary.lines`에 저장된 국문 평문을 반환한다. 요약은 리포트보다 늦게 도착할 수 있다. 상세 조회 시 모델 호출은 없으며 공용 작업 상세는 기존 상태 메타데이터를 제공한다. 리포트의 목록·저장 정의 v1/v2·금액·기간·CSV 계약은 그대로이며 어드민 리포트 상세 화면이 이 문장을 평문으로 표시한다(#221).
