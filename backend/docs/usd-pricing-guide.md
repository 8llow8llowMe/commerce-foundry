# USD 고정 가격 정책과 후속 구현 계획 (#20 A)

## 1. 적용 범위와 현재 상태

이 문서는 관리자 수동 고정 KRW/USD 가격 정책의 정본이다. 환율 환산은 도입하지 않는다.
**A는 정책·명세 문서만 확정한다. B~E의 코드·DDL·설정·운영 적용은 별도 승인 대상이다.**
가격행을 사용하는 서비스 흐름, 명시 통화 조회, 통화 미지원 SKU의 nullable 가격은 아직 구현되지 않은 목표 계약이다.
(갱신: 가격행 저장·호환 writer·backfill 과 `PRICE_BOOK` reader 분기는 B1a~B7 에서 구현됐다. 기본 모드가 `LEGACY` 라 운영 응답은 바뀌지 않았고,
명시 통화 조회와 통화 미지원 SKU 의 nullable 가격은 여전히 목표 계약이다. 각 단계 범위는 아래 절이 정본이다.
B2 관리자 추가 통화 편집 API 는 기본 꺼짐 플래그 뒤에 구현됐다(§7-2 "B2 구현 범위"). 켜도 고객·internal 응답과 구매는 바뀌지 않는다.
예외: 추가 통화 행이 저장된 상품은 플래그와 무관하게 그 통화의 판매중 추가금 0 조건이 기존 SKU 판매 중지·옵션 은퇴를 400 `SKU_ADMIN_004` 로 막을 수 있다(§4-1).
C1 고객 상품 **상세**의 명시 통화 조회(`?currency=`)는 기본 꺼짐 설정 `store.selectable-currencies` 뒤에 구현됐다(§7 "C1 구현 범위"). local · dev 만 켠다.
C2a 고객 상품 **목록**의 명시 통화 조회(`GET /api/v1/products?currency=`)도 같은 설정 뒤에 구현됐다(§7 "C2 구현 범위 (C2a 목록)").
C2b는 전시 · 룩 카드의 명시 통화 조회를 같은 설정으로 제공한다. 이 단계의 대상은 고객 조회이며 통화 미지정 요청은 기존 응답을 사용한다.)
이 문서가 작성됐다고 신규 명시 통화 USD 표시·주문·결제가 활성화되거나 기존 API가 바뀌지 않는다.

| 구분 | 현재 구현 | 확정된 목표 정책 |
|---|---|---|
| 상품·SKU 가격 | 상품별 단일 통화, 기존 USD 상품도 가능 | 상품×통화 기본가·정가, SKU×통화 추가금 |
| internal SKU 조회 | 통화 없는 조회, 금액 필수인 기존 모델 | 별도 명시 통화 계약과 호환 adapter |
| 주문 통화 | 조회한 SKU에서 추론 | 명시 통화 선택과 기존 미지정 동작 병행 |
| 결제 | KRW만 허용 | E 검증·개방 승인 후 USD 지원 |
| 고객 통화 선택 | 상품 상세 · 목록 · 전시 · 룩 `?currency=`(C1 · C2a · C2b, 기본 꺼짐 · 조회 전용) | 언어와 독립적인 명시 통화 선택 |

기존 단일 통화 금액을 KRW라고 가정하지 않는다. 실제 DB의 통화 분포·가격값은 확인하지 않았다.
기존 기준통화, 통화 미지정 요청의 선택 의미·응답, v1 주문 지문은 영구 호환 대상이다.
이 문서의 논리적인 가격행 이름은 실제 테이블명이나 API 필드명을 확정하지 않는다.
정확한 테이블·인덱스·경로·필드·오류 코드는 B/C/D 구현 명세 승인 때 정한다.
A에서는 실행 SQL·DDL, 기능 플래그명, 운영 가격값, 운영 이행 창을 만들지 않는다.

### B1a 저장 기반의 구현 범위

B1a는 `product_price`·`sku_price` 엔티티와 가격 값/집합, passive 벌크 저장·조회 Port/Adapter를 추가한다.
기존 서비스의 가격 읽기·쓰기 caller에는 연결하지 않는다. 신규 테이블이 비어 있어도 기존 API는 기존 컬럼을 사용한다.
쓰기 adapter는 호출자 트랜잭션을 요구하지만 부모 상품 CAS 연결·구 writer 동기화·backfill·정본 전환은 후속 B1b/B1c 범위다.
따라서 저장 기반 추가가 기준통화 집합의 실제 DB 완전성이나 USD 판매 지원 완료를 보장하지 않는다.
`PriceBook`은 전체 legacy SKU 상태와 가격행을 명시 입력받아 불변식을 검증하며 재고를 필터하지 않는다.
추가 통화 지원 SKU 0개 상태의 허용 여부는 B2 합의 대상이라 B1a에서 새 거절 정책을 확정하지 않는다.
(B2 확정: 관리자 편집은 이 상태를 만들지 않고 `PRODUCT_PRICE_004` 로 거절한다. `PriceBook` 은 계속 허용한다 — §2-1.)
구 스키마 확장 테스트는 동결한 product/sku 두 테이블의 모든 컬럼값·구조 보존과 관련 네 매핑만 검증한다.
나머지 서비스 스키마 검증은 전체 생성 스냅숏과 모듈 검증으로 구분하며 실제 운영 이행 완료를 뜻하지 않는다.

### B1b A 미연결 가격 조율기의 구현 범위

B1b A에서 `LegacyPriceSnapshot`·`LegacyPriceWritePlan`·`LegacyPriceWriteProcessor`의 caller 없는 준비·쓰기 조율기를 추가한다.
기준통화 누락행 보완, 기존 가격 drift·추가 통화 불변식 검사와 기준통화 금액 변경 계획을 담당한다. 세 Processor 메서드는 호출자 트랜잭션을 요구한다.
B1b B는 기존 다섯 writer를 같은 트랜잭션의 부모 CAS/@Version 보호 아래 연결한다. 실제 변경 시 기준통화 누락행을 보완하고 추가 통화 불변식을 검사한다.
가격 동일값·기은퇴 no-op은 가격행을 조회하거나 보완하지 않는다. backfill·정본 전환·운영 검증은 미완료이며 신규 USD 구매는 활성화하지 않는다.

### B1c-A 미연결 원시 조회 기반

B1c는 A 조회 기반과 B 사전검증 실행기로 분리한다. A는 분류기·집계 보고서·이행 도구가 아니다.
`product`·`sku`·`product_price`·`sku_price` 각각에서 직접 시작하는 읽기 Port/QueryDSL adapter를 제공한다.
부모 존재·판매 상태·노출 여부로 필터하지 않아 고아·중복·STOP/은퇴·soft-delete 원시행도 누락하지 않는다.
다섯 legacy writer·기존 조회·Money·가격행 제약·스키마·인덱스·구매 gate는 변경하지 않는다.

| 입력/출력 | A 계약 |
|---|---|
| 상한 | 네 테이블 각각의 nullable `max(id)`. 빈 테이블과 ID 0을 구별한다 |
| 페이지 | lane, nullable upper/after, pageSize 1~500. ID 오름차순, 최대 pageSize행의 불변 목록 |
| 첫 페이지 | after=null이면 하한 조건 없음. 손상된 음수·0·Long.MIN_VALUE도 읽는다 |
| 종료 경계 | upper=null 또는 after>=upper는 빈 목록. `id<=upper`, 다음은 `id>lastId`이며 +1 연산 없음 |
| 원시행 | 소속·식별자·금액·통화 각 컬럼, nullable 정가 양쪽, SKU 판매 상태·상품 version을 내부 검사용으로 보존 |

통화·상태는 enum으로 hydrate하지 않고 문자열 scalar로 읽으며 Money/도메인 생성·0원 보완·통화 추정을 하지 않는다.
논리 중복·고아도 원시행 그대로 반환한다. 이를 발견사항으로 판정·집계하는 기능은 B이며 A가 검출 완료를 뜻하지 않는다.
원시행·상한·cursor는 공개 응답이나 운영 보고서가 아니며 식별자·가격·통화·원문을 로그에 출력하지 않는다. `toString`도 가린다.

상한 캡처는 별도 read-only REPEATABLE_READ TX에서 SELECT 4개, 유효한 페이지는 별도 TX에서 SELECT 최대1개다.
각 TX는 REQUIRES_NEW·timeout 5초, 질의 timeout hint 2000ms를 사용한다. 전체 호출·커넥션 대기까지 2초 상한은 아니다.
호출자 TX를 계속 사용하지 않으며 상한과 페이지들은 서로 다른 snapshot이다. 기존 행 수정/삭제·지연 삽입을 fence하지 않는다.
상한은 유한한 순회 경계일 뿐 한 시점 전체 snapshot·완전성·무오염 인증이 아니다. B의 일관성/실패/재실행 계약도 후속이다.
입력 오류는 값을 싣지 않는 고정 오류, 시작·질의·TX 종료 실패는 원문/cause 없는 읽기 실패로 구분한다. 자동 재시도하지 않는다.
정제한 반환 예외가 JDBC/Hibernate 자체 로그도 모두 가린다는 뜻은 아니며 실제 실패 관측·보안 검토로 확인한다.

검증은 합성 H2/실제 PostgreSQL의 PK 경계·손상 raw 값·고아/중복 보존·큰 상품의 bounded 조회와
네 테이블의 전체 값/시각/version 보존·DML 0건·질의 수를 포함한다. native SQL·DDL은 생산 코드에 추가하지 않는다.
A에는 생산 caller·UseCase·스케줄러·ADMIN API·운영 CLI가 없고, 운영 DB 조회·실제 backfill·정본 전환을 실행하지 않는다.
기준통화 누락/불일치·zero/partial 판정, 전체 분류·집계·실패/경합·재실행 실행기는 A 머지 후 B에서 구현한다.
A 완료는 B1c 사전검증 전체나 가격 이행·#20 전체 완료가 아니다.

### B1c-B 미연결 사전검증 실행기

`PriceMigrationPreflightUseCase`·Facade·Processor가 A의 읽기 Port로 네 원천을 끝까지 읽고 발견 코드별 건수와 판정을 만든다.
생산 caller·ADMIN API·스케줄러·운영 CLI가 없고 쓰기·backfill·정본 전환·운영 DB 실행을 하지 않는다. Facade에는 TX를 걸지 않는다.
UseCase·Facade는 미연결이라 역할 접미사(Admin·Scheduler 등)를 보류하고, 연결할 때 진입 종류에 맞게 바꾼다.
운영 주의: 인덱스는 서비스 힙을 같이 쓰며 상한 근처에서 대략 수백 MB가 될 수 있다. 호출자 트랜잭션 밖에서 실행한다.

- 흐름: 상한 1회 캡처 → PRODUCT·SKU·PRODUCT_PRICE·SKU_PRICE 순서로 after=null부터 lastId keyset 순회(기본 500행, 빈 페이지면 종료,
  상한 null이면 질의 없음) → 판정에 필요한 값만 담은 메모리 인덱스로 교차 판정. 루프 안 단건 조회는 없다.
- 네 lane 합계 스캔 행이 2,000,000을 넘으면 `SCAN_LIMIT_EXCEEDED`로, Port가 상한 null을 주거나 keyset 계약(증가 ID·상한·lane·크기)을
  어기면 `PORT_CONTRACT_VIOLATION`으로 중단한다. 둘 다 원문·cause가 없는 고정 사유이며 부분 결과를 반환하지 않는다. A의 읽기 실패는 그대로 전파하고 재시도하지 않는다.
- 결과는 lane별 스캔 건수, 모든 코드의 건수(0 포함), 판정이다. BLOCKING 코드가 1건 이상이면 BLOCKED, 없으면 READY다.
  식별자·금액·통화 원문은 결과·예외·로그·`toString`에 넣지 않는다.
- soft-delete·STOP·은퇴·비노출 행도 제외하지 않는다. 통화는 enum 이름과 정확히 같을 때만 인정하고 손상 값에서 예외로 죽지 않는다.
  판매중은 SKU 상태 문자열 `ON_SALE`만이다. 한 대상이 여러 코드에 집계될 수 있고 같은 코드에는 한 번만 집계한다.
- 기준통화는 legacy 상품 판매가 통화다. 누락·drift·zero·overflow 판정은 legacy 상품(·SKU) 값이 유효하고 통화가 같을 때만 한다.
  아니면 이미 legacy 차단 코드가 있다.
- 기준통화 SKU 가격행만 있고 상품 기준통화 행이 없으면 backfill 대상(`PRODUCT_PRICE_BASE_MISSING`)으로 보고 차단하지 않는다.
- 가격행은 부모 상품·SKU 인덱스에 통화 bitmask로만 기록한다. 부모가 없는 고아 가격행은 세기만 하므로 고아끼리의 중복은 따로 세지 않는다.

