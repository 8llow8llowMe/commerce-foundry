# 방문 분석 수집 · 집계 (#226)

operations-service의 방문 분석 컨텍스트가 수집과 어드민 집계를 소유한다. product-service의 상품 등록·공개 상태와 분리한다. 카운트는 클라이언트가 보고한 조회이며 구매나 고유 방문자 수를 뜻하지 않는다.
상품 조회 순위, 페이지 조회 · 체류 시간 · 유입 경로(referrer · UTM)를 다룬다. 저장된 국가별 유입의 읽기와 국가 집계 쓰기는 기본 비활성이다. 게이트웨이의 신뢰 국가 판정(GeoIP 조회와 `X-Visit-Country` 전달)도 구현돼 있고 기본 비활성이다([국가 코드의 신뢰 경계](#국가-코드의-신뢰-경계)). 실시간 카운터(Redis)는 두지 않는다([집계와 운영](#집계와-운영)).

## #227 소비 계약

- 스토어프론트는 방문 분석에 명시적으로 동의한 뒤에만 같은 출처 BFF를 통해 `POST /api/v1/analytics/events`를 호출한다. 동의 철회 즉시 전송을 중단한다. BFF는 #134의 클라이언트 주소 전달을 사용하고 회원 요청의 access 토큰과 브라우저 User-Agent를 전달한다.
- `application/json` 및 beacon의 `text/plain` UTF-8 본문에서 `{"type":"PRODUCT_VIEW","eventId":"5aa7e291-a1bb-47f4-9d9a-2fbb162268c9","productId":"42","consent":true}` 형식의 한 건을 받는다. 상품 상세의 한 조회당 무작위 UUID v4 하나를 생성해 전송 재시도에 재사용한다. 상품 ID는 양의 64비트 정수를 담은 문자열이다.
- 204는 정상 처리, 재시도 중복, 미동의, 봇·내부 트래픽 또는 수집 비활성화를 포함한다. 응답 본문은 비어 있다. 잘못된 이벤트는 400 `VISIT_ANALYTICS_100`, 1KiB 초과는 413, 지원하지 않는 Content-Type 또는 Content-Encoding은 415다. 게이트웨이는 초당 1건·순간 10건을 #135 HMAC 버킷으로 세며, 초과하면 429와 Retry-After, 제한 기능이나 저장소를 쓸 수 없으면 503을 반환한다.
- 어드민의 `GET /api/v1/admin/analytics/products/top?from=2026-11-01&to=2026-11-27`은 응답 봉투의 `dataBody`에 `[{ "productId":"42", "views":123 }]` 형태로 최대 20개를 담는다. 조회수 내림차순과 상품 ID 오름차순으로 정렬한다. 월 순위는 이달 첫날부터 오늘까지를 조회한다.
- `GET /api/v1/admin/analytics/products/{productId}/daily?from=...&to=...`는 `dataBody`에 `[{ "day":"2026-11-27", "views":4 }]`를 날짜 오름차순으로 담는다. 조회수가 0인 날짜는 생략한다. 두 API는 한국 시간 기준 양 끝 날짜 포함, 최대 31일이며 유효한 기간이 아니면 400 `VISIT_ANALYTICS_101`이다. 상품 식별자가 유효하지 않으면 400 `VISIT_ANALYTICS_102`다. ADMIN과 OWNER만 호출할 수 있다. FE 계약 검토자는 `seonghoho`다.

### 페이지 조회 · 체류 · 유입 경로 (#226 후속, #227 소비)

같은 `POST /api/v1/analytics/events` 에 `type` 두 가지를 더한다. 기존 `PRODUCT_VIEW` 형식과 응답 규칙(204 · 400 `VISIT_ANALYTICS_100` · 413 · 415 · 429 · 503, 1KiB, UUID v4 재시도 재사용)은 그대로이고, 모르는 필드 · 빠진 필수 필드 · 형식 위반은 400 `VISIT_ANALYTICS_100` 이다.

- `PAGE_VIEW` — `{"type":"PAGE_VIEW","eventId":"<UUID v4>","page":"PRODUCT_LIST","landing":true,"referrerHost":"search.example","utmSource":"newsletter","utmMedium":"email","utmCampaign":"winter-sale","consent":true}`
  - `page` 는 페이지 **종류**이고 URL 경로 · 쿼리 원문은 받지 않는다(주문 번호 · 검색어 같은 개인정보가 섞인다). 값: `HOME` · `CATEGORY` · `PRODUCT_LIST` · `PRODUCT_DETAIL` · `SEARCH` · `CART` · `CHECKOUT` · `ORDER` · `MYPAGE` · `CONTENT` · `OTHER`. 목록 밖 값은 `OTHER` 로 바꾸지 않고 400 으로 거절한다 — FE 가 새 화면을 목록에 없는 값으로 보내면 바로 드러나게 한다(목록에 없는 화면은 `OTHER` 를 보낸다).
  - `landing` 은 브라우저 탭 세션의 첫 페이지 조회면 true 다. FE 는 `sessionStorage` 플래그만 쓰고 방문자 식별 쿠키 · ID 를 만들지 않는다. **방문(유입) 수는 landing 페이지 조회 수**이며 고유 방문자 수가 아니다.
  - `referrerHost` · `utm*` 는 선택이고 `landing=true` 일 때만 센다(아니면 무시). `referrerHost` 는 외부 출처의 호스트 이름만 보낸다 — 자기 쇼핑몰 도메인은 보내지 않는다(빠지면 "직접 유입"). 서버는 소문자 호스트 이름(최대 253자, 라벨 규칙)만 받는다. `utmSource` · `utmMedium` · `utmCampaign` 은 소문자로 바꿔 `[a-z0-9._-]` 1~50자만 받고, 그 밖은 400 이다. 개인정보가 실려 오는 것을 막기 위해 `referrerHost` · `utm*` 에 `@` 가 있거나(이메일 형태), `-` · `.` · `_` 를 뺀 뒤 숫자가 9자리 이상 이어지면(전화번호 형태) 400 으로 거절한다.
- `DWELL` — `{"type":"DWELL","eventId":"<UUID v4>","page":"PRODUCT_DETAIL","seconds":42,"consent":true}`. 페이지를 떠날 때(`visibilitychange` · `pagehide`) beacon 으로 한 번 보낸다. `seconds` 는 정수이고 0 이하는 400, 1800 초과는 1800 으로 잘라 센다. 페이지 종류별 합계와 건수만 남긴다.

- `eventId` 는 type 과 무관하게 이벤트 한 건마다 새로 만든다 — 같은 화면의 `PRODUCT_VIEW` · `PAGE_VIEW` · `DWELL` 도 서로 다른 UUID 를 쓰고, 같은 UUID 는 재전송에만 다시 쓴다(영수증 하나로 중복을 거르므로 겹치면 뒤 이벤트가 204 로 버려진다).
- FE 는 `URL.hostname`(포트 없음)만 보내고, 값이 없거나 형식에 맞지 않는 칸은 빈 문자열 대신 생략한다 — 한 칸이라도 틀리면 그 이벤트 전체가 400 이다. 마지막 라벨이 숫자뿐인 호스트(IP 표기)도 400 이다.
- 출처 호스트는 하루 2,000개, UTM 조합은 하루 1,000개까지 따로 세고 넘친 값은 `*`("기타") 한 줄로 모은다. 어드민 화면은 호스트 · UTM 을 링크로 만들지 않고 일반 텍스트로만 보이며 `*` 는 "기타"로 표기한다. 운영 규칙: UTM 에 수신자별 ID 같은 개인 식별 값을 넣지 않는다.
- `seconds` 가 64비트 정수 범위를 넘으면 400 이다. 평균 체류는 초 단위 반올림이다. `referrers` · `utm` 은 유입 내림차순, 같으면 호스트 · source · medium · campaign 오름차순이고 빈 값(직접 유입 · 빠진 UTM)이 동률 안에서 앞에 온다.
- `VisitPage` 에 값을 더하면 `visit_page_daily` · `visit_dwell_daily` 의 `page` check 제약을 고치는 운영 DDL(drop constraint · add constraint)이 함께 필요하다.
- 상품 상세 한 화면에서 이벤트가 1건에서 3건(PRODUCT_VIEW · PAGE_VIEW · DWELL)으로 늘어난다 — 수집을 켜기 전에 게이트웨이 수집 한도(IP 당 분당 60 · 순간 10)를 다시 본다.

어드민 조회(ADMIN · OWNER, 한국 시간 양 끝 포함 최대 31일, 기간이 유효하지 않으면 400 `VISIT_ANALYTICS_101`):

- `GET /api/v1/admin/analytics/summary?from=&to=` — `dataBody` 에 `{"pageViews":1200,"visits":340,"averageDwellSeconds":37,"pages":[{"page":{code,name,description},"views":500,"visits":200,"averageDwellSeconds":41}]}`. 체류 표본이 없으면 평균은 `null` 이다. `pages` 는 조회수 내림차순 · 코드 오름차순이고 조회가 없는 종류는 생략한다.
- `GET /api/v1/admin/analytics/referrers?from=&to=` — `dataBody` 에 `[{"host":"search.example","visits":120}]` 최대 20개, 방문 내림차순 · 호스트 오름차순. 직접 유입은 `host:null` 한 줄이다.
- `GET /api/v1/admin/analytics/utm?from=&to=` — `dataBody` 에 `[{"source":"newsletter","medium":"email","campaign":"winter-sale","visits":30}]` 최대 20개. 빠진 값은 `null` 이고, 세 값이 모두 없는 방문은 포함하지 않는다.

## 집계와 운영

- 게이트웨이가 외부의 `X-Client-Subject`를 지우고 #135의 HMAC으로 덮어쓴다. `X-Client-Subject` 형식만으로 송신자를 식별할 수 없다. 수집을 켜기 전에 외부에서는 게이트웨이를 거쳐야만 operations-service의 공개 수집 API에 도달하는지 확인한다. 같은 배포 네트워크의 컨테이너와 호스트 루프백은 직접 호출할 수 있고, 통계에만 쓰는 값이라 이 범위는 수용한다. 하류는 전달 IP 헤더나 소켓 주소를 데이터로 읽지 않는다. 인증된 운영자 계정과 알려진 크롤러 User-Agent 패턴을 걸러낸다. 이 필터는 위조된 브라우저 헤더까지 완벽히 식별할 수 없다.
- 운영자 인증이 없는 내부 요청은 서버가 고객과 구분하지 못한다. 운영 규칙으로 다룬다 — 직원 점검용 브라우저는 방문 분석에 동의하지 않는다. 합성 모니터링은 수집 API를 호출하지 않거나 User-Agent에 `bot`을 넣는다. 사내 IP 목록으로 거르는 방식은 하류가 IP를 받지 않는 계약과 맞지 않아 쓰지 않는다. 내부 조회가 집계를 왜곡하는 것이 확인되면 다시 검토한다.
- `visit-analytics.enabled`(`VISIT_ANALYTICS_ENABLED`) 기본값은 false다. #135의 신뢰 프록시와 Vault 설정, #227의 동의 UI·BFF, 운영 동의·보존 정책을 확인한 뒤 수집을 켠다. 운영 DDL은 배포 전에 적용한다. 이벤트의 `consent` 값은 호출자가 전달하는 동의 신호다. 방문자 식별용 쿠키나 회원 ID를 이 기능에서 생성·저장하지 않는다.
- 손실 없이 중복을 제거하도록 이벤트 영수증과 상품별 일간 카운트를 한 트랜잭션에서 갱신한다. 도착 시각을 한국 날짜로 변환하며 원문 이벤트, 회원 식별자, 요청 연결·전달 정보의 IP와 HMAC, User-Agent를 DB에 적지 않는다. 최신 7일의 UUID 영수증과 최신 400일의 상품별 카운트를 보유하고, 기존 ShedLock으로 한 인스턴스가 일별 삭제를 실행한다. 초기 운영 규모의 단일 정리 트랜잭션이며, 장기간 정리 중단 뒤 쌓인 행은 운영 점검 후 분할 삭제한다. 상품 조회 영수증의 유일성 판정과 카운트 증분을 같은 트랜잭션에 두기 위해 영속 어댑터에서 PostgreSQL 충돌 무시 쓰기를 사용한다.
- 페이지 조회 · 체류 · referrer · UTM 은 페이지 종류별 · 호스트별 · UTM 조합별 일간 카운트 4개 테이블(`visit_page_daily` · `visit_dwell_daily` · `visit_referrer_daily` · `visit_utm_daily`)에 상품 조회와 같은 방식(영수증 + 같은 트랜잭션 증분)으로 쌓고 400일 보존한다. 어드민 화면은 방문 수를 "고유 방문자"가 아니라 "유입 수"로 표기한다.
- 실시간 카운터(Redis)는 도입하지 않는다. 일간 카운트가 수집 트랜잭션에서 바로 갱신돼 당일 수치가 이미 실시간이고, Redis를 더하면 PostgreSQL 영수증과의 이중 쓰기를 복구하는 절차가 필요하다. 일간 행의 잠금 대기가 관측되거나 최근 N분 동시 접속 수 요구가 생기면 다시 검토한다.
- 중복 기준은 이벤트 UUID 영수증 하나다. 같은 방문자의 새 조회는 새 조회로 센다. IP HMAC으로 중복을 거르면 통신사 NAT 뒤의 여러 방문자가 하나로 줄고, HMAC을 저장하지 않는 계약과도 충돌한다. 고유 방문자 수가 필요해지면 식별자와 동의 범위부터 다시 정한다.

### 국가 판정과 개인정보 최소화 (#226)

- [#135 신뢰 프록시 계약](security-guide.md#7-3-쓰기-api-요청-제한-79)을 적용한 주소 해석은 게이트웨이가 소유한다. 게이트웨이는 외부 `X-Client-Subject`를 항상 제거하고, 기능이 켜져 있고 주소를 해석할 수 있을 때 자체 HMAC 한 개를 전달한다. SCG는 현재 하류로 `X-Forwarded-*`와 `Forwarded`를 전달하지 않는다. HMAC은 제한에 쓰는 불투명한 값이다. 형식만으로 출처를 증명할 수 없고 HMAC에서 IP나 국가를 알아낼 수 없다.
- 현재 수집은 브라우저가 본문에 넣은 국가·IP 필드를 400으로 거절하고, 전달 IP 헤더·소켓 주소·외부 국가 힌트를 집계 입력으로 삼지 않는다. 국가 값이 비어 있어도 일반 방문 지표는 집계된다. referrer의 국가 도메인이나 UTM의 지역 문자열은 원래 유입 값으로만 집계한다. 기본 설정(국가 수집 OFF)에서는 국가별 카운터를 갱신하지 않고, 켜도 위 입력은 국가 판정에 쓰지 않는다([국가 집계 쓰기 경로](#국가-집계-쓰기-경로)).
- 영수증은 이벤트 UUID와 한국 시간 기준 날짜를 보관하고, 일간 집계는 기존 집계 키와 숫자 카운터를 보관한다. 합성 시험은 연결 IP·전달 IP·HMAC이 H2의 집계 키에 저장되지 않고 MockMvc 요청 처리 중 테스트 프로필의 콘솔 출력에도 나타나지 않는지 확인한다. PostgreSQL에는 저장소 DDL 스냅숏을 적용해 방문 테이블과 컬럼을 대조한다. 배포 환경의 별도 접근 로그는 검증 범위 밖이다. UTM 문자 규칙은 개인정보를 완전히 검출하지 못하며, 숫자 자릿수가 적은 IPv4 모양 문자열도 허용될 수 있다. 캠페인 값에는 IP나 개인 식별자를 넣지 않는다.
- #1188은 당시 인증된 어드민의 `GET /api/v1/admin/analytics/countries`가 404이고, 저장소 DDL에 국가 차원이 없음을 검증했다. 기본 설정에서는 인증된 ADMIN·OWNER의 404를 유지한다. [PR #1188](https://github.com/8llow8llowMe/commerce-foundry/pull/1188)

### 국가별 방문 집계·조회 (#226)

#### 국가 코드의 신뢰 경계

- 국가는 게이트웨이가 정한다(`cloud/api-gateway`의 `visitcountry` 패키지). #135의 신뢰 프록시 뒤 `X-Forwarded-For`에서 실제 방문자 주소가 확인된 경우에만 GeoIP 데이터를 조회한다. 승인되지 않은 프록시의 전달값, 전달 체인 누락·형식 오류, 전부 신뢰 프록시인 체인으로 방문자 주소를 확인하지 못하면 국가 미확인이다. 요청 제한용 소켓 피어 대체값은 국가 판정 근거에서 제외한다. 루프백·사설·링크 로컬·멀티캐스트·통신사 공유(100.64.0.0/10)·고유 로컬(fc00::/7) 주소도 조회하지 않는다. `X-Client-Subject`는 요청 제한에 계속 사용한다. [#135 신뢰 프록시 계약](security-guide.md#7-3-쓰기-api-요청-제한-79) · [이슈 #135](https://github.com/8llow8llowMe/commerce-foundry/issues/135)
- 조회 전에 동의를 확인한다. 게이트웨이는 요청 제한을 통과한 수집 요청의 본문을 operations-service와 같은 규칙으로 읽어 `type`이 `PAGE_VIEW`, `landing`과 `consent`가 모두 `true`일 때만 조회한다. 미동의·비유입·상품 조회·체류와 JSON으로 읽을 수 없는 본문은 조회하지 않고 그대로 전달한다. 나머지 필드 검증과 400·415는 계속 operations-service가 맡으므로, 하류가 거절할 본문도 세 값이 맞으면 조회할 수 있다(집계되지는 않는다).
- 하류 전달값은 `X-Visit-Country` 헤더 하나다([계약](security-guide.md#7-3-쓰기-api-요청-제한-79)). 게이트웨이는 기능이 꺼져 있어도 모든 라우트에서 대소문자 변형과 중복을 포함해 외부가 보낸 같은 이름의 값을 모두 제거하고, 허용 목록(`Locale.getISOCountries()`)에 있는 ISO 3166-1 alpha-2 대문자 코드 하나만 전달한다. 방문자 주소 미확인, 조회 결과 없음·일시 실패, 허용 목록 밖 코드는 모두 헤더 없음, 즉 국가 미확인이다. 본문의 국가·IP 필드 거절과 기존 수집·요청 제한 결과는 유지한다.
- 헤더의 출처는 요청마다 증명하지 않고 배포 단위로 확인한다. operations-service는 기본적으로 이 헤더를 읽지 않고 미확인으로 센다. 읽는 조건은 [국가 집계 쓰기 경로](#국가-집계-쓰기-경로)가 정본이다. 읽더라도 직접 호출 값은 게이트웨이 값과 구분되지 않으므로 국가 값은 통계에만 쓰고 인증·인가·차단에는 쓰지 않는다.
- GeoIP 데이터는 배포 호스트가 읽기 전용으로 붙이는 MMDB 파일이고 게이트웨이 메모리에서만 조회한다. 원본 IP를 조회하려고 신뢰 경계 밖으로 전송하지 않는다. 파일이 없거나 읽을 수 없거나 손상·크기 초과·만료(빌드 후 45일)이거나 빌드 시각이 하루 넘게 앞서면 게이트웨이는 정상 기동하고 국가 미확인으로 둔다. 고정 표본 주소를 조회해 레코드는 있는데 국가 코드가 하나도 없는 파일도 쓰지 않으며, 표본에 레코드가 없는 좁은 대역 파일은 쓰되 WARN으로 알린다([검증 규칙](security-guide.md#7-3-쓰기-api-요청-제한-79)). 새 파일은 5분마다 확인해 재기동 없이 바꾸고, 새 파일이 불량이면 이전 파일을 만료까지 쓴다. 데이터 파일은 저장소에 넣지 않으며 공급자·라이선스·갱신 방법은 아직 정하지 않았다.
- 국가 집계에는 한국 날짜, 국가 구분, 유입 건수만 보관한다. 이벤트별 국가 기록을 만들지 않으며 기존 영수증에 국가를 추가하지 않는다. 국가 판정용 원본 IP, HMAC, GeoIP 조회 원문, 고객·세션 식별자는 하류 국가 전달값, 집계 저장소, 로그·추적, 어드민 응답에 포함하지 않는다. 게이트웨이는 판정한 국가 코드도 요청 단위로 로그에 남기지 않는다. 기존 요청 제한의 HMAC 처리에는 변화가 없다.
- 기존 `visit-analytics.enabled` 기본값 `false`를 유지한다. 게이트웨이 판정(`gateway.visit-country.enabled`, `GATEWAY_VISIT_COUNTRY_ENABLED`)과 국가 수집도 각각 기본 OFF다. 활성화 전에 신뢰 프록시 배포와 외부의 operations-service 직접 호출 차단, GeoIP 공급·갱신 방법과 이용 조건, 보존·삭제 기준, 접근 로그·추적의 원문 비저장을 확인한다. 국가 집계 보존은 기존 방문 집계의 400일을 넘지 않는다. 국가 집계 삭제는 기존 보존 작업(ShedLock 안) 끝에서 별도 트랜잭션으로 실행하고 실패해도 기존 삭제에 영향을 주지 않는다. `visit-analytics.country-retention.enabled`(`VISIT_ANALYTICS_COUNTRY_RETENTION_ENABLED`, 기본 false)가 켜졌을 때만 400일 기준으로 지우므로, 켜기 전에 운영 DDL(`visit_country_daily`)을 적용한다.

#### 국가 집계 쓰기 경로

- 쓰기 경로는 구현돼 있다. `visit-analytics.country-collection.enabled`(`VISIT_ANALYTICS_COUNTRY_COLLECTION_ENABLED`, 기본 false)가 기존 수집 플래그 `visit-analytics.enabled`와 함께 켜져 있을 때만 동작한다. 동의·봇·운영자 제외로 기록하지 않는 이벤트는 국가도 세지 않는다.
- 국가 입력은 게이트웨이가 싣는 `X-Visit-Country` 하나다. `visit-analytics.country-collection.gateway-header.enabled`(`VISIT_ANALYTICS_COUNTRY_GATEWAY_HEADER_ENABLED`, 기본 false)까지 켜졌고 동의·제외 조건을 통과한 `landing=true` `PAGE_VIEW`일 때만 읽는다. 꺼져 있으면 헤더가 있어도 **모든 유입을 미확인**으로 센다. 다른 국가 헤더(`X-Country-Code` 등)·IP·본문은 플래그와 무관하게 읽지 않는다.
- 헤더가 정확히 한 개이고 ISO 허용 목록(`Locale.getISOCountries()`)의 대문자 코드와 그대로 같을 때만 그 국가로 센다. 누락·2개 이상·소문자·목록 밖·빈값·쉼표 결합은 보정하지 않고 미확인으로 세며, 이벤트는 400 없이 정상 집계한다. 처리 계층도 같은 목록을 다시 적용한다. 헤더 값과 IP는 로그하지 않는다.
- 영수증으로 중복을 거른 뒤 `landing=true`인 `PAGE_VIEW`만 같은 트랜잭션에서 `visit_country_daily`의 한국 날짜·국가(미확인은 빈 문자열) 행에 1을 더한다. UTM·referrer 유무와 무관하게 세며, 국가 범주가 유한해 "기타" 상한을 두지 않는다. 플래그가 꺼져 있으면 국가 테이블에 접근하지 않는다.
- `country-collection`을 켜고 `country-retention`을 끈 조합은 기동을 거절한다(`visit-analytics.enabled`와 무관). 보존 삭제 없이 국가 행이 400일을 넘어 남는 것을 막는다.
- 켜는 순서:
  1. 외부가 보낸 `X-Visit-Country`를 항상 지우는 게이트웨이를 배포한다.
  2. operations-service를 배포한다. `gateway-header`는 끈 채로 둔다.
  3. 운영 DDL(`visit_country_daily`) 적용과 테이블 존재 확인 → `country-retention` → `country-collection` 순서로 켠다. DDL 없이 수집을 켜면 국가 쓰기가 실패해 같은 트랜잭션의 영수증·페이지·유입 경로 카운트까지 롤백되고 landing 요청이 500이 된다.
  4. 게이트웨이의 GeoIP 조회를 켠다.
  5. 배포된 게이트웨이가 외부의 `X-Visit-Country`를 지우는 버전인지, 외부에서 operations-service를 직접 호출할 수 없는지 확인한 뒤 `gateway-header`를 켠다. 출처는 요청마다 증명하지 않으므로 켠 뒤의 직접 호출 값은 게이트웨이 값과 구분되지 않는다. 국가 값은 통계에만 쓰고 인증·인가·차단에는 쓰지 않는다.
- 끄는 순서는 `gateway-header` → 게이트웨이 GeoIP → `country-collection`이다. `country-retention`은 남은 국가 행이 모두 지워질 때까지 켜 둔다. 먼저 끄면 이미 쌓인 행이 400일을 넘어 남는다. 긴급 차단은 `gateway-header`만 끄면 되고, 그 뒤 유입은 모두 미확인으로 센다. 헤더를 지우지 않는 이전 게이트웨이로 롤백할 때는 `gateway-header`를 먼저 끈다.
- 플래그 환경변수는 `VISIT_ANALYTICS_ENABLED` · `VISIT_ANALYTICS_COUNTRY_READ_ENABLED` · `VISIT_ANALYTICS_COUNTRY_RETENTION_ENABLED` · `VISIT_ANALYTICS_COUNTRY_COLLECTION_ENABLED` · `VISIT_ANALYTICS_COUNTRY_GATEWAY_HEADER_ENABLED`이고 `application.yml`·배포 compose·`backend/.env.example`에 모두 기본 false로 연결돼 있다. 비밀이 아니다.
- 모든 유입이 미확인인 동안에는 하루 한 행(`''`)에 landing 갱신이 몰린다. 초기 규모에서는 허용한다.

#### 미확인 행과 전체 유입 수

- 국가 수집은 활성 중 한 번 수락된 `PAGE_VIEW`의 `landing=true` 한 건을 같은 한국 날짜의 검증된 국가 또는 미확인 한 범주에 더한다. 이벤트 영수증, 기존 페이지 카운터, 국가 카운터는 같은 수집 트랜잭션에서 갱신한다. 기존 `summary.visits`는 같은 유입을 한 번만 센다.
- `operations.visit_country_daily`는 한국 날짜, 국가 코드, 유입 건수를 저장한다. 날짜·국가가 기본 키이며 미확인은 내부 빈 문자열로 하루에 한 행을 허용한다. 스키마는 코드 형식과 음수 건수를 거절하고, 조회에서 ISO 목록을 다시 검증한다. 목록 밖 값이 집계되어 있으면 읽기 오류로 처리한다.
- 집계 후 `countryCode: null`인 하나의 행을 `미확인`으로 표기한다. 미확인이 0건이면 이 행을 생략한다. 국가 집계를 끈 기간이나 기능 도입 전 기록은 소급 분류하지 않는다. 해당 유입은 기존 기간 전체의 `summary.visits`에만 남을 수 있다.
- `totalVisits`는 조회 기간의 국가별 집계 행을 모두 더한 값이며 미확인도 포함한다. 기존 `summary.visits`는 해당 기간 전체 유입 수를 계속 제공한다. 예를 들어 전체 유입이 100건이고 국가 집계가 시작된 뒤 `KR` 50건, 미확인 20건이 저장됐다면 `totalVisits`는 70이다. 두 값을 일치시키기 위해 차이 30건을 미확인 행에 더하지 않는다.

#### 어드민 공개 읽기 계약

- `visit-analytics.country-read.enabled=true`를 명시하면 국가 조회 핸들러를 등록한다. 기본값은 false다. 기존 수집 플래그와 별개이며 읽기 허용은 GeoIP와 수집을 시작하지 않는다. 출시 전 PostgreSQL 17의 새 테이블 DDL을 적용하고 읽기 허용 여부를 별도로 승인한다. 국가 집계의 보존·삭제 작업은 구현돼 있고(`visit-analytics.country-retention.enabled`, 기본 false) 활성화는 운영 DDL 적용과 별도 승인 뒤에 한다. 국가 수집(`visit-analytics.country-collection.enabled`, 기본 false)도 별도 승인 뒤에 활성화한다.
- `GET /api/v1/admin/analytics/countries?from=&to=`는 기존 어드민 BFF를 사용한다. `REPORT_READ` 권한을 가진 ADMIN·OWNER만 허용한다. 두 날짜는 필수이며 한국 날짜 양 끝을 포함해 최대 31일, 오늘을 포함한 기존 400일 조회 범위와 유효성 규칙을 따른다. 성공과 실패 모두 `Cache-Control: no-store`와 기존 응답 봉투를 사용한다. [오류 봉투 계약](api-design-guide.md#2-1-오류-봉투-계약)
- 성공 `200`의 `dataBody` 예시는 `{"totalVisits":70,"rows":[{"countryCode":"KR","visits":50},{"countryCode":null,"visits":20}]}`다. 0건 행은 생략한다. 확인된 국가 행은 유입 수 내림차순, 동률은 코드 오름차순이며 미확인 행은 마지막에 둔다. 행은 허용 국가 코드당 하나와 미확인 최대 하나다. 상위 N행으로 자르지 않아 행의 합이 `totalVisits`와 일치한다.
- 읽기가 정상 완료됐고 기간에 저장된 국가 집계가 없으면 `200`과 `{"totalVisits":0,"rows":[]}`를 반환한다. 이 응답으로 기존 전체 유입이 0이라고 판단하지 않는다. 수집을 끈 뒤에도 보존 기간 내 저장된 집계는 읽을 수 있다.
- 잘못된 기간은 `400 VISIT_ANALYTICS_101`, 인증 실패는 공통 `401`, 권한 부족은 `403 SECURITY_005`다. 읽기 경로가 꺼져 있을 때 인증된 어드민은 404를 받는다. 국가 집계 조회 트랜잭션은 5초 제한을 적용한다. 집계 저장소 읽기 실패·타임아웃은 `503 VISIT_ANALYTICS_004` 오류 봉투와 `dataBody: null`을 반환한다.

합성 PostgreSQL 시험에서 한국 날짜 양 끝·보존 범위, 합계와 정렬, 권한, 200 빈 결과와 503을 검증한다. 수집 시험은 단일 코드 집계, 누락·중복·형식 위반의 미확인 처리, 신뢰 플래그 OFF, 미동의·비유입·봇·운영자 제외, 재전송 중복 제거와 주소·HMAC 비저장을 검증하고, PostgreSQL 시험 한 건이 HTTP 수집부터 어드민 상품·국가 조회까지 잇는다. 후속 어드민 브라우저 시험은 기간 전환, 확인·미확인 행, 읽기 실패와 빈 결과, 같은 기간 재조회와 기존 요약의 표시를 검증한다.

`VisitCountryGatewayPostgresE2eTest`는 합성 MMDB를 읽는 게이트웨이의 실제 라우팅에서 시작한다. 동의한 유입 HTTP 요청이 operations-service에 도착해 테스트 PostgreSQL의 한국 날짜별 국가 집계와 관리자 HTTP 조회에서 KR 1건으로 보이는지 확인한다. 다른 국가로 판정되는 주소에서 같은 UUID를 재전송하고 미동의 신규 요청을 보낸 뒤에도 집계와 영수증이 그대로인지 확인한다. `backend/`에서 `./gradlew :service:operations-service:test --tests '*VisitCountryGatewayPostgresE2eTest'`로 실행한다. 게이트웨이는 테스트 클래스패스로 별도 JVM에서 실행되며 Redis 측정과 토큰 차단 조회에만 기존 테스트 스텁을 쓴다. PostgreSQL은 기존 Docker 조건을 따른다.
