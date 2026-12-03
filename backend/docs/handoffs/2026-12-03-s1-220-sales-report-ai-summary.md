# #220 저장 매출 리포트 AI 요약 인계

작업 브랜치는 `feature/be/220-sales-report-ai-summary`, 워크트리는 `D:/ProjectWorkSpace/commerce-foundry-wt/220-sales-report-ai-summary`다. 작업 기준은 `a6ca0655f441c8cf83806bbc6fccbefa7531251d`다. 2026-12-03 16:30 KST 종료에 맞춘 WIP이며 검증을 마무리한 후 감독에게 게시를 인계한다.

## 구현 범위

- `SALES_REPORT` 성공 커밋 후 전용 플래그가 켜져 있으면 별도 `SALES_REPORT_AI_SUMMARY` 작업을 등록한다. 확정 부모 행을 잠그고 종료된 자식까지 같은 키로 확인해 중복을 막는다. 부모 보고서와 알림은 AI 결과와 독립적이다.
- 자식은 부모 작업과 정확히 일치하는 저장 v1·v2 스냅숏에서 통화별 집계 사실을 고른다. 모델은 허용된 사실 ID 3~5개만 선택하고 서버가 원·센트 문구를 생성한다. 현재 기록 누락은 건너뛰고 이전 집계가 불확실하면 비교 후보를 제외한다.
- 기존 `REPORT_READ` 상세에만 선택적 `aiSummary.lines`를 추가한다. 조회는 모델을 부르지 않고 부모와 자식 결과의 소속 및 저장 수치에 맞는 문구를 다시 확인한다. 가드 OFF에서도 이전 요약을 읽는다. 공용 Jobs 화면, 결제·주문 상태, 저장 합계, CSV, AI 코어·원장 및 운영 DDL은 수정 범위 밖이다.
- 운영 속성 `operations.sales-report.ai-summary-enabled`의 기본값은 OFF다. 실제 운영 값 및 모델은 변경하지 않았다. 기존 어드민 화면 표시는 #221 후속이다.

## 검증 기록

- 최종 작업 트리의 `git diff --check`, 29개 코드·시험·문서 경로 및 UTF-8 인코딩 점검을 통과했다.
- 16:06:39 KST에 매출 리포트·공용 워커·ArchUnit 대상 Gradle을 시작했다. `compileJava`와 `classes` 단계 뒤 `compileTestJava`를 실행하던 중 16:22:31에 마감 정리를 위해 중단했다. 테스트 결과와 최종 HEAD 컴파일은 미확인이다.
- 신규 H2의 동시 등록·종료 후 재전달·성공/롤백 이벤트, Claude 루프백의 계량 정산 시험은 작성했으며 실행 결과는 아직 없다. 모듈 전체 `check`, PostgreSQL, 실제 모델·운영 환경은 미실행이다.
- 독립 보안·데이터·헥사고날·최종 리뷰를 수행했다. 권한, 저장 문구 재검증과 금액의 산식 일치, 기본 OFF 리스너 가드 수정은 반영했다. 남은 데이터·계층 검토는 아래에 기록했다.

## 재개 순서

1. 지정 워크트리에서 `git -c core.longpaths=true status --short --branch`와 `git -c core.longpaths=true log -1 --format=%B`를 확인한다. 최신 `origin/develop`을 fetch해 merge-tree와 공용 경로 겹침을 확인한다. 이미 게시한 커밋 이력은 보존한다.
2. 다른 operations/공용 Gradle 실행 차례를 확인한 뒤 `backend/`에서 대상 검증을 실행한다.

   ```powershell
   .\gradlew.bat :service:operations-service:test --tests 'com.commercefoundry.domainlayer.salesreport.*' --tests '*OperationsServiceArchitectureTest' --tests '*JobWorkerFlowTest' --tests '*JobWorkerFacadeTest' --no-build-cache --max-workers=2 --console=plain
   ```

3. 같은 슬롯에서 모듈 전체 검증을 실시하고 로컬 PostgreSQL 미실행이 있으면 CI에서 확인한다.

   ```powershell
   .\gradlew.bat :service:operations-service:cleanTest :service:operations-service:check --no-build-cache --max-workers=2 --console=plain
   ```