| 코드 | 등급 | 집계 단위·조건 |
|---|---|---|
| `LEGACY_ID_INVALID` | BLOCKING | 상품·SKU: 행 id ≤ 0 또는 SKU의 상품 id ≤ 0 (가격행의 id ≤ 0 부모 참조는 고아로 센다) |
| `LEGACY_PRODUCT_PRICE_INVALID` | BLOCKING | 상품: 판매가 금액/통화 null·미지원 통화·음수, 정가 한쪽만 null, 정가 통화≠판매가 통화, 정가<=판매가 |
| `LEGACY_SKU_PRICE_INVALID` | BLOCKING | SKU: 추가금 null·미지원 통화·음수 |
| `LEGACY_SKU_STATUS_INVALID` | BLOCKING | SKU: 판매 상태 null 또는 판매 상태 enum 이름이 아님(zero 판정 오염) |
| `LEGACY_SKU_ORPHAN` | BLOCKING | SKU: 상품 없음 |
| `LEGACY_SKU_CURRENCY_MISMATCH` | BLOCKING | SKU: 인식된 SKU 통화≠상품 판매가 통화 |
| `LEGACY_ZERO_SKU_MISSING` | BLOCKING | 상품: 기준통화 ON_SALE SKU가 있는데 추가금 0 SKU 없음(STOP 전용 상품 제외) |
| `PRODUCT_PRICE_ORPHAN` / `_DUPLICATE` / `_INVALID` | BLOCKING | 가격행: 상품 없음 / (productId, currency) 두 번째 이후 행 / 상품 값 규칙 위반 |
| `PRODUCT_PRICE_BASE_MISSING` | BACKFILL | 상품: 기준통화 가격행 없음 |
| `PRODUCT_PRICE_BASE_DRIFT` | BLOCKING | 가격행: 기준통화 판매가·정가가 legacy와 다름 |
| `SKU_PRICE_ORPHAN` / `_DUPLICATE` / `_INVALID` | BLOCKING | 가격행: SKU 없음 / (skuId, currency) 두 번째 이후 행 / 추가금 null·미지원 통화·음수 |
| `SKU_PRICE_BASE_MISSING` | BACKFILL | SKU: 기준통화 추가금행 없음 |
| `SKU_PRICE_BASE_DRIFT` | BLOCKING | 가격행: 기준통화 추가금이 legacy와 다름 |
| `SKU_PRICE_EXTRA_DORMANT` | BLOCKING | 가격행: 같은 상품·통화 상품 가격행 없이 남은 추가 통화 SKU 가격(§2 휴면 가격 금지) |
| `EXTRA_CURRENCY_ZERO_SKU_MISSING` | BLOCKING | 상품×추가 통화: 그 통화 지원 ON_SALE SKU가 있는데 추가금 0 SKU 없음 |
| `SKU_SALE_PRICE_OVERFLOW` | BLOCKING | 판매가+추가금이 long 범위 초과. 기준통화는 legacy SKU, 추가 통화는 sku_price 행(같은 통화 product_price 판매가 기준) |

한계: 상한과 각 페이지는 서로 다른 snapshot이다. 동시 편집 중에는 일시적 고아·drift·누락이 관측될 수 있고 상한 이후 삽입은 보지 않는다.
결과는 "그 실행에서 관측한 것"이며 READY도 이행 시점의 무결성 인증이 아니다. backfill·version fence·정본 전환·운영 실행·API는 후속 범위다.
검증은 분류 테스트(KRW·USD 기준, 손상 값·상태·ID, overflow, 페이지 경계), 포트 스텁 순회·중단·전파 테스트,
H2/PostgreSQL 혼합 데이터 전체 실행(DML 0건)이다.

### B1c-C 기준통화 가격행 backfill (PR-2a)

빠진 기준통화 `product_price`·`sku_price` 행을 legacy 값과 실제 currency 그대로 채운다. 정본은 아직 legacy 컬럼이고(§4 1~2단계),
정본 전환(PR-2b)은 이 backfill 이 운영에서 끝나 사전 점검이 READY · BACKFILL 0 이 된 뒤에 한다. 스키마 · 인덱스 변경은 없다.

- 진입: product `adapter/in/bootstrap/PriceBackfillRunner`(ApplicationRunner). 설정 `price-backfill.mode`(환경 변수 `PRICE_BACKFILL_MODE`)는
  `OFF`(기본) · `DRY_RUN` · `APPLY` 다. **운영 APPLY 는 사용자 승인 사항**이며, 끝나면 OFF 로 되돌려 재기동마다 다시 돌지 않게 한다.
  실패해도 기동은 멈추지 않고 예외 종류만 로그에 남긴다. 결과 로그는 건수 · 판정만이며 식별자 · 금액 · 통화 원문은 남기지 않는다.
- 흐름: B1c-B 사전 점검 → BLOCKED 면 DML 없이 끝 → READY 면 상품 lane 을 keyset(500)으로 끝까지 돌며 상품마다 새 TX(REQUIRES_NEW)
  → APPLY 면 사전 점검을 다시 돌려 결과에 붙인다. Facade 에는 TX 를 걸지 않는다.
- 상품 TX: 상품(삭제 · 숨김 포함)과 전체 SKU(판매중지 · 은퇴 포함)를 다시 읽고 B1b `LegacyPriceWriteProcessor.prepare` 에
  같은 스냅숏을 before · after 로 넘긴다. 기존 행은 바꾸지 않고 빠진 기준통화 행만 INSERT 계획에 담긴다. drift · 통화 불일치 · 휴면 행은
  그 자리에서 거절되고 롤백한다(보정 · 통화 추정 · 0원 보정 없음).
- version fence: APPLY 는 INSERT 전에 `version = ?` 조건으로 버전만 +1 한다(수정 시각은 그대로, 삭제 상품 포함).
  writer 는 가격 계획 전에 부모 CAS 로 행을 잡으므로, writer 가 잡고 있으면 fence 가 잠금을 기다렸다가 버전 불일치로 실패한다.
  backfill 이 먼저 커밋했으면 이전 버전을 들고 있던 writer 가 PRODUCT_010(409)으로 끝난다.
  두 경로 모두 가격행 unique(`uk_product_price_product_id_sale_price_currency` · `uk_sku_price_sku_id_additional_price_currency`) 위반이
  먼저 나더라도 `PriceBookRepositoryAdapter.insertAll` 이 PRODUCT_010 으로 바꾼다(500 이 아니다).
- 상품 결과: COMPLETE(이미 완비) · FILLED(APPLY 로 넣음) · WOULD_FILL(DRY_RUN) · CONFLICT(동시 변경, 롤백) · INVALID(불변식 위반, 롤백) · NOT_FOUND.
  상품 한 건의 CONFLICT · INVALID 는 세고 다음 상품으로 간다. 자동 재시도는 없다. 그 밖의 예외(DB 장애 등)와 읽기 Port 계약 위반은 실행을 멈춘다.
- 재실행 · 중단 재개: 빠진 행만 계획되므로 다시 돌리면 이어서 처리하고, 다 채운 뒤 다시 돌리면 COMPLETE 만 나온다(DML 0).
  상한 이후 새로 생긴 상품은 보지 않는다 — 새 상품은 등록 writer 가 같은 TX 에서 가격행을 만든다.

운영 실행 창 안내: 실행 중에 열려 있던 어드민 상품 편집 화면은 backfill 이 올린 버전 때문에 저장할 때 한 번 409 가 날 수 있다(새로 고친 뒤 다시 저장).
여러 인스턴스가 함께 APPLY 로 떠도 fence 와 unique 때문에 같은 행이 두 번 들어가지 않지만, 한 인스턴스만 켜는 것을 원칙으로 한다.
compose 에는 아직 `PRICE_BACKFILL_MODE` 보간이 없다 — 운영 실행 때 product 컨테이너 환경에 넣는 인프라 변경을 같이 승인받는다(`deploy-guide.md` 표에 그때 추가).
순서는 DRY_RUN(계획 건수 · BLOCKED 여부 확인) → 사용자 승인 → APPLY → 결과 로그의 after=READY · 두 BASE_MISSING 0 확인 → OFF 복귀다.
검증은 상품 순회 · 분류 · 중단 단위 테스트, runner 모드 테스트, H2/PostgreSQL 에서 KRW · USD · 정가 · 판매중지 · 삭제 · 추가 통화 혼합 fixture 로
DRY_RUN DML 0, APPLY 값 · ID · 버전 · 수정 시각, 재실행 멱등, BLOCKED 무변경, 이전 버전 어드민 저장 409, PostgreSQL 에서 unique → 409 와
writer 잠금 대기 → CONFLICT 다.

### PR-2b-B1 미연결 가격 원천 snapshot

`PriceSourceSnapshotRepositoryPort.readByProductIds`는 최대 50개 상품의 legacy 상품·전체 SKU와 상품·SKU 통화 가격행을
하나의 읽기 snapshot으로 반환한다. 입력은 한 번 복사한 뒤 중복을 제거하고 ID 오름차순으로 정규화한다.
null 목록·null 원소·0 이하 ID·서로 다른 상품 51개 이상은 TX 전에 `INVALID_INPUT`으로 거절한다.
빈 입력은 불변 빈 결과이며 TX·SQL이 모두 0회다. 숨김·soft-delete·판매중지 상품과 STOP·은퇴 옵션 소속 SKU도 포함한다.

제한 파생 조회는 상품(ID순, 51행) → 전체 SKU(상품/ID순, 2001행) → 상품 가격행(상품/통화/ID순) →
SKU 가격행(SKU/통화/ID순) 순서다. 가격행의 SQL 상한은 실제 부모 수 × `CurrencyCode` 개수 + 1행이다.
상품 하나라도 누락되면 `PRODUCT_MISSING`, SKU 2000개 또는 가격행 상한을 초과하면 `ROW_LIMIT_EXCEEDED`로 전체 실패한다.
판정 순서는 상품 누락 → SKU 초과 → 상품 가격 초과 → SKU 가격 초과이며 실패 뒤 조회는 생략한다.
정상 호출은 최대 4 SELECT, SKU가 없으면 마지막 조회를 생략하여 최대 3 SELECT다. count 질의·N+1·신규 인덱스·DDL은 없다.
상한은 행 수 제한이며 상품 본문을 포함한 엄밀한 힙 바이트 제한이나 가격행 완전성·중복 검증은 아니다.

Adapter의 단일 `TransactionTemplate`은 `REQUIRES_NEW`·`REPEATABLE_READ`·read-only·TX timeout 5초를 사용하고,
각 조회에는 2000ms query timeout hint를 둔다. 첫 SELECT 시점의 snapshot이며 이후 커밋은 다음 호출에서 보인다.
호출자 TX는 정지·복원하고 미커밋 변경을 읽거나 호출자 Entity를 flush·clear·detach하지 않는다.
반환 시점 최신성이나 다음 쓰기의 정합성 인증이 아니므로 writer CAS 이후 검증·저장 직후 응답 구성에 사용하지 않는다.
후속 연결에서는 두 snapshot과 추가 connection 사용을 다시 설계한다. hint는 pool 대기나 전체 호출 2초 deadline 보장이 아니다.

결과는 결정적 순서의 불변 도메인 목록이며 Entity·Q·HTTP DTO를 노출하지 않고 `toString`을 가린다.
기존 mapper와 개별 Money·행 검증을 사용하되 가격행 누락·drift를 보완하거나 투영하지 않는다.
PriceBook의 cross-row zero·휴면·합산 overflow·drift 인증은 후속 B2다. 손상 enum·금액을 원시 문자열로 보존하는 B1c와 달리
매핑 불가 상태는 `READ_FAILED`다. 내부 예외는 고정 reason만 보유하고 원문·ID·금액·SQL·cause·suppressed를 담지 않는다.
callback 내부와 TX 실행 외부에서 정제하며 어댑터가 직접 판정한 누락·상한 사유만 보존한다.
저장소가 같은 예외 타입을 던져도 `READ_FAILED`로 취급하고 시작·commit·rollback 실패도 원인 없이 정제한다.
callback 오류는 정제한 뒤 rollback 경계로 전달하되 하부 JDBC·서버 로그 전체가 정제된다고 주장하지 않는다.

생산 caller·Facade/Processor 연결·캐시·쓰기·보완·재시도·reader/writer 전환은 추가하지 않는다.
`LEGACY` 기본과 `PRICE_BOOK` 기동 차단을 유지한다. B1 완료는 기준통화 resolver(B2)·전체 읽기 전환·#20 완료가 아니다.

## 2. 가격 모델과 불변식

가격은 product-service의 기존 상품 컨텍스트가 소유한다. 별도 가격 서비스를 만들지 않는다.
상품·옵션·SKU 식별자, 재고, 선점, 장바구니를 통화별로 복제하지 않는다.
논리 키 `(productId, currency)`, `(skuId, currency)`는 각각 유일해야 한다.
기존 원시 ID와 Port/Adapter 경계를 유지하고 JPA 연관관계를 도입하지 않는다.
가격 조회는 벌크로 처리하며 루프 안 단건 조회로 N+1을 만들지 않는다.

| 논리 단위 | 저장할 값 | 관계 |
|---|---|---|
| 상품×통화 | 기본 판매가, 선택 정가 | 해당 통화 SKU 가격의 부모 |
| SKU×통화 | 추가금 | 같은 상품·같은 통화 기본가에 가산 |

