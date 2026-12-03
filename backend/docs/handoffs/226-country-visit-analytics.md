# #226 국가별 방문 집계 설계 인계

검토 기반은 `origin/develop@a6ca0655f441c8cf83806bbc6fccbefa7531251d`입니다. #135에는 신뢰 프록시·Vault 키·실환경 버킷 확인이 남아 있고, #226의 방문 분석 문서에는 GeoIP 공급·갱신 방식이 정해져 있지 않습니다.

## 경계와 수집 단위

- 국가 판정 후보는 #135 게이트웨이가 신뢰 프록시 경로에서 출처를 확인한 클라이언트 주소입니다. 기존 `ClientIpResolver.resolve`는 버킷 계산을 위해 소켓 피어로 돌아갈 수 있으므로 별도의 출처 판정 결과가 필요합니다. 프록시 피어 폴백·미신뢰 헤더·사설 주소·판정 실패는 국가를 확정하지 않습니다. `ClientSubjectResolver`의 HMAC과 IPv6 버킷 계약을 유지합니다.
- GeoIP는 승인된 로컬 읽기 전용 공급원을 게이트웨이 프로세스 안에서 조회하는 방식이 후보입니다. 원본 주소는 조회 인자로만 사용하고 DB, 캐시, 로그, 트레이스, 하류, 외부 공급자에 기록·전송하지 않습니다. 기본 비활성 및 데이터 파일 없음·검증 실패 상태에서는 국가 정보를 생성하지 않고 기존 분석 처리를 유지합니다.
- 실제 판정은 기존 분석 수집이 허용된 `PAGE_VIEW` 가운데 `consent=true`와 `landing=true`인 합성/정상 요청으로 제한합니다. 현재 게이트웨이 필터는 분석 본문 의미를 판정하지 않습니다. 구현 전에 본문 제한과 단일 읽기·재전달, 운영자·봇 제외 조건을 어느 계층에서 보장할지 확정합니다. 기존 수집 본문, 게이트웨이 제한, 오류/204 처리에 대한 회귀가 필요합니다.
- 하류에 전달할 정보는 서버가 판정한 국가 코드 하나입니다. 내부 헤더를 사용할 경우 외부 입력의 모든 값과 중복·대소문자 변형을 항상 제거한 뒤 게이트웨이가 계산한 값만 넣습니다. operations 분석 수집 경로가 게이트웨이에서만 접근 가능한 배포 경계를 확인합니다. HMAC 모양 검증만으로 송신자가 증명되지 않습니다.

## 집계와 조회 제안

- 기존 operations 영수증을 최초 삽입한 트랜잭션에서만 서울 날짜·국가 코드별 방문 합계를 올립니다. 동의 없는 요청과 비유입 페이지·상품 상세 조회·체류 이벤트는 국가 카운트를 올리지 않습니다. 국가 미확정은 기존 전체 집계에만 남기고 국가 합계에는 포함하지 않습니다. 국가별 합계는 동의한 첫 페이지 방문 가운데 판정된 방문이며 고유 방문자 수가 아닙니다.
- 기존 7일 영수증 및 400일 집계 보존과 정리를 재사용합니다. 신규 일별 집계 테이블의 후보 열은 `visit_day`, `country_code`, `landing_count`입니다. 관리 계약 후보는 기존 `REPORT_READ` 및 ADMIN·OWNER 제한, 서울 기준 양끝 포함 최대 31일의 `GET /api/v1/admin/analytics/countries?from=…&to=…`, `{countryCode, visits}` 목록입니다. 코드는 ISO 3166-1 alpha-2 목록으로 검증하고 조회수 내림차순·코드 오름차순으로 정렬합니다.
- 운영 파일의 배포 담당, 데이터 공급원과 사용 조건, 체크섬/형식 검증, 교체 주기와 오류 시 정책을 정한 뒤 실제 공급 어댑터를 구현합니다. 운영 활성화와 신규 테이블 DDL 적용은 별도 승인·절차를 따릅니다.

## 구현 소유 경로 후보

| 단계 | 소유 범위 | 독립 조건 |
| --- | --- | --- |
| 게이트웨이 선행 | `backend/cloud/api-gateway/src/main/java/com/commercefoundry/apigateway/ratelimit/ClientSubjectHeaderFilter.java` 또는 방문 분석 전용 제거 필터, 대응 `ClientSubjectHeaderTest.java`와 `ClientSubjectHeaderDisabledTest.java` | 헤더 이름과 신뢰 경계, operations 집계 계약을 한 번에 확정합니다. 외부값 제거만 먼저 구현하지 않습니다. |
| operations 집계 계약 | `backend/service/operations-service/src/{main,test}/java/com/commercefoundry/domainlayer/visitanalytics/**` | 외부 헤더를 읽지 않는 합성 입력으로 집계·조회 계약을 독립 검증할 수 있습니다. 실제 수신 연결·관리 응답 게시에는 신뢰 경계, 지표 의미 및 공용 계약/DDL 소유 조율이 필요합니다. |
| 로컬 공급·실제 경계 연결 | 게이트웨이 방문 전용 어댑터와 #135 `ClientIpResolver.java` 출처 결과, operations 방문 분석의 수신 어댑터 | 로컬 공급 데이터 형식·갱신 및 동의 판정 지점을 확정해야 합니다. gateway/operations 공용 설정과 보안 계약 문서의 편집을 사전 조율합니다. |
| 프론트엔드 | #227의 어드민 방문 분석 기간·국가 표·지도 | 확정된 관리자 응답으로 별도 연결합니다. |