4. 정합성·보안·헥사고날 및 최종 diff 리뷰의 지적을 처리하고 한 기능 PR 본문과 전체 결과, 정확한 새 HEAD를 감독에게 인계한다. PR에서 API 계약 변경에 대한 프런트엔드 검토를 요청한다.

## 제한과 열린 항목

- 기본 처리에서는 부모 커밋과 자식 등록 사이에 프로세스가 끊기면 기존 리포트만 남는다. 자동 백필은 없다. 자식 작업 행을 삭제하면 같은 키의 중복 방지 근거가 없어지며, 성공 부모 행이 없으면 상세 요약을 생략한다.
- 호출 전 예약·예산 오류는 외부 발신을 차단한다. 응답 후 원장 정산 오류는 기존 로컬 계량의 기록·예약 회수 정책을 따르며 요약 작업으로 전파되지 않는다. 공용 원장 계약 확장은 별도 범위다.
- 성공 자식 조회의 종류·시스템 요청·종료 상태·null 결과 필터와 실제 쿼리를 H2 또는 PostgreSQL에서 검증한다. PostgreSQL에서는 활성 키가 종료된 뒤 대기 중인 트랜잭션이 기존 자식을 보는지 확인한다.
- 활성 시 AFTER_COMMIT 콜백의 부모 잠금 대기 상한과 타임아웃 후 부모 성공·알림 유지를 추가 확인한다. 기본 OFF는 리스너 빈 등록 단계에서 막는다. 다른 컨텍스트에 반환하는 내부 작업 결과 JSON을 도메인 결과 타입으로 감싸는 범위도 계층 리뷰에서 남았다. 운영 활성화는 기존 AI 공급자·원장 준비와 별도 승인에 따른다.

## 17시 재개 기록

- 2026-12-03 KST 기준 로컬·원격 WIP는 `66859e62facfafaa0fb5073e8bc95822cdb3f026`에서 일치했다. 최신 `origin/develop` `2734de3043e5be5b26622168a379ea69e7ce3062`와의 재개 전 merge-tree에는 충돌이 없었다.
- 부모 행의 잠금은 Hibernate가 PostgreSQL에 `NOWAIT`로 전달하는 JPA 힌트 0을 사용한다. 활성 경합에서 부모 트랜잭션은 이미 커밋되어 있고, 후속 등록 트랜잭션은 실패하면 롤백되며 이벤트 경계에서 기존 리포트와 알림의 성공을 유지한다. Spring 등록 트랜잭션의 5초 타임아웃은 커넥션 획득 제한을 뜻하지 않는다.
- PostgreSQL 17 회귀에는 별도 부모 행 잠금에서 SQLSTATE `55P03`, 부모 결과의 보존, 자식·outbox 미생성 및 잠금 해제 뒤 재전달의 단건 유지, 성공 시스템 작업 결과의 종류·키·상태·결과 필터와 최대 ID 선택을 추가했다. H2 동시 진입은 커밋 이벤트를 발행하도록 바꿨다.
- 17:14:08에 시작한 범위 한정 Gradle에서 `compileJava`, `compileTestJava`, `testClasses`를 통과했다. 최종 PostgreSQL 시험의 SQLSTATE 단언·outbox 변경은 컴파일에 반영되지 않았다. `test` 실행 중 17:24:46에 인계를 위해 중단해 대상 시험 완료 결과와 최종 파일 컴파일은 미확인이다. `git diff --check` 및 스테이징된 경로 검사를 통과했다.
- 실제 PostgreSQL과 모듈 전체 검증은 미실행이다. 호스트에서 Docker CLI와 psql을 찾지 못했고 전체 Gradle 슬롯은 #19 S4가 우선이다. CI에서는 PostgreSQL 17의 동일 부모 경합과 성공 결과 필터를 확인한다. 내부 작업 결과를 도메인 결과 타입으로 감싸는 계층 리뷰는 남아 있다.
- 작업 브랜치의 기존 공개 이력을 보존한다. 이번 후속 커밋은 감독이 원격 선두를 재확인한 후 일반 push하고 필요시 CI를 시작할 수 있다.