- SKU 판매가 = 같은 통화 상품 기본 판매가 + SKU 추가금이다.
- 금액은 `long` 최소 화폐 단위다. KRW는 소수 0자리, USD는 2자리(센트)다.
- 기존 `CurrencyCode`, `Money`, PG adapter의 `BigDecimal` 주단위 변환을 재사용한다.
- `double`·`float`를 쓰거나 서비스마다 센트 변환을 중복 구현하지 않는다.
- 추가금은 0 이상이다. 정가가 있으면 기본 판매가와 통화가 같고 기본 판매가보다 커야 한다.
- 통화별 가격 지원 `ON_SALE` SKU가 있으면 그 집합에 추가금 0인 SKU가 하나 이상 있어야 한다.
- 모두 판매 중지 상태이면 이 zero 조건은 적용하지 않는다.
- 이 집합은 재고 품절 SKU도 포함한다. 재고 변화만으로 기본가 불변식을 바꾸지 않는다.
- 부분 SKU 지원은 추가 통화에서만 허용한다. 추가 통화를 지원해도 모든 SKU에 그 통화 가격을 강제하지 않는다.
- 추가 통화 미입력 SKU 가격은 null이며 해당 통화 구매 선택이 불가능하다. 실제 금액 0과 구분한다.
- 상품 기본 가격 없이 SKU 추가금만 남는 휴면 가격은 허용하지 않는다.

통화 지원 여부, 판매 상태, 재고 품절은 서로 다른 판정이다.
USD 가격 미입력 SKU를 품절로 취급하거나 0원으로 표시하지 않는다.
0원 판매 허용 여부와 PG 최소 결제 금액은 별도 구매 검증이며, null을 0으로 바꿀 이유가 되지 않는다.

### 2-1. 기준통화와 삭제

기준통화는 기존 계약대로 불변이다. 기준통화 가격행은 삭제하지 않는다.
기존 USD 기준 상품에도 같은 규칙을 적용하며 KRW로 강제 전환하지 않는다.
판매 중지·은퇴를 포함해 legacy 경로에 노출되는 모든 SKU에는 상품과 같은 기준통화 추가금행이 필수다.
기준통화 SKU 추가금행은 삭제하거나 요청에서 누락해 없앨 수 없다. 기존 금액 필수 응답을 영구 보존한다.
신규 SKU 생성도 같은 DB 트랜잭션·부모 CAS 안에서 기준통화 추가금행을 반드시 만든다.
추가 통화만 삭제할 수 있고, 그 상품의 해당 통화 SKU 가격 집합까지 같은 트랜잭션에서 삭제한다.
상품 가격만 삭제해 자식 SKU 금액이 남거나 SKU만 별도로 복구되는 상태를 만들지 않는다.
B2 확정: 추가 통화 삭제는 편집 본문의 `"<통화>": null` 이고, 기준통화를 편집·삭제하려 하면 400 `PRODUCT_PRICE_002` 다.
요청 형식은 §7-2 "B2 구현 범위"와 [api-design-guide.md](api-design-guide.md) "상품 추가 통화 가격" 절이 정본이다.
추가 통화 상품 가격행은 있지만 그 통화 지원 SKU가 전혀 없는 상태는 B2 편집으로 만들지 않는다.
편집 결과가 그 상태면 400 `PRODUCT_PRICE_004` 로 거절하고, 통화를 통째로 끄려면 `"<통화>": null` 을 보낸다.
판매 상태 변경·옵션 은퇴·SKU 추가는 SKU·가격행을 지우지 않으므로 이 상태를 만들 수 없다.
다만 `PriceBook` 자체는 이 상태를 허용한다. SQL·시험 fixture 로는 생길 수 있으니 C reader 는 이 상태에서 500 으로 실패하지 않아야 한다 —
C1 상세는 이 상태를 404 `PRODUCT_001`("그 통화로 팔지 않음")로 처리하고, C2a 목록은 같은 상품을 그 통화 목록에서 뺀다(§7 "C1 구현 범위", "C2 구현 범위").
"지원 SKU 는 있지만 전부 판매 중지"는 기존 writer 가 정상적으로 만드는 상태다. C 는 이를 미지원이 아니라 판매 종료로 다룬다(품절도 실제 상태 그대로).
은퇴 SKU 만 지원하는 상태도 생길 수 있다(옵션 은퇴는 가격행을 지우지 않는다). 은퇴 SKU 는 고객에게 보이지 않으므로 C1 상세는 지원 SKU 0개와 같이 404 로 다루고 C2a 목록도 뺀다.

### 2-2. 원자 편집과 경쟁

상품 가격과 해당 통화 SKU 추가금 집합은 같은 DB 트랜잭션·부모 상품 version CAS로 저장한다.
요청에 실린 SKU 가 실제 상품 소속인지 검증한다(아니면 `PRODUCT_PRICE_003`).
요청에서 빠진 통화·SKU 는 누락 오류가 아니라 보존이다(키 없음 = 보존). SKU 는 JSON 객체 키라 중복을 표현할 수 없다.
자식 저장·삭제, 불변식, CAS 중 하나라도 실패하면 전체 가격 편집을 롤백한다.
중간 상태의 기본가나 zero SKU만 먼저 외부에 보이게 저장하지 않는다.

판매 상태 변경, 옵션 은퇴, 새 SKU 추가가 통화별 가격 지원 `ON_SALE` 집합을 바꾸면
변경 후 모든 통화의 zero SKU 불변식을 같은 경쟁 제어 아래 다시 검증한다.
기존 가격·SKU 편집 요청에 추가 통화 필드가 없다는 이유로 추가 통화 가격을 지우지 않는다.
기존 API의 no-op과 버전 증가 의미는 현재 계약을 유지하면서 별도 호환 테스트로 고정한다.
ADMIN 인가와 감사 원칙을 유지하고 가격 원문을 감사 로그에 추가하지 않는다.

## 3. 언어·통화 선택과 고객 계약

`Accept-Language`는 문구를 고른다. 명시 통화는 가격을 고른다.
`en`이 USD를 자동 선택하지 않으며 `ko+USD`, `en+KRW` 조합도 가능하다.
영문 스토어 기본 USD가 필요하면 FE/BFF가 명시 통화를 전달하는 계약으로 구현한다.
통화 미지정 요청은 현재의 선택 의미와 응답을 보존한다. 이를 KRW 기본값으로 재정의하지 않는다.
명시 통화 없음과 명시 KRW가 동일하다는 가정을 캐시나 주문 지문에 넣지 않는다.

| 명시 통화 요청 | 목표 동작 |
|---|---|
| 지원하지 않는 통화 값 | 400, 다른 통화나 환산으로 대체하지 않음 |
| enum은 지원하지만 상품 가격 미등록 | 목록에서 제외, 해당 통화 상품 상세는 404 |
| 추가 통화 상품 가격 등록, 일부 SKU 미등록 | 상세에서 기존 SKU ID·옵션 조합 유지, 미지원 상태와 가격 null |
| 가격 등록 SKU의 재고 품절 | 가격 유지, 품절 상태로 구분 |

목록 통화 필터는 DB 페이지 조회 전에 적용한다. 메모리에서 페이지 결과를 뒤늦게 거르지 않는다.
가격 정렬과 표시 기본가·할인율도 선택 통화의 가격을 사용한다.
상품 목록, 상세, 전시 카드, Look 카드가 같은 통화 지원 판정을 사용해야 한다.
가격 미등록 SKU의 옵션 조합을 삭제하거나 KRW 가격·0으로 대체하지 않는다.
`NOT_SOLD_IN_CURRENCY`는 오류 코드가 아니다. C1 상세는 이 의미를 SKU 의 `soldInCurrency=false` 와 null 가격으로 표현한다(명시 통화 요청에만 있는 필드).
C1 확정 — 지원하지 않는 통화 값은 400 `PRODUCT_009`, 그 통화 상품 가격행이 없거나 그 통화로 파는 보이는 SKU 가 없는 상품의 상세는 404 `PRODUCT_001` 이다
(§7 "C1 구현 범위"). 상품 단위 "그 통화로 팔지 않음"은 404 이고, 상단 `saleStatus` 를 판매 종료로 바꿔 표현하지 않는다.
C2a 목록은 같은 판정을 SQL 한 문장의 WHERE 로 옮겨 offset 전에 거른다 — 목록에 있다 ⇔ 같은 통화 상세가 404 가 아니다(§7 "C2 구현 범위", 대조 시험이 두 구현을 묶는다).

장바구니는 미지원 줄을 보존하고 합계에서 제외하며, 통화 변경 후 선택 불가 사유를 보여준다.
줄을 자동 삭제하거나 통화마다 장바구니를 따로 만들지 않는다.
정확한 줄 상태·nullable 필드·합계 계약은 C/D와 FE 검토에서 확정한다.

고객 상품·전시·Look·BFF/CDN 캐시는 언어와 명시 통화 차이를 구별해야 한다.
명시 통화 누락 요청도 별도 의미로 보존하며, 쿼리 누락으로 다른 통화 결과가 섞이지 않게 검증한다.
헤더를 쓰는 최종 계약이면 해당 헤더의 캐시 키와 `Vary`도 검증한다.

### 3-1. internal 호환 경계

현재 통화 없는 internal SKU 조회와 금액 필수 모델을 그대로 nullable로 바꾸지 않는다.
새 명시 통화 계약·모델과 기존 호출자를 위한 호환 adapter를 따로 설계한다.
새 계약의 bulk 조회도 루프 안 단건 호출 없이 처리하며 기존 인증·허용 호출자를 유지한다.
기존 `CatalogSku` 금액 필수 경로에 통화 미지원 null 응답을 밀어 넣지 않는다.
새 필드와 오류 코드는 구현 명세에서 확정하고 구·신 호출자의 혼합 배포를 검증한다.

C1 결정: internal 의 명시 통화 계약 · 호환 adapter · 혼합 배포 검증은 C 가 아니라 **D**(order cart · 주문서와 함께)로 옮긴다.
C 는 internal SKU 조회를 바꾸지 않는다 — 추가 통화 행이 있어도 통화 없는 기존 응답(기준통화 금액 필수)이 그대로임을 통합 시험으로 고정했다.

## 4. 저장 이행과 정본 전환

다음 순서가 유일한 이행 원칙이다. 서로 독립된 두 정본이나 비동기 dual write는 허용하지 않는다.
실제 운영 DB 분포·중단 가능 시간·배포 창은 미확인이고, 실행 계획은 B1에서 별도 승인한다.

1. 초기에는 기존 가격 컬럼이 정본이다. 모든 가격 writer와 판매 가능 SKU 집합 변경을 식별한다.
   호환 writer는 기존 컬럼과 신규 가격행을 같은 DB 트랜잭션·부모 CAS 안에서 동기화한다.
   이 전환기에는 기존 필드가 읽기 정본이며 신규 가격행을 독립적인 읽기 정본으로 취급하지 않는다.
2. 기존 행의 실제 currency를 그대로 사용해 backfill한다. KRW 가정이나 환율 환산은 하지 않는다.
   스냅숏 뒤 발생한 편집을 구값으로 덮지 않도록 version fence·재시도·중단 재개를 설계한다.
3. 모든 writer의 호환 배포와 구·신 대조가 완료된 후 가격행을 단일 정본으로 전환한다.
   일부 writer가 기존 컬럼만 쓰는 상태에서 정본을 먼저 전환하지 않는다.
   전환 완료 후 읽기·쓰기 정본은 가격행 하나이며 기존 필드는 호환 투영이다.
4. 전환 뒤에도 legacy 기준통화 포인터를 보존하고 가격행에서 기존 응답으로 투영하는 기능을 영구 지원한다.
   통화 미지정 호출의 의미, 기존 USD 상품, v1 주문 지문을 유지한다.

가격 0, 정가 null, 기존 KRW·USD 데이터를 손실 없이 보존해야 한다.
사전 점검에서 구데이터의 상품/SKU 통화 불일치·참조 누락이 발견되면 이행을 차단한다.
임의로 통화를 추정하거나 0원으로 보정하지 않고 데이터 원인과 복구 방식을 별도 확인한다.
재실행 가능함은 최신 편집까지 덮어써도 된다는 뜻이 아니다.
정본 전환 전후 경합·행 누락·불변식 위반을 대조하고 미해결 차이가 있으면 전환을 멈춘다.

### PR-2b-A 미연결 투영·대조 기반

현재 생산 정본은 legacy 컬럼이다. A는 `BaseCurrencyPriceProjection`과 별도 `LegacyPriceDrift.requireMatch`를 제공한다.
투영은 기존 상품의 기준통화 포인터·전체 SKU 상태와 실제 가격행을 받아 `PriceBook`으로 전체 통화 불변식을 검증한 뒤
가격행의 기준통화 판매가·정가·SKU 추가금을 선택한다. 상품 ID·version·비가격 필드, SKU ID·순서·상태·옵션·배송 필드를 보존한다.
추가 통화 partial·zero 및 STOP SKU도 검증하며, 누락·소속·중복·통화·overflow 오류는 원문·cause 없는 고정 내부 오류다.
drift가 있어도 투영 자체는 실제 가격행을 선택하며, 별도 대조 호출이 legacy 판매가·nullable 정가·전체 SKU 추가금의 차이를 거절한다.
어느 동작도 값을 보완·저장하지 않는다. 신규 DB 조회·Port·SQL·reader 연결·가격 writer 전환은 포함하지 않는다.

