# 일별 매출 요약 (#220)

operations-service `salesreport` 컨텍스트가 매장 시간대 하루 단위의 매출 요약을 쌓는다. 원천은 세 서비스의 operations 전용 internal 집계이고,
operations 는 그 결과를 날짜 단위로 저장만 한다 — 주문 · 결제 원장을 다시 계산하지 않는다. 어드민 리포트 조회 API 는 후속 PR 이다.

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
- 저장은 **날짜 단위 통째 교체**다. 같은 날짜를 몇 번 다시 집계해도 결과가 같다(멱등). 교체 도중의 반쯤 빈 날짜는 보이지 않는다(한 트랜잭션).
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
  - **이 창보다 늦게 확정된 환불 · 클레임은 과거 수치에 반영되지 않는다.** 필요하면 `{"date":"yyyy-MM-dd"}` payload 로 그 하루를 다시 집계한다(작업 등록 경로는 후속).
- **상품명은 집계 당시 주문 스냅숏 이름**이다(그 묶음에서 가장 최근 주문 항목의 주문 시점 이름). 현재 상품명이 아니다.
- **카테고리는 집계 시점의 현재 대표 카테고리**(product `category_id` 와 최상위 카테고리)다 — 주문 당시 카테고리가 아니다(결정 D5). 재집계하면 그때의 카테고리로 바뀐다.
  product 응답에 없는 상품(없는 아이디 · 경로를 풀지 못한 데이터 이상)은 **미분류**로, 카테고리 네 칸이 모두 null 이다.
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
- 재시도는 처음 날짜부터 다시 한다 — 교체라 이미 끝낸 날짜를 다시 써도 같다. 시도 횟수 · 백오프는 엔진 기본값(3회)이다.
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