## 합성 검증 계획

- 게이트웨이에서 국가 헤더 위조·중복·대소문자, 비활성, 프록시 주소 폴백, 로컬 데이터 없음·오류를 확인합니다. 운영 조달 데이터 대신 로컬 합성 테스트 더블를 사용해 예상 국가 코드만 전달되는지 확인하고 원본 IP 전달·저장·로그·외부 호출을 검사합니다.
- operations에서 동의·첫 페이지·기존 운영자/봇 제외, UUID 재전송과 동시 처리, 모르는 국가, 서울 날짜 경계, ADMIN·OWNER/REPORT_READ, 기간 조회·결과 정렬 및 7/400일 경계를 H2와 PostgreSQL 합성 테스트로 검증합니다. PostgreSQL 검증은 운영 DDL 초안과 합성 환경에서 수행합니다.
## 진행과 미결정

- 완료 범위는 #135 해석·전달 경계와 #226의 동의·멱등성·보존 대조, architect·보안 독립 검토, 로컬 공급 후보와 파일 소유 범위 정리입니다.
- 설계 결정이 남은 범위는 내부 전달 방식과 헤더 이름, gateway에서 operations까지 송신자 신뢰 증명, 주소 출처를 나타내는 API, 동의·첫 유입을 확인할 계층과 시점, 국가 코드·미판정 처리·관리자 조회 계약입니다. 이 경계와 집계 계약을 함께 확정합니다. `X-Visit-Country`는 검토 이름이며 예약하거나 적용하지 않았습니다.
- #135의 신뢰 프록시, 공유 HMAC 키, 게이트웨이 단독 수신 경로를 배포 전에 확인해야 합니다. 프록시 폴백 주소로 추정하면 국가가 왜곡됩니다. 기존에는 IP 원문을 보관하지 않아 과거 방문을 소급 분류할 수 없습니다.
- 코드·엔티티·DDL·운영 설정 변경, GeoIP 조달, 서버 실행, 운영 수집은 미실행입니다. 이 커밋은 WIP 설계 인계입니다.

## 로컬 공급 및 갱신 선택지

| 선택지 | 사용 조건과 트레이드오프 |
| --- | --- |
| 배포 시 버전 고정 로컬 파일 | 승인된 파일을 읽기 전용으로 함께 배포합니다. 버전·체크섬·라이선스 검증과 롤백이 단순합니다. 갱신하려면 검증 후 재배포해야 합니다. |
| 별도 공급 작업과 읽기 전용 마운트 | 승인된 파일만 별도 작업이 배포하고, 게이트웨이는 검증된 새 파일을 원자적으로 교체하거나 재기동 시 다시 읽습니다. 갱신 주기, 실패 시 마지막 검증본의 사용 기한, 만료 판정과 교체 중 처리 규칙이 추가로 필요합니다. |
| 공급원 비활성 | 결정을 마칠 때까지 기존 방문 분석과 HMAC을 유지하고 국가값을 생성하지 않습니다. 합성 테스트용 더블로 읽기와 실패 경계는 검증할 수 있습니다. |

두 로컬 공급 방식 모두 운영 공급원·데이터 형식·사용 조건·담당자·갱신 주기·만료 기준을 확정한 뒤 적용합니다. 파일 없음·검증 오류·만료 또는 국가 미판정이면 국가 분류만 생략하는 것이 제안입니다. 요청별 외부 IP 조회와 IP 원문 저장·기록·하류 전달은 범위에서 제외합니다.

## 실행한 검증과 재개

- 성공했던 확인은 `git diff --check`, 기준 SHA와 워크트리 경로 확인, 기존 게이트웨이 및 operations 계약 읽기 검토입니다. 이번 배정에서 실행한 애플리케이션 테스트나 빌드는 없으며 실행 실패도 없습니다.
- #227에서 검증한 H2 및 프론트엔드 흐름은 기존 상품 집계 증거입니다. 신규 국가 집계와 PostgreSQL DDL, 운영 네트워크 경계 및 실제 공급 데이터로의 검증은 미실행입니다.
- 재개할 때 전용 워크트리에서 먼저 원격 이력과 공용 파일 소유를 확인합니다.

```powershell
git -c core.longpaths=true fetch origin develop feature/be/226-country-visit-analytics
git -c core.longpaths=true status --short --branch
git -c core.longpaths=true log --oneline --left-right origin/develop...HEAD
git -c core.longpaths=true diff --check origin/develop...HEAD
```

- 계약과 소유 범위를 합의해 구현한 뒤 `backend`에서 다음 대상을 검증합니다. 공용 모듈 전체 검사는 다른 세션의 Gradle 실행 순서를 조율한 뒤 수행합니다.

```powershell
.\gradlew.bat :cloud:api-gateway:test --tests '*ClientSubjectHeader*Test' --tests '*ClientIpResolverTest'
.\gradlew.bat :service:operations-service:test --tests '*VisitAnalyticsFlowTest' --tests '*VisitAnalyticsPostgresTest'
```