`price-source.mode`(`PRICE_SOURCE_MODE`)는 미설정·null·빈값이면 `LEGACY` 다. A 시점에는 `PRICE_BOOK` 을 바인딩 단계에서
거절했고, B3 부터는 아래 기동 검증 빈이 거절한다. 잘못된 enum 은 여전히 바인딩 단계에서 거절한다. 어느 쪽이든 ApplicationRunner/backfill 이 시작되지 않는다.
`MissingBase.REJECT`는 순수 계획의 가드로, 기존 상품·SKU 기준통화 누락을 거절하면서 신규 상품·신규 SKU의 INSERT는 허용한다.

### PR-2b-B3 writer 모드 분기

- `LegacyPriceWriteProcessor.prepare`(다섯 writer 공통 진입)는 `price-source.mode` 로 `MissingBase` 를 고른다 — `LEGACY` → `REPAIR`(기존 동작 그대로),
  `PRICE_BOOK` → `REJECT`(빠진 기준통화 행을 보완하지 않고 고정 내부 오류 · 전체 롤백). writer 호출부는 바뀌지 않는다.
- 전환 전 backfill 은 새 `prepareBackfill`(모드와 상관없이 `REPAIR`)을 쓴다. 신규 상품 `prepareNew` 는 빠진 행이 없으므로 그대로다.
- `PriceSourceProperties` 는 `PRICE_BOOK` 을 값으로 받는다(모드 분기를 시험할 수 있게). B3 당시에는 `global.config.PriceSourceModeGuard` 가
  컨텍스트 초기화 중에 `PRICE_BOOK` 기동을 모두 거절했으므로 B3 머지만으로 운영 동작은 바뀌지 않았다.
  B7(#1592)에서 이 가드를 `PRICE_BOOK` 과 backfill `DRY_RUN` · `APPLY` 의 동시 기동 거절로 바꿨다. 현재 상태는 아래 "PR-2b-B7 전환 전 점검" 이 정본이다.
- 시험: 모드별 조율기 단위 시험(PRICE_BOOK REJECT · ID 미할당, LEGACY REPAIR, PRICE_BOOK 에서도 backfill REPAIR)과 기존 LEGACY writer 통합 시험.
  REJECT 예외의 롤백은 같은 `IllegalStateException` 계열인 drift 경로 통합 시험이 보장한다.

### PR-2b-B4 상세 reader 연결

- 고객 상품 상세(`ProductDetailProcessor.getDetail`)는 `PRICE_BOOK` 이면 SKU 를 읽은 뒤 `readByProductIdsInCurrentTransaction([상품 ID])` →
  `PriceSourceSnapshotResolver.resolve` 투영의 기준통화 판매가·정가와 SKU 추가금으로 판매 요약·SKU 가격을 계산한다. 비가격 필드·SKU 상태는 이미 읽은 값이다.
- D3: snapshot 은 **호출자 TX 에 참여**한다(REQUIRES_NEW 아님). `ProductWebFacade.getProduct` 만 `readOnly` · `REPEATABLE_READ` 로 메서드 단위 지정하고,
  상품·SKU·가격행·재고를 커넥션 하나·한 시점으로 읽는다(Hikari 풀 크기 불변). 참여 메서드는 `PROPAGATION_MANDATORY` 이고, 호출자 TX 가 없거나
  read-only·REPEATABLE_READ 이상이 아니면 SQL 없이 `CALLER_TRANSACTION_REQUIRED` 로 거절한다. 입력 정규화·상한·조회 순서·예외 정제는 B1 과 같다.
- D7: 가격행 누락·drift·snapshot 실패·상세 SKU 가 투영에 없음은 메시지 고정·cause 없는 `IllegalStateException` → 전역 처리기의 500 `COMMON_000` 이다.
  응답·예외·로그에 원문·ID·금액을 남기지 않고, 운영자용으로 사유 enum 이름만 담은 warn 한 줄을 남긴다.
- `LEGACY`(기본)는 snapshot 포트를 부르지 않는다 — 추가 SELECT 0, 응답 동일. 다만 TX 시작 시 격리 수준을 REPEATABLE_READ 로 바꾸고 끝에 되돌리는
  JDBC 왕복은 LEGACY 에도 있다. B7(#1592) 뒤로 `PRICE_BOOK` 은 backfill `OFF` 에서 기동할 수 있지만 기본값은 `LEGACY` 이고, 운영 전환은 "PR-2b-B7 전환 전 점검" 과 별도 승인을 따른다.
- 시험: 상세 Processor 모드별 단위 시험(투영 값 반영·네 실패 사유 정제·LEGACY 무호출), 어댑터 단위 시험(호출자 TX 조건·MANDATORY),
  H2/PostgreSQL 통합 시험(호출자 TX 없음 거절, 첫 읽기 뒤 다른 TX 커밋에도 처음 시점 값·가짜 drift 없음·커넥션 1개,
  실제 `ProductWebUseCase` 프록시로 부른 PRICE_BOOK 상세의 투영 가격 응답·가격행 누락의 정제된 실패 — Facade TX 속성이 참여 조건을 만족하는지 지킨다).

### PR-2b-B4b internal 주문 금액 reader 연결

- 서비스 간 SKU 조회(`SkuInternalProcessor.getSkus`, R4 — order-service 주문 금액의 원천)는 `PRICE_BOOK` 이면 상품을 읽은 뒤 응답 대상 상품(숨김·삭제 포함)을
  아이디 오름차순 20개 묶음으로 `readByProductIdsInCurrentTransaction` → `PriceSourceSnapshotResolver.resolveEach` 한다. 요청 SKU 상한 100 이라 묶음은 최대 5개이고
  묶음마다 최대 4 SELECT 가 더해진다(N+1 없음). `SkuInternalFacade.getSkus` 의 기존 readOnly·REPEATABLE_READ TX 에 참여하므로 묶음 사이도 한 시점이다.
  판매가는 `ProductPricing.skuSalePrice(투영 상품 판매가, 투영 SKU 추가금)`, 추가금은 투영 SKU 값이다. 재고·옵션·입력 항목은 남은 SKU 로만 읽는다.
- D5: internal 가격이 정본(가격행)과 어긋나면 주문을 거절한다. D8: 가격행 drift·누락 등 상품별 해석 실패와 응답 SKU 가 투영에 없는 상품은 **그 상품의 SKU 를 응답에서 뺀다**.
  internal 계약·order-service 코드는 바뀌지 않고, order 의 기존 "없는 SKU" 경로가 주문서·주문 생성을 409 `ORDER_003` 으로 거절한다(기록·선점 전).
  500 으로 거절하지 않는 이유는 order-service 가 product 5xx 를 서킷 실패로 세기 때문이다 — 상품 하나가 서킷을 열면 전체 장바구니·주문이 막힌다.
  묶음 구조 오류(다른 상품 소속 행·행 아이디 중복 등)는 상품을 가를 수 없어 그 묶음의 상품을 모두 뺀다. 장바구니에서는 그 줄이 없는 SKU(`STOP_SELLING`, 이름·가격 없음)로 보이고
  담기는 `CART_002` 404 다.
- `resolveEach` 는 묶음 구조 오류만 전체 예외로 두고 상품별 사유(`INVALID_LEGACY`·`INVALID_PRICE_BOOK`·`LEGACY_DRIFT`)를 결과로 돌려준다.
  `resolve`(상세)는 그 결과의 요청 순서상 첫 실패로 전체를 거절해 기존 의미 그대로다.
- 운영자 알림: 원시 아이디·금액 없이 그 요청에서 뺀 상품 수와 사유별 건수만 담은 WARN 한 줄, 그리고 카운터 `commerce.product.price-source.internal-sku.excluded`
  (태그 `reason` 하나 — 해석 사유 enum 이름 또는 `SKU_NOT_IN_PROJECTION`). 지표는 application 의 `PriceSourceMetricsPort` 와
  `adapter/out/observation/PriceSourceMetricsAdapter`(Micrometer, 레지스트리가 없거나 실패하면 무시) 로 둔다.
  WARN·카운터는 **요청마다** 남는다 — 같은 상품이 장바구니 조회마다 다시 세어지므로 카운터 값은 고유 상품 수가 아니라 요청 × 상품 건수다(rate-limit 없음).
- snapshot **읽기 자체**의 실패(`PriceSourceSnapshotReadException` — DB 오류·`ROW_LIMIT_EXCEEDED`·`CALLER_TRANSACTION_REQUIRED` 등)는 인프라 장애라
  상품을 빼지 않고 메시지 고정·cause 없는 `IllegalStateException` → 500 `COMMON_000` 이다. 묶음을 포트 상한(`PriceSourceSnapshotRepositoryPort.MAX_PRODUCTS` 50)보다 작은
  20개로 잡는 이유는 상품당 SKU 상한 100(등록 PRODUCT_095·추가 SKU_ADMIN_010 `SkuAddProcessor.MAX_SKUS`) × 20 = 2000 으로 SKU 행 상한(`MAX_SKU_ROWS`)을 넘지 않게 해,
  정상 데이터에서 `ROW_LIMIT_EXCEEDED` 500 이 서킷 실패로 세어지지 않게 하려는 것이다. 이 관계는 `SkuInternalSnapshotChunkLimitTest` 가 고정한다.
- 한계: snapshot 은 요청하지 않은 형제 SKU 와 모든 통화의 가격행까지 도메인으로 매핑하므로, 그중 한 행이 도메인 불변식을 어겨 매핑이 실패하면 그 상품만 빠지지 않고
  읽기 실패(`READ_FAILED`) 500 이 된다(서킷 실패로 셈). 해석 단계의 상품별 실패만 D8 제외 대상이다.
- `LEGACY`(기본)는 snapshot·지표 포트를 부르지 않고 응답이 같다. B7(#1592) 뒤의 `PRICE_BOOK` 기동 조건은 B4 와 같다.
- 시험: Processor 모드별 단위 시험(투영 가격·drift/가격행 누락/투영 밖 SKU/묶음 구조 오류의 제외와 순서 유지·사유별 지표·정제 로그·읽기 실패 500·51개 상품 20개 묶음·LEGACY 무호출),
  Resolver `resolveEach` 시험, 지표 어댑터 시험, H2/PostgreSQL 통합 시험(실제 `SkuInternalUseCase` 프록시로 drift 상품만 빠짐·카운터 1),
  order `OrderWebFacadeTest`(product 응답에서 빠진 SKU → `ORDER_003`, 기록·선점 없음, 서킷 실패 0).
  묶음 상한 고정 시험(`SkuInternalSnapshotChunkLimitTest`)과 뺀 상품이 옵션 값·입력 항목 조회 인자에서도 빠지는 시험,
  order `ProductSkuClientAdapterTest`(주문 줄 상한 `OrderQuoteCommand.MAX_LINES` 50 ≤ 호출당 상한 `ProductSkuClient.MAX_IDS_PER_CALL` 100 — 주문 한 건의 SKU 조회는 한 번·한 시점)도 둔다.

### PR-2b-B5 · B6 목록류 호환 투영 · 대조

- **D9 (사용자 결정)** — **통화를 고르지 않은** 목록류는 `PRICE_BOOK` 에서도 legacy 컬럼을 **호환 투영**으로 계속 읽는다. 대상: 고객 상품 목록(`ProductListProcessor.search`),
  전시 섹션(`DisplaySectionProcessor`)·룩(`LookWebProcessor`) — 셋 다 `ProductListProcessor.summarize`/`summarizeVisible` 을 공유한다 — 와 어드민 상품 목록(`ProductAdminQueryProcessor`).
  writer 는 legacy 컬럼과 기준통화 가격행을 같은 TX·부모 CAS 로 동기화하므로(§4 1단계, B3) legacy 컬럼은 가격행의 호환 투영이다(§4 "전환 완료 후 기존 필드는 호환 투영").
  고객이 통화를 고른 목록 · 전시 · 룩(C2a · C2b `?currency=`)은 D9 의 대상이 아니다 — 기준통화가 아닌 통화는 그 통화 가격행(`product_price` · `sku_price`)을 SQL 로 직접 읽는다.
  다만 snapshot 을 읽지 않고 PriceBook 검증도 하지 않는다(§7 "C2 구현 범위") — 표시 전용이라 어긋난 행은 목록에 그대로 보이고 같은 상품 상세는 500 일 수 있다(404 는 아니다).
- **D1** — 목록 정렬 `PRICE_ASC`/`PRICE_DESC` 는 legacy `salePriceAmount` 를 유지한다. 인덱스·DDL 변경 없음. 비기준통화(USD 등) 정렬은 범위 밖이다.
  통화를 안 보낸 목록은 앞으로도 이 정렬 그대로다. 명시 통화 목록의 선택 통화 정렬은 C2a 가 명시 요청에만 새 질의로 더했다 — 그 통화 기본가, 동률 최신순(§7 "C2 구현 범위").
- **D10** — 어드민 상품 상세(`ProductAdminDetailProcessor`)는 legacy 원값을 유지한다. 데이터가 어긋나도 운영자가 상품을 열어 고칠 수 있어야 하고, 불일치는 전환 전 점검이 드러낸다.
- 정본(가격행)을 snapshot 으로 읽고 PriceBook 으로 **검증하는** 곳은 금액이 **확정되는** 곳뿐이다: 고객 상세(B4)·internal 주문 금액(B4b, 불일치면 주문 거절).
  명시 통화 목록(C2a)은 가격행을 직접 읽지만 검증 없이 보여 주기만 한다 — 금액을 확정하지 않는다.
- 전체 snapshot 을 목록에 붙이지 않은 이유: 고객 목록 페이지 상한이 100 이라 20개 묶음 × 5 = 페이지당 SELECT 최대 20개가 늘고 SKU 전체 행을 최대 1만 행까지 읽는다(지금은 상품 투영 1 + SKU 집계 1).
  고객 목록·전시·룩 Facade 를 REPEATABLE_READ 로 올려야 하고(고객 목록 Facade 는 C2a 에서 4 질의를 한 시점으로 묶으려고 올렸다 — snapshot 은 여전히 붙이지 않는다),
  불일치 상품을 빼면 offset 페이지에서 항목이 당겨지거나 건너뛰어진다.
- 대조 시험(`LegacyPriceWritersIntegrationTest`, H2 + PostgreSQL 하위 클래스): 다섯 writer 각각 직후, 그리고 추가 통화(USD) 행·정가(할인율)·판매중지 SKU·숨김 상품이 섞인 경우에
  legacy 를 읽는 고객 카드(`summarizeVisible` — 판매가·정가·할인율·옵션 추가금 여부·판매 상태)와 어드민 목록 값(판매가·정가·재고 상태·SKU 수)이,
  같은 상품의 가격행 투영(REQUIRES_NEW snapshot → `PriceSourceSnapshotResolver`)에 운영 규칙 `ProductSaleSummary.ofSkus` 를 적용한 값과 같은지 본다. 규칙을 시험에서 다시 계산하지 않는다.
- 한계: 대조 시험은 **writer 경로**가 둘을 갈라놓지 않음을 고정할 뿐이다. 운영 데이터에 이미 있는 과거 drift·누락은 아래 B7 전환 전 점검이 잡는다.

### PR-2b-B7 전환 전 점검 (정본 체크리스트)

B7 가드 변경과 운영 `PRICE_SOURCE_MODE=PRICE_BOOK` 전환은 서로 다른 승인이다. B7 은 #1592 로 develop 에 머지됐고, 운영 전환은 아직 하지 않았다.
운영 전환 전에 아래를 모두 확인한다.

1. B3 · B4 · B4b · B5/B6 와 B7(#1592 — `PRICE_BOOK` 전체 기동 거절을 `PRICE_BOOK` 과 backfill `mode != OFF` 동시 기동 거절로 교체)이 develop 에 머지됐고 CI 와 실제 PostgreSQL 에서 통과했다.
   운영에 배포한 바이너리가 이 변경을 포함하는지는 전환 작업에서 따로 확인한다.
2. B1c-B 사전 점검 결과가 **READY** 다 — BLOCKING 0, 특히 `PRODUCT_PRICE_BASE_DRIFT` · `SKU_PRICE_BASE_DRIFT` 0(legacy↔가격행 drift 0).
3. 기준통화 가격행 누락 0 — `PRODUCT_PRICE_BASE_MISSING` · `SKU_PRICE_BASE_MISSING` 0(backfill APPLY 뒤 after=READY 확인, B1c-C).
4. 사용자 승인. backfill APPLY 와 운영 모드 전환은 각각 승인받는다.
5. 롤백은 §4-1 을 따른다 — 전환 뒤 `LEGACY` 단순 원복이나 legacy 투영을 원천으로 한 자동 backfill 복구는 하지 않는다.

B7 뒤의 `PriceSourceModeGuard` 는 `PRICE_BOOK` 과 backfill `DRY_RUN` · `APPLY` 의 조합만 컨텍스트 초기화에서 거절한다(`PRICE_BOOK/OFF` 는 기동한다).
기본 설정은 `LEGACY/OFF` 이며 전환 전에는 `LEGACY` 에서 기존 backfill 모드를 사용할 수 있다.
B7 이전 바이너리는 backfill 이 `OFF` 여도 `PRICE_BOOK` 기동을 거절했다.

원장 준비는 전환 작업에서 기존 사전 점검 결과의 판정과 drift · 누락 네 건수를 함께 대조한다. `READY` 는 BLOCKING 0 만 뜻하므로
`READY` 여도 기준통화 상품행 또는 SKU 행이 하나라도 빠지면 점검을 마칠 수 없다. 판매중지 SKU 의 기준통화 행도 포함된다.
합성 PostgreSQL 의 JPA 통합 시험은 완비 · 상품행 누락 · 판매중지 SKU 행 누락 · SKU drift 에서 사전 점검, backfill `DRY_RUN`, 상세 · internal 조회를
대조한다. `PRICE_BOOK` 은 시험에서 reader 분기만 선택한다.
별도 합성 PostgreSQL 백필 통합 시험은 한 상품 커밋 뒤 다음 상품의 가격 INSERT를 flush한 시점에 실패를 주입한다.
실패한 상품의 가격 INSERT와 부모 버전은 롤백되고, 사전 점검은 `READY`와 남은 누락을 함께 보고한다.
다음 `APPLY`가 남은 누락만 채운 뒤 사후 점검에서 drift · 누락 네 건수가 모두 0이며, 기존 기준통화 · 추가 통화 가격행의
ID · 금액 · 통화 · 시각이 보존되는지 확인한다.
완비 상태의 후속 `APPLY`는 모두 `COMPLETE`이며 가격행과 부모 버전을 보존한다.
사전 점검은 페이지별 관측 결과다. 기동 중 DB 스캔이나 전환 가능 판정을 추가하는 기준으로 사용하지 않는다.

B 후속은 모든 고객·internal·admin reader, 목록 정렬·페이지/count·SKU 집계·display/look과 다섯 가격 writer,
전체 Product 저장 경로를 같은 단일 정본으로 연결하는 작업이다. 동시 읽기 일관성·양방향 writer 경합·실패 rollback·혼합 배포와
원복 검증을 마친 뒤 운영 전환을 별도로 승인한다. A 완료는 PR-2b·B1·#20 전체 완료나 USD 구매 개방을 뜻하지 않는다.

### 4-1. 롤백 순서

1. 신규 기능을 OFF로 유지하거나 끄고 신규 유입을 중단한다.
2. 새 통화 가격행과 기존 가격·버전 정보를 보존한다. 신규 가격을 삭제해 구모델에 맞추지 않는다.
3. 신규 가격과 부모 CAS를 이해하는 호환 writer로만 복귀한다.
4. 정본·투영·writer 대조 후 재개 여부를 결정한다. 신규 가격을 모르는 구 binary로 복귀하지 않는다.

B2 관리자 편집 플래그(`additional-currency-pricing.admin-edit-enabled`)를 끄면 GET·PATCH 모두 409 `PRODUCT_PRICE_001` 이고 추가 통화 행은 남는다.
추가 통화 행의 zero 조건은 **플래그와 무관하게** 기존 writer 에 걸린다. 그 통화의 판매중 지원 SKU 중 추가금 0 인 SKU 를 `PUT /skus` 로 판매 중지하거나
옵션 은퇴로 멈추면 그 상품만 400 `SKU_ADMIN_004` 다. 같은 요청도 추가 통화가 없는 상품은 200 이다(통합 시험 고정).
규칙은 유지한다. 운영자는 먼저 B2 PATCH 로 그 통화 가격을 고치거나(다른 판매중 SKU 의 추가금을 0 으로) `"<통화>": null` 로 통화를 지운 뒤 다시 보낸다.
그래서 **추가 통화 행이 있는 상품이 하나라도 있으면 플래그를 켜 둔다** — 끄면 B2 PATCH 도 409 라 위 거절을 풀 길이 없다.
행을 SQL 로 지우지 않는다. 꺼야 한다면 먼저 플래그를 켠 채로 추가 통화를 `"<통화>": null` 로 지운 뒤 끈다.

가격행 정본으로 전환한 뒤 `LEGACY` 설정으로 단순 원복하거나 legacy 호환 투영을 원천으로 자동 backfill 복구하지 않는다.
가격행·부모 버전을 보존하고 별도 승인된 복구·대조 절차를 거친다. 현재 legacy backfill은 전환 전 전용이다.

실행용 DDL과 적용·복구 순서는 B1의 별도 산출물이다. A에는 SQL을 포함하지 않는다.
이행을 실제 PostgreSQL에서 검증하기 전에는 운영 적용 가능 또는 무중단 완료라고 보고하지 않는다.

## 5. 주문 계산·멱등성과 구매 gate

preview와 create는 동일한 서버 가격 선택·계산 규칙을 사용한다.
`expectedTotalAmount`는 계산 결과 대조값이며 통화나 가격표를 선택하는 입력이 아니다.
과거 주문·배송·결제·환불은 저장된 스냅숏과 원승인 통화·금액을 사용한다.
현재 상품 가격이나 환율로 과거 거래를 재계산하지 않는다.

### 5-1. 주문 지문

- 통화 미지정 legacy 요청은 기존 v1 canonical 입력 바이트와 결과를 영구 보존한다.
- 미지정 v1에 기본 KRW나 새 버전 문구를 추가하지 않는다.
- 명시 통화 요청만 새 버전 canonical 입력에 통화를 포함한다.
- 저장 지문은 기존과 같은 64자리 hex SHA-256이다. 저장값에 `v2:` 접두사를 붙이지 않는다.
- 같은 멱등 키에서 명시 통화를 바꾸면 다른 본문 충돌로 거절한다.
- 완료 요청 재생은 원격 가격·배송 조회와 신규 구매 gate보다 먼저 저장 결과를 반환한다.

legacy 혼합 통화 장바구니에서 `Money.plus`가 500을 일으킬 가능성은 기존 잠재 결함이다.
500을 영구 호환 계약으로 보존하지 않으며 D에서 명시적인 오류 정책과 테스트를 정의한다.

### 5-2. USD 신규 구매 차단과 개방

order-service의 `POST /api/v1/orders`는 항목·수량·혼합 통화 검증 뒤 SKU 판매가에서 추론한 유효 통화가 USD이면 409 `ORDER_065`로 거절한다.
배송비 견적, 기대 총액 비교, 요청 기록 생성·lease 인수 갱신, 재고 선점, 주문 저장과 장바구니 회차 중단보다 앞선다.
주문서 미리보기는 기존 가격·배송 정책을 적용한다. `expectedTotalAmount.currency`는 견적 대조에만 사용한다.

완료 요청은 원격 조회 전에 200으로 재생한다. USD를 거절하기 직전 같은 회원·키·v1 지문으로 기록을 읽기 전용으로 다시 확인한다.
그 사이 완료됐으면 200, 지문 충돌이면 `ORDER_019`, 활성 lease면 `ORDER_018`, 기록이 없거나 만료됐으면 `ORDER_065`를 반환한다.
USD 차단은 기존 요청 기록과 재고 선점을 보존한다.

신규 USD 구매는 별도 설정 스위치 없이 차단한다. 명시 통화 계약 도입 시에도 최종 유효 USD를 같은 경계에서 차단해야 한다.
신규 USD checkout의 노출·활성화는 D/E 검증과 별도 개방 승인 뒤에 진행한다.

## 6. 배송·PG와 보호할 복구 계약

배송비 정책과 주문 통화가 다르면 기존대로 거절한다. 환산 또는 무료 배송으로 대체하지 않는다.
USD 상품 등록이 국내 KRW 배송 정책으로 checkout할 수 있다는 뜻은 아니다.
실제 USD 배송 정책, 배송 국가, 무게·HS 정보와 운영 이행 창은 확인하지 않았다.

토스 공식 해외결제 가이드는 PayPal USD, 추가 계약, 통화별 MID 구성과 상품·배송 정보 연동을 안내한다.
이는 실제 고객사의 추가 계약·MID·키가 준비됐다는 증거가 아니다.
[토스 해외결제 가이드](https://docs.tosspayments.com/guides/v2/learn/foreign-payment)

USD 승인·취소·조회에는 원승인 통화와 정확한 소수 변환을 적용해야 한다.
취소 요청 `currency`, 원승인 `totalAmount`, 취소 가능 잔액 `balanceAmount`를 구분한다.
부분 취소 뒤 잔액을 원승인 gross 금액으로 덮지 않는다.
[토스 코어 API](https://docs.tosspayments.com/reference)

#308 C3의 후속 소비·복구는 별도 범위이며 기존 gate를 유지한다.
[최초 결제 반영 결과 조회 계약](order-payment-result-guide.md)을 함께 따른다.
엄격한 order-result 7필드, 문자열 ID, 정수 amount/currency의 Money 계약을 보존한다.
`REJECTED_PAYMENT_NOT_DONE`의 `stockReservationId`는 null이며, 원 `approvedAt`과 최초 reason, inbox 멱등성을 유지한다.
결과 조회 성공은 회신 ACK 반영·주문 동기화·PG 취소 완료가 아니다.
USD 가격 정책만으로 회신·취소·복구 gate를 변경하거나 켜지 않는다.

## 7. A~E 단계와 승인 경계

| 단계 | 산출물·완료 기준 | 개방 상태 |
|---|---|---|
| A 정책·명세 | 이 문서와 기존 문서 링크, 현재/목표 구분, 단계별 계획 | 문서만 승인, 구현 없음 |
| B1 저장·이행 | 가격행, 모든 구 writer 호환, 정본 전환·복구 검증 | 신규 명시 통화 USD 미개방 |
| B2 관리자 편집 | 통화별 원자 편집·삭제, 부분 SKU·zero·인가·감사 | 신규 명시 통화 USD 미개방 |
| C 고객 | 명시 통화, 목록·상세·카드·정렬·캐시 (C1 상세 · C2a 목록 · C2b 전시 및 룩 완료. 기본 꺼짐, local · dev 만 켬, 조회 전용) | gate 실증 전 신규 명시 USD 구매 노출 불가(C3 FE 가 담기 · 구매 차단) |
| D cart·order·internal | 합계·지문·스냅숏·신규 gate·완료 재생, internal 명시 통화 계약·호환 adapter | E 개방 승인 전 USD 구매 OFF |
| E 결제·배송·FE | USD PG 전 경로·배송·#308 C3·FE 계약과 운영 준비 검증 | 별도 개방 승인 필요 |

B1/B2만 끝나도 통화 판매 지원이나 #20 전체 완료가 아니다.
후속 소스·DDL은 각 구현 명세와 범위를 승인받은 뒤 작업한다.
PR은 30파일·1,000줄 이내를 목표로 하며 초과 예상 시 완결 가능한 단위로 분할한다.

### 7-1. B1 저장·구 writer 호환·이행 상세 계획

예상 영향은 `product-service` 가격 도메인·영속성·기존 등록/가격/SKU/옵션 writer와 그 테스트다.
공용 `Money`/`CurrencyCode`는 재사용하며 공용 모듈 변경은 필요성이 확인될 때 별도 범위로 잡는다.
order/payment/delivery 코드나 운영 플래그를 B1에 끌어오지 않는다.

1. 실제 writer 목록과 부모 버전 경쟁 경계를 조사하고 이행 단계별 읽기·쓰기 정본을 명세한다.
2. 논리 가격행의 제약·인덱스와 기존 컬럼 투영을 설계한다. 실제 스키마·DDL은 별도 승인한다.
3. 기존 모든 writer를 같은 DB 트랜잭션·CAS로 동기화하고 기존 요청/응답을 보존한다.
4. 실제 currency 그대로 backfill하고 version fence·재시도·중단 재개·대조 절차를 구현한다.
5. 모든 writer 호환과 대조 완료 후에만 가격행 정본 전환을 검증한다. 운영 전환 조건의 정본은 §4 "PR-2b-B7 전환 전 점검" 이다.

완료 기준은 신규 KRW뿐 아니라 기존 단일 USD 상품의 금액·기준통화·응답이 보존되는 것이다.
판매 중지·은퇴 SKU의 기준통화 추가금행과 신규 SKU 생성의 같은 TX/CAS 보장을 검증한다.
기준통화 자식행 누락·삭제 거절, 구데이터 통화 불일치·참조 누락 사전 차단도 필수다.
가격 0·정가 null, 재실행·경합·중단·롤백, 자식 쓰기 실패의 전체 롤백을 포함한다.
판매 상태·은퇴·SKU 추가도 모든 통화 불변식을 우회하지 않아야 한다.
v1 미지정 주문 지문 fixture를 원본 canonical 바이트와 64자리 결과로 고정해 가격 이행의 호환 근거로 남긴다.

검증은 단위 불변식, 실제 PostgreSQL 질의·제약·CAS, 구 스키마에서 업그레이드하는 통합 시나리오 순서다.
구 KRW/USD 혼합 fixture와 동시 편집을 사용하고 H2나 새 스키마 생성만으로 이행을 검증했다고 하지 않는다.
바뀐 서비스의 `cleanTest`·`check --no-build-cache`를 실행하고 공용 변경 시 전 모듈 컴파일도 한다.
롤백 리허설은 신규 기능 OFF → 신규 가격 보존 → 호환 writer 복귀 → 정본/투영 대조 순서다.
실제 DB 대조와 복구 증거가 없으면 B1을 운영 적용 완료로 표시하지 않는다.

### 7-2. B2 관리자 통화별 편집 상세 계획

예상 영향은 `product-service` ADMIN Controller·DTO·UseCase·Facade·Processor·Presenter·Port·Adapter다.
기존 가격/SKU/옵션 변경 경로와 인가·감사·API 문서·FE 편집 화면 계약도 검토 범위다.
고객·어드민·internal DTO를 공유하지 않고 식별자 문자열 변환은 Presenter에서 한다.

1. 상품 기본가·정가와 해당 통화 SKU 집합을 함께 보내는 원자 편집·삭제 계약을 명세한다.
2. 추가 통화의 부분 SKU 지원과 미입력/실제 0, 기준통화 삭제 금지, 추가 통화 원자 삭제를 구현한다.
3. membership·부모 CAS·zero SKU를 검증하고 판매 상태/은퇴/새 SKU 경합을 함께 다룬다.
4. 기존 FE payload에서 빠진 추가 통화를 보존하고 기존 no-op/버전 의미를 회귀 검증한다.
5. ADMIN 권한·감사와 한국어 Swagger, 오류 코드, FE 호환 판단을 문서화한다.

완료 기준은 유효 편집만 전체 저장되고 충돌·membership 오류·불변식 위반은 전체 롤백되는 것이다.
기준 USD 상품도 삭제 금지 규칙이 같고 추가 통화 삭제 후 자식 가격이 남지 않아야 한다.
판매 중지·은퇴를 포함한 모든 legacy SKU 기준통화 추가금행의 삭제·누락 거절을 검증한다.
신규 SKU 생성 시 기준통화 자식행을 같은 TX/CAS로 저장하고 기존 금액 필수 응답이 유지돼야 한다.
재고 품절 zero SKU를 포함하는 집합 검증과 추가금 0 SKU를 없애는 상태 경쟁 테스트가 필요하다.
인가 스모크·컨텍스트 로딩·실제 PostgreSQL CAS·기존 FE payload 회귀를 실행한다.
API 계약은 `seonghoho` FE 리뷰와 계층·DB·보안·결제/주문·최종 검토를 받는다.
롤백은 편집 기능 OFF → 신규 가격 보존 → B1 호환 writer 유지 → 구 응답 투영 대조 순서다.
통화를 모르는 구 binary로 관리자 편집만 되돌려 신규 가격을 지우는 복귀는 금지한다.

#### 어드민 USD 편집의 선행 계약 검증

현재 `GET /api/v1/admin/products/{productId}`의 `CATALOG_READ`는 기준통화 상품·SKU 가격과 상품 버전을 읽는다.
`PUT .../pricing`과 `PUT .../skus`는 `CATALOG_MANAGE`로 보호하며, 기준 USD 상품의 USD 가격도 기존 경로로 편집한다.
현재 역할표에서 ADMIN·OWNER는 읽기와 쓰기, MANAGER·STAFF는 읽기 권한이 있다. 인증되지 않은 요청과 CUSTOMER는 어드민 조회·쓰기에 접근할 수 없다.
KRW 기준 상품에 추가 USD 가격행이 있어도 기존 응답은 계속 KRW다. 기존 편집 요청의 통화를 USD로 바꾸면 가격 규칙 위반으로 거절된다.

추가 USD 편집을 연결할 때 필요한 입력은 상품 ID, 읽은 상품 버전, 명시 통화, 최소 화폐 단위의 기본 판매가·선택 정가,
SKU ID별 해당 통화 추가금이다. 편집 후 읽기에는 같은 상품 버전과 기준통화, 통화별 저장 가격 및 SKU별 금액의 등록 여부가 필요하다.
SKU 소속과 중복은 현재 상품의 전체 SKU에 대해 검사하고, 상품과 SKU 가격행은 부모 버전 CAS를 먼저 잡은 같은 트랜잭션에 저장한다.
기준통화와 기준통화 행은 보존한다. 추가금 0인 저장행과 가격 미등록 SKU는 구분하며, 읽기는 상품 버전과 가격행을 일관된 스냅숏으로 얻어야 한다.

독립 시험은 기존 어드민 HTTP 인가·조회·기준통화 편집, 추가 USD 행의 테스트 전용 저장과 커밋 후 조회,
갱신 전 버전으로 보낸 기존 편집의 거절, 가격행 쓰기 실패 시 버전·금액 롤백을 다룬다.
추가 USD 행 쓰기는 기존 저장 포트를 합성 트랜잭션으로 조합하는 시험으로 검증한다.

B2 에서 확정한 결정은 다음과 같다. 위 시험의 SKU 추가금 0은 기존 가격 집합 불변식이다.

| 갈림길 | 확정 |
|---|---|
| 요청·응답 형식 | `GET`·`PATCH /api/v1/admin/products/{productId}/currency-prices`, 통화·SKU 를 키로 둔 병합 본문(아래 "B2 구현 범위") |
| 권한 | GET `CATALOG_READ`(STAFF 이상), PATCH `CATALOG_MANAGE`(ADMIN·OWNER), 감사 `PRODUCT_CURRENCY_PRICES_UPDATE` |
| 미지정과 null | 키 없음 = 보존, 명시 null = 삭제(통화 null 은 그 통화 전체, SKU null 은 그 SKU 행), 0 = 실제 0 |
| 삭제 오류 | 기준통화 편집·삭제 `PRODUCT_PRICE_002`, 지원 SKU 0개가 되는 편집 `PRODUCT_PRICE_004` |
| 지원 SKU 0개 | 편집으로 만들지 않는다(§2-1). `PriceBook` 은 허용한다 |
| 기본가 0 | 등록 허용(기준통화와 같은 범위). 0원 판매 허용은 D·E 의 구매 검증이다 |
| 기준통화 행이 빠진 이행 전 상품 | `LEGACY` 는 같은 TX 에서 기준통화 행을 보완(REPAIR)한 뒤 편집, `PRICE_BOOK` 은 다섯 writer 와 같이 거절(500, 전체 롤백) |

#### B2 구현 범위

- **경로**: `GET`·`PATCH /api/v1/admin/products/{productId}/currency-prices`. 계약 정본은 [api-design-guide.md](api-design-guide.md) "상품 추가 통화 가격" 절이다.
- **플래그**: `additional-currency-pricing.admin-edit-enabled`(환경 변수 `ADDITIONAL_CURRENCY_PRICING_ADMIN_EDIT_ENABLED`), 기본 false 다.
  `local` 프로파일만 켠다(`dev` 는 끔). 꺼지면 GET·PATCH 모두 409 `PRODUCT_PRICE_001` 이다. 컨트롤러는 항상 매핑돼 인가 스모크가 본다.
  `price-source.mode`(`LEGACY`·`PRICE_BOOK`)와 따로 켠다. legacy 컬럼은 기준통화만 담으므로 추가 통화 행이 drift 를 만들지는 않지만,
  추가 통화 행의 불변식 위반은 `PRICE_BOOK` reader 에서 그 상품의 `INVALID_PRICE_BOOK` 사유가 된다. B2 는 편집 결과를 최종 `PriceBook` 으로 검증해 그런 행을 만들지 않는다
  (`PRICE_BOOK` 모드에서 기준행이 있는 상품의 편집이 성공하고 고객 상세·internal SKU 응답이 전후 같음을 통합 시험으로 고정).
- **트랜잭션 순서**(Facade 단일 TX, 외부 I/O 없음, timeout `LOCKING_TIMEOUT_SECONDS`):
  1. 플래그 확인
  2. 상품 조회(404 `PRODUCT_001`)와 버전 대조(409 `PRODUCT_010`)
  3. 기준통화 포함 거절(`PRODUCT_PRICE_002`)
  4. `bumpVersion` 으로 부모 행 잠금·CAS
  5. 전체 SKU 조회와 소속 검사(`PRODUCT_PRICE_003`)
  6. `LegacyPriceWriteProcessor.prepare(snap, snap)`·`write` 로 기준통화 행 보완(`LEGACY`) 또는 거절(`PRICE_BOOK`)
  7. 가격행 2회 조회
  8. 도메인 `AdditionalCurrencyPricePlan` 이 0개(`PRODUCT_PRICE_004`)와 최종 `PriceBook` 규칙(`PRODUCT_PRICE_005`)을 판정
  9. delete(flush) → insert → update
  10. 같은 TX 에서 응답 구성
- **유효한 PATCH 는 항상 버전 +1** 이다(`PUT /skus` 와 같음). 없는 통화·행에 보낸 null 은 오류가 아니다.
- **삭제 포트**: `PriceBookRepositoryPort.deleteAll` 은 identity(상품·SKU·통화) 를 대조한 뒤 PK 로 지우고 flush 한다. 기준통화 삭제 금지는 도메인 계획이 지킨다.
- **경합**: 다섯 writer·backfill·B2 가 모두 부모 버전을 먼저 잡는다. 진 쪽은 409(`PRODUCT_010` 또는 `SKU_ADMIN_002`)이고, backfill 이 지면 그 상품을 CONFLICT 로 건너뛴다.
  backfill 이 이기면(fence 뒤 행 잠금) 편집이 `PRODUCT_010` 이다. 진 쪽은 이긴 쪽의 가격행을 덮지 않는다.
- **응답**: 기준통화 금액은 싣지 않는다(어드민 상세가 정본). 읽기는 `PriceBook` 검증을 하지 않아 어긋난 데이터도 열어 볼 수 있다.
  깨진 상태의 편집은 500 이며 B7 점검 절차로 복구한다.
- **기존 흐름 불변**: 어드민 상세·`PUT /pricing`·`PUT /skus`·옵션·SKU 추가·고객 상세·고객 목록·internal 응답은 바뀌지 않는다.
  단 하나의 예외는 위 zero 조건이다 — 추가 통화 행이 있는 상품에서 그 통화 추가금 0 인 마지막 판매중 SKU 를 멈추는 `PUT /skus`·옵션 은퇴는
  플래그와 무관하게 400 `SKU_ADMIN_004` 이고, 먼저 B2 PATCH 로 그 통화 가격을 고치거나 통화를 지운다(§4-1).
  추가 통화가 있는 상품과 없는 쌍둥이 상품에 같은 FE payload 를 보내 응답이 같고 USD 행의 아이디·금액·생성 시각이 보존되는지를 통합 시험으로 고정했다.
- **시험**: 도메인 계획 단위, Processor 단계 순서, Controller 검증·인가, H2 HTTP→DB 왕복·롤백·KRW 회귀, 플래그 꺼짐 스모크,
  PostgreSQL Testcontainers 에서 PATCH 끼리·PATCH 대 기존 writer 네 경로(pricing·SKU 추가·bulk·옵션 은퇴) 양방향·backfill 양방향 경합.
  저장된 USD 행을 지우거나 고치는 편집(통화 null 대 bulk·옵션 은퇴, SKU null 대 SKU 추가, 금액만 수정 대 pricing)도 양방향으로 보고,
  진 쪽 409 와 USD 행 수·아이디·금액이 이긴 쪽 결과인지 확인한다. `PRICE_BOOK` 모드 편집·고객 목록 대조·`deleteAll` 계약(PostgreSQL 포함)도 있다.
- **남은 것**: 사전 점검의 "추가 통화 상품행 + 지원 SKU 0개" 코드는 후속이다. compose 는 플래그를 넘기므로(#1881) 환경별 배포 값으로 켠다.

### C1 구현 범위 (고객 상품 상세 명시 통화)

C 는 세 PR 이다 — C1 [BE] 설정 · 오류 코드 · 상세 `?currency=`, C2 [BE] 목록 필터 · 정렬 · 카드와 전시 · 룩, C3 [FE] 통화 선택 UI · 조회 전달 · 구매 버튼 차단.

- **설정**: `store.selectable-currencies`(환경 변수 `STORE_SELECTABLE_CURRENCIES`, 쉼표 구분 `CurrencyCode` 이름, 비밀 아님). 기본은 빈 목록 = 꺼짐이다.
  `local` · `dev` 프로파일 yml 이 `KRW,USD` 로 켠다. yml 값은 compose 가 이 키를 넘기지 않는 동안만 적용된다.
  compose 에 키를 더하면 env 가 프로파일 yml 을 덮으므로 dev .env.runtime 에도 값이 필요하다. 운영(프로파일 yml 없음)은 compose 가 키를 넘기지 않아 꺼짐이고,
  켜려면 INFRA 승인으로 product compose environment 에 `${STORE_SELECTABLE_CURRENCIES:-}` 를 더한다(deploy-guide.md §4). 모르는 통화 이름은 바인딩에서 거절돼 기동하지 않는다.
- **요청**: `GET /api/v1/products/{productId}?currency=` 선택 파라미터. 문자열로 받아 목록에 있는 `CurrencyCode` 이름과 **정확히** 같아야 한다.
  빈 값 · 공백 · 소문자 · 모르는 통화 · 목록 밖 · 목록이 빈(꺼진) 경우는 모두 400 `PRODUCT_009` 이고, 상품을 읽기 전에 판정한다(없는 상품이어도 400).
  판정은 `StoreProperties` 만 아는 `StoreCurrencyProcessor.select` 한 곳이고 `ProductWebFacade` 가 부른다(C2 도 같은 판정을 쓴다).
  같은 통화를 여러 철자로 받지 않는 이유는 캐시 키를 하나로 두기 위해서다.
- **통화 미지정**: 지금 경로 그대로이고 응답 바이트도 같다. 새 필드 `skus[].soldInCurrency` 는 `NON_NULL` 이라 미지정 응답에는 키가 없다(슬라이스 시험이 SKU 키 집합을 고정).
- **기준통화와 같은 통화**: 미지정과 같은 가격 경로다(LEGACY 는 legacy 컬럼, PRICE_BOOK 은 B4 투영). 값이 같고 모든 SKU 가 `soldInCurrency=true` 다. LEGACY 는 가격행을 읽지 않는다.
- **기준통화와 다른 통화**: 모드(`LEGACY` · `PRICE_BOOK`)와 상관없이 `ProductWebFacade.getProduct` 의 read-only · REPEATABLE_READ TX 에 참여해
  `readByProductIdsInCurrentTransaction([상품])` 을 한 번 읽는다(최대 4 SELECT). 그 통화 상품 가격행이 없으면 **해석 전에** 404 `PRODUCT_001` 이다 —
  LEGACY 에서 기준통화 행이 아직 없는 이행 전(backfill 전) 상품도 추가 통화 행이 없으니 여기서 404 로 끝나 500 이 되지 않는다.
  행이 있으면 `PriceSourceSnapshotResolver.resolve`(전체 통화 불변식 · legacy drift)를 거쳐 `PriceBook.skuSalePrice(skuId, 통화)` 로 SKU 판매가를 얻는다(빈 값 = 그 통화로 팔지 않음).
  해석 뒤 그 통화로 파는 **보이는(은퇴 옵션이 아닌)** SKU 가 하나도 없으면(SKU 행 0개 · 은퇴 SKU 만 지원) 역시 404 `PRODUCT_001` 이다 — 재고 · 이미지를 읽지 않는다.
  추가 통화 행은 B2 가 LEGACY 에서도 기준통화 행을 같은 TX 로 보완한 뒤 저장하므로, 이 경로가 LEGACY 에서 해석에 실패하는 것은 drift · 손상 데이터뿐이다.
  읽기 · 해석 실패와 상세 SKU 가 가격 원천에 없음은 B4 와 같은 고정 내부 오류(500 `COMMON_000`) + 사유 이름 warn 한 줄이다.
- **응답**: `skus[].salePrice` · `additionalPrice` 는 그 통화로 팔지 않는 SKU 만 null 이다(실제 0 과 구분). `skus[].saleStatus` 는 실제 상태(품절 · 판매 종료)이고 미지원을 섞지 않는다.
  상단 `salePrice` · `listPrice` · `discountRate` · `saleStatus` 는 그 통화로 파는 보이는 SKU 의 (SKU 아이디, 그 통화 가격, 판매 상태)만
  `ProductSaleSummary.ofSkuPrices` 에 넣어 미지정(`ofSkus` 가 같은 메서드로 위임)과 같은 규칙으로 계산한다 — 가짜 SKU 를 만들지 않는다.
  그 SKU 가 모두 판매 중지 · 품절이면 상단은 그 통화 기본가와 실제 상태(판매 종료 · 품절)다(§2-1). 비가격 필드 · SKU 아이디 · 옵션 조합은 미지정과 같다.
- **구매는 닫혀 있다**: C1 은 조회 전용이다. order · cart 는 바뀌지 않았고 ORDER_065 는 기준통화가 USD 인 상품만 막는다 —
  KRW 기준 상품을 `?currency=USD` 로 본 뒤 담으면 **KRW 로 주문된다**. 그래서 C3 FE 는 명시 통화일 때 구매 진입을 모두 막는다 — 막을 목록과 배포 조건은 §7-3 C 완료 기준이 정본이다.
  명시 통화 주문은 D 다.
- **캐시**: 서버 캐시 없음. 컨트롤러는 `Cache-Control` 을 싣지 않는다(Security 기본 헤더는 별개 — 서비스 응답에 `no-cache, no-store, max-age=0, must-revalidate` ·
  `Pragma: no-cache` 가 붙는 것을 슬라이스 시험이 고정). `Vary: Accept-Language` 가 있다. `currency` 는 쿼리라 URL 이 캐시 키를 가른다 —
  CDN 을 붙일 때 쿼리 문자열을 키에 넣는다(deploy-guide.md). 미지정 URL 문자열은 바뀌지 않는다.
- **internal**: 무변경(§3-1 C1 결정). 명시 통화 internal 은 D 다.
- **시험**: 컨트롤러 슬라이스(PRODUCT_009 열 가지 — 빈 값 · 공백 · 소문자 · 모르는 통화 · 쉼표 두 값 · 목록 밖 · 빈 목록, 원문 전달, 미지정 SKU 키 집합,
  명시 통화 JSON — 미지원 SKU 의 `salePrice` · `additionalPrice` null 키와 `soldInCurrency` true · false, 응답 헤더), `StoreCurrencyProcessorTest`(판정 규칙),
  Facade 단위(통화 판정이 상품 조회보다 먼저), Processor 단위(두 모드의 USD 가격 · null · `soldInCurrency`, SKU 행 0개 · 은퇴 SKU 만 지원 → 404, 지원 SKU 모두 품절 → 200 품절,
  행 없음 404 · 재고 미조회, LEGACY drift 500 정제 로그, 기준통화 명시 = 미지정), 설정 바인딩(빈 값 · 중복 · 모르는 통화 기동 거절),
  H2 와 PostgreSQL 하위 클래스 통합(`PriceSourceSnapshotIntegrationTest` — 실제 Facade 프록시 TX 로 두 모드의 USD 상세 · KRW 명시 = 미지정 · 404 · backfill 전 LEGACY 404 ·
  꺼진 목록 400, 같은 상품의 internal SKU 응답이 KRW 그대로, 역방향 USD 기준 상품 `?currency=KRW`).

### C2 구현 범위 (C2a 목록)

C2 는 두 PR 이다 — **C2a** [BE] 고객 상품 목록 `?currency=` 와 상품 컨텍스트의 통화 카드 조회, **C2b** [BE] 전시 · 룩 연결(같은 카드 조회를 Facade 가 통화와 함께 부른다).
C2a 는 전시 · 룩 컨트롤러 · Facade 를 바꾸지 않는다.

- **요청**: `GET /api/v1/products?currency=` 선택 파라미터. 판정은 C1 과 같은 `StoreCurrencyProcessor.select` 이고 `ProductWebFacade.searchProducts` 의 첫 줄이다 —
  MVC 바인딩 · 검증 오류(400 필드 코드) → 400 `PRODUCT_009` → 카테고리 · 상품 조회 순이다. 고를 수 없는 통화면 아무것도 읽지 않는다.
- **통화 미지정**: 기존 Processor · 포트 메서드(`search` · `searchVisible` · `findVisibleListRowsByIds` · `aggregateByProductIds`)와 그 SQL 을 한 글자도 바꾸지 않았다.
  응답 DTO 에 새 칸이 없다. 대조 시험이 미지정 SQL 에 `product_price` · `sku_price` 가 없음과 추가 통화 행이 있는 상품 · 쌍둥이의 미지정 JSON 이 같음을 고정한다.
- **그 통화로 파는 상품**(고객에게 보이는 상품 중, 같은 통화 상세가 404 가 아닌 조건과 같다):
  - 기준통화가 C → 포함(legacy 컬럼).
  - 기준통화가 C 가 아니면 → `product_price(product_id, C)` 행이 있고, `sku_price(sku_id, C)` 행이 있으면서 은퇴 옵션 값을 쓰지 않는 SKU 가 1개 이상.
  - 은퇴 판정은 상세와 같다 — 값이 은퇴했거나 그 값의 그룹이 은퇴(같은 상품의 값 · 그룹만 본다). `sku.option_value_key` 는 값 아이디 쉼표 문자열이라 양쪽을 쉼표로 감싼 토큰을
    `like` 로 대조한다(`',' || key || ','` like `'%,' || str(값 아이디) || ',%'`) — 값 1 은퇴가 키 `11` 에 맞지 않는다.
  - 판매 상태 · 재고는 노출 조건이 아니다(카드 상태로). 지원 SKU 가 모두 판매 중지 · 품절이면 목록에 남고 판매 종료 · 품절 카드다.
- **질의**: QueryDSL 한 문장. 상품 행은 `left join product_price pp on pp.product_id = p.id and pp.sale_price_currency = :C`
  (`uk_product_price_product_id_sale_price_currency` 라 행이 늘지 않음)에 판정을 WHERE 의 중첩 EXISTS 로 건다 — **offset 전에** 거르므로 페이지 크기 · `hasNext` 가 그 통화 기준이다.
  금액은 CASE 프로젝션 대신 원시 컬럼(legacy · pp)을 읽어 리포지토리 안에서 `ProductListQueryResult`(무변경)로 옮긴다 — 기준통화가 C 면 legacy, 아니면 pp 금액, 통화는 C.
  네이티브 쿼리 · 새 인덱스 · 운영 DDL 은 없다. PostgreSQL 실측: `str()` 는 `cast(... as varchar)`, 문자열 결합은 `||`, `like` 에는 QueryDSL 의 `escape '!'` 가 붙는다
  (토큰에 `!` 가 없어 무해). 설계의 대체 경로(`locate` · HQL 문자열 템플릿)는 쓰지 않았다.
- **포트 계약**: 새 포트 메서드 셋은 통화가 null 이 아니다(어댑터가 `Objects.requireNonNull`). `ProductWebFacade` 는 고른 통화(미지정이면 null)를 늘
  `ProductListProcessor.search(criteria, locale, currency)` 에 넘기고, null 이면 기존 메서드로 가는 판단은 Processor 한 곳이 한다.
  은퇴 · 404 판정은 SQL(`ProductCustomRepositoryImpl#soldIn`)과 Java(`ProductDetailProcessor`)에 두 벌이라 서로를 주석으로 가리킨다 — 함께 고치고, 대조 행렬이 묶는다.
- **카드 값**: 계산은 그대로 `ProductListProcessor` → `ProductSaleSummary.of` 이고 입력만 C 값이다 — 기본가 · 정가는 위 행 금액,
  SKU 집계(`aggregateByProductIdsSoldIn`)는 `sku join product left join sku_price(C) left join stock` 한 문장의 group by 로 "그 통화로 파는 SKU"
  (기준통화가 C 면 전체, 아니면 C SKU 가격행이 있는 SKU)만 판매중 · 구매 가능 플래그와 추가금 최소 · 최대에 넣는다(추가금 = 기준통화가 C 면 legacy, 아니면 C 행).
  집계에는 은퇴 필터가 없다 — 은퇴 SKU 는 판매 종료라 판매중 집계에 들지 않는다(`OptionRetirementProcessor` 가 판매 중지로 바꾸고 `SkuBulkUpdateProcessor` 가 되돌리기를 막는다.
  직접 고친 데이터는 켜기 전 확인 질의로 0 인지 본다, deploy-guide.md §4). `hasOptionSurcharge` 는 그 통화로 파는 판매중 SKU 의 추가금 최소 ≠ 최대다.
- **쿼리 수**: 페이지당 4 고정(상품 행 · SKU 집계 · 대표 이미지 · 정지 이미지). 빈 페이지면 1, 빈 카테고리 집합이면 0.
- **정렬**: 명시 통화 `PRICE_ASC` · `PRICE_DESC` 는 `case when p.sale_price_currency = :C then p.sale_price_amount else pp.sale_price_amount end`, 동률 `p.id desc`(D1 과 같은 규칙).
  `NEWEST` 는 그대로. CASE 식이라 인덱스를 타지 않는다 — 거른 행의 top-N 정렬을 상품 수 규모에서 받아들인다.
- **모드**: 목록은 `LEGACY` · `PRICE_BOOK` 과 무관한 같은 질의이고 snapshot 을 읽지 않는다(D9 와 같은 이유). PriceBook 검증을 하지 않으므로 가격행이 어긋난 상품은
  목록에 보이고 `PRICE_BOOK` 상세는 500 이다(D9 한계). 404 가 아니므로 "목록 ⇔ 상세 404 아님" 대조는 성립한다.
- **격리**: `ProductWebFacade.searchProducts` 는 상세와 같은 read-only · `REPEATABLE_READ` 다 — 4 질의(상품 행 · SKU 집계 · 대표 이미지 · 정지 이미지)가 한 시점을 본다.
  사이에 커밋된 가격행 · SKU 수정이 한 카드 안에서 섞이지 않는다. 질의 문장은 같고(snapshot 질의를 더하지 않는다) 통화 미지정 목록도 같은 격리로 읽는다 — 응답은 같다.
- **실측 비용** (로컬 Testcontainers `postgres:17-alpine`, 데이터 캐시 적중 · 동시 부하 없음 — **운영 수치가 아니다**). 데이터: 상품 2,000(노출 1,900) × SKU 10 × 옵션 값 10(그룹 2),
  짝수 상품 1,000 에 USD 상품 가격행 · USD SKU 가격행, 은퇴 값 40 · 은퇴 그룹 20. Hibernate 가 실제로 보낸 SQL 을 `auto_explain`(analyze · buffers, `EXPLAIN (ANALYZE, BUFFERS)` 와 같은 출력)으로
  8번씩 잰 서버 실행 시간 중앙값(최소~최대):

  | 질의 | 실행 시간 | 계획 |
  |---|---|---|
  | (a) USD `PRICE_ASC` 0쪽 20개 | 31.7 ms (28.5~37.3) | product 인덱스 스캔 + `hashed SubPlan`(sku ⋈ sku_price(USD) 전체 해시 ⋉ 은퇴 값 anti join) → top-N heapsort. SubPlan 이 두 번 만들어진다(loops=2) |
  | (b) USD `PRICE_ASC` 0쪽 100개 | 25.0 ms (23.0~33.5) | 같은 판정을 seq scan · hash join 으로 한 번(generic plan) → top-N heapsort |
  | (c) USD `NEWEST` 40쪽 20개(offset 800) | 35.6 ms (29.3~45.3) | (a) 와 같은 판정 후 quicksort 821행 |
  | (d) 통화 미지정 `PRICE_ASC` 0쪽 20개(기준) | 0.11 ms (0.07~0.17) | `idx_product_visible_sale_price_amount_id` 인덱스 스캔 27행 + incremental sort |
  | (e) KRW 명시 `PRICE_ASC` 0쪽 20개 | 2.4 ms | 기준통화 분기라 SubPlan 을 거의 타지 않는다 |
  | SKU 집계(USD, 상품 20) | 11.3 ms | `uk_sku_product_id_option_value_key` bitmap 스캔 200행 + sku_price · stock 해시 조인 |

  (a) · (b) 는 50 ms 아래라 질의를 바꾸지 않았다. 비용은 페이지 크기가 아니라 **그 통화 SKU 가격행 수**에 비례한다 — 판정이 상품마다가 아니라 그 통화 SKU 전체를 한 번 해시한다.
  같은 모양을 상품 2만 · SKU 20만으로 늘리면 (b) 260 ms, (a) 1.5 s 였고 (a) 의 약 1 s 가 JIT 컴파일이었다(`jit=off` 면 (a) 약 320 ms). 상품 3,000 에서 이미 계획 비용이
  `jit_above_cost`(기본 100,000)를 넘어 (a) 가 JIT 포함 약 115 ms(`jit=off` 약 50 ms)였다 — 켜기 전 운영 규모 · `jit` 확인을 deploy-guide.md §4 에 둔다.
  시험한 다시 쓰기(DDL 없음): "은퇴 값 · 그룹이 없는 상품은 LIKE 하위 질의를 건너뛴다" 전제 조건은 해시 SubPlan 을 상품마다 도는 상관 SubPlan 으로 바꿔 2,000 에서 약 150 ms 로 **더 느렸다**.
  `(기준통화 = C or SKU 판정) and (기준통화 = C or 가격행 있음)` 으로 OR 을 나누면 SubPlan 이 한 번만 만들어져 2,000 에서 약 24 ms, 3,000 에서 약 84 ms(JIT 포함)였다 — 필요해지면 이 방향이 먼저다.
- **통화 카드 조회(C2b 용)**: `ProductListProcessor.summarizeVisible(ids, locale, currency)` 오버로드 — 그 통화로 팔지 않는 상품은 숨긴 상품처럼 결과 맵에 없다.
  통화 null 이면 기존 메서드와 같다. 포트는 `searchVisibleSoldIn` · `findVisibleListRowsByIdsSoldIn` · `aggregateByProductIdsSoldIn` 이다.
- **캐시**: C1 과 같다 — `Vary` 는 `Accept-Language` 그대로, 통화는 URL 쿼리다. CDN 을 붙일 때 쿼리 키를 넣는다(deploy-guide.md §4).
- **시험**: 컨트롤러 슬라이스(원문 전달 · 생략 null, PRODUCT_009 일곱 가지 — 같은 파라미터 반복 `currency=USD&currency=KRW` 는 `"USD,KRW"` 로 묶여 400 — · 상품 미조회,
  검증 오류가 통화 판정보다 먼저), Facade 단위(판정이 모든 조회보다 먼저, 통화를 늘 3 인자로 넘김), Processor 단위(null = 기존 포트만, 명시 = 새 포트, 빈 페이지 후속 조회 없음, 통화 카드 조회),
  PostgreSQL 어댑터(새 질의 3개 결과 · 정렬 · 페이지 경계 · 은퇴 값/그룹 · 쉼표 토큰 — 은퇴 토큰이 키의 끝 · 가운데, 다른 상품의 은퇴 값 아이디를 가리키는 키, 기준통화 명시의 drift 가격행 무시),
  H2 와 PostgreSQL 하위 클래스 통합(`PriceSourceSnapshotIntegrationTest` — 실제 상세 Facade 로 "목록에 있다 ⇔ 같은 통화 상세가 404 가 아니다" 대조 행렬 21 사례를 두 모드 ·
  USD · KRW 로, 목록 카드와 상세 상단 값 일치, 카드 `hasOptionSurcharge` 와 상세 SKU 에서 구한 값 일치, 같은 아이디들의 `summarizeVisible` 결과 = 목록, offset 전 필터, 정렬,
  두 모드 결과 동일, 쿼리 4, 미지정 SQL · JSON 무변경, 기준통화 명시 = 미지정).
### C2 구현 범위 (C2b 전시 · 룩)

- **요청**: 고객 GET `/api/v1/displays/main`, `/api/v1/looks`, `/api/v1/looks/{lookId}`, `/api/v1/products/{productId}/looks`의 선택 쿼리 `currency`. 요청 바인딩·경로·페이지 검증 뒤 `StoreCurrencyProcessor.select`로 판정한다. 빈 값, 허용 목록 밖 통화, 선택 통화 설정이 비어 있는 경우는 전시·룩·상품 조회 전 `400 PRODUCT_009`다.
- **카드**: `ProductListProcessor.summarizeVisible(ids, locale, currency)`를 요청당 한 번 호출한다. 전시 픽과 전시 안 룩의 구성품도 같은 ID 집합으로 읽는다. 선택 통화로 파는 카드만 그 통화의 가격 및 SKU 집계로 표시하고, 남은 카드의 순서는 유지한다. 룩과 페이지 경계는 해당 룩의 노출 규칙을 따르며 구성 카드가 모두 제외된 룩은 `products: []`로 남는다.
- **상품별 룩**: 앵커 상품이 없거나 고객에게 숨겨졌거나 명시 통화로 판매되지 않으면 룩 노출 플래그·목록 조회 전에 `404 PRODUCT_001`을 반환한다. 판정은 C2a 카드와 같은 상품 조건을 쓴다.
- **호환 · 일관성**: 통화 생략 시 기존 기준통화 카드 질의와 응답 모양을 쓴다. 읽기 전용 `REPEATABLE_READ`에서 카드 구성과 가격을 같은 시점으로 읽는다. `Vary: Accept-Language`와 고객 전시·룩의 공개 캐시 60초를 유지하며 캐시 키에는 URL 쿼리를 포함한다.
- **남은 것**: C3 통화 선택과 구매 차단, 카테고리 판매 가능 여부의 통화(C3/D), 운영 켜기 전 확인(deploy-guide.md §4).

### 7-3. C·D·E 후속 완료 기준

C는 product 고객 및 FE/BFF 계약에 영향을 준다. 언어×통화 조합, 누락 요청,
미등록/null/실제 0/품절, 필터 후 페이지·선택 통화 정렬, 전시·Look·캐시와 bulk N+1을 검증한다.
**통화 선택 UI 와 구매 차단은 같은 PR · 같은 배포다 — UI 만 먼저 나가는 중간 상태를 두지 않는다.**
C3 는 명시 통화일 때 다음 구매 진입을 모두 막고 각각을 FE 브라우저 시험으로 고정한다 — 상세 장바구니 담기, 바로 구매, Shop the Look 담기, C2 목록 · 카드 빠른 담기.
목록 통화 필터(SQL)와 상세 판정(PriceBook)은 두 구현이다 — C2a 대조 시험이 같은 데이터에서 둘을 묶고, 한쪽 규칙을 바꾸면 그 시험이 깨진다.
운영에서 `store.selectable-currencies` 를 켜는 조건은 이 시험들의 통과다(deploy-guide.md §4).
internal 의 명시 통화 계약과 기존 금액 필수 internal 호출자의 혼합 배포·호환 adapter 테스트는 C1 결정(§3-1)으로 D 의 완료 기준이다.

D는 order의 cart·preview/create·요청 기록·선점 연동과 product internal 명시 통화 계약에 영향을 준다.
v1 바이트·재생, 새 canonical 64hex, 같은 키의 통화 충돌, 과거 스냅숏을 검증한다.
화면에 표시한 통화를 주문 생성까지 전달하고, 주문 통화와 다르면 거절한다(C1 처럼 표시 통화와 주문 통화가 갈리는 상태를 D 에서 닫는다).
명시/미지정 USD 신규 요청의 기록·lease 인수 갱신·주문·선점 전 차단과
완료 재생의 원격 조회·gate 우선 반환을 장애 주입으로 입증한다. 기존 기록·선점은 보존한다.

E는 별도 소유의 payment·delivery와 FE 통합 단계다. 실제 계약/MID/키·배송 정책을 확인하고
승인·취소·부분 환불·재조회·UNKNOWN·웹훅·재선점·회신 중복·복원 경로를 원승인 통화로 검증한다.
#308 C3 계약과 gross/잔액, 최초 시각·사유·inbox 멱등성을 보존해야 한다.
가격 화면 완료만으로 E를 완료 처리하지 않으며 운영 준비와 별도 개방 승인 뒤에만 신규 명시 통화 USD 기능을 연다.
