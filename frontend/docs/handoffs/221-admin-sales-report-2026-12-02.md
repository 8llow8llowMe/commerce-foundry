# #221 저장 매출 리포트 CSV 인계

## 범위와 명세

- 기준은 `origin/develop@4d9da28acb6249c18f24cd9ff16f778e17fa967e`다. #941·#948·#955·#958의 목록, 생성, 정산 조회, 기간 비교 차트를 사용한다.
- 기존 상세 응답에서 정의와 기간을 검증한 v1 스냅숏에만 CSV 버튼을 표시한다. 이미 조회한 데이터로 브라우저에서 파일을 만들어 별도 조회·저장 요청 없이 내려받는다.
- CSV에는 기간·정의·누락과 잘림, 통화별 합계·직전 비교·배송 범위·상품·카테고리·결제수단을 담는다. 금액은 KRW 원·USD 센트의 저장값을 쓴다. 비어 있는 값은 공란이며 문자열의 인용부호와 수식 시작 문자를 처리한다.
- #220의 정기 `REPORT_READY`는 매출 상세, 수동 작업 완료 알림은 작업 상세로 이동한다. 기존 작업 화면은 저장 목록 첫 페이지의 동일 작업 ID가 한 건일 때 상세 링크를 제공한다. 수동 생성 결과를 확정적으로 찾으려면 서버의 작업-리포트 조회 계약이 필요하다.
- #219의 정산 화면은 기존 조회 조각이다. AI 요약, 일별 시계열, 입금 예정일·실제 입금 상태 표현, 대사 처리 UI는 이번 CSV 조각의 검증 대상이 아니다.

## 작업 위치와 원본

- 작업 브랜치는 `feature/fe/221-admin-settlement-report-ui-resume-1202`이며 로컬 경로는 `D:/ProjectWorkSpace/commerce-foundry-wt/221-fe-resume-1202`다. 체크아웃은 `frontend/` 범위로 구성했다.
- `D:/ProjectWorkSpace/commerce-foundry-wt/221-admin-settlement-report-ui@836bb4b0`의 미추적 파일 6개는 현행 생성·조회 코드와 중복되어 가져오지 않았다. #225 공용 홈 파일과 계약 파일은 작업 범위에 포함하지 않았다.

## 검증 결과와 남은 명령

- 변경 TS/TSX 3개에 Prettier 3.9.10을 실행했다. `git diff --check`와 Node 26의 직렬화 단독 검증을 통과했다. 단독 검증은 BOM, 부호와 USD 최소 단위, null, 수식 문자와 따옴표, 집계 잘림을 확인했다.
- CSV 다운로드 경로·네트워크 추가 호출 없음·지원하지 않는 버전을 다루는 Vitest 회귀 케이스를 추가했다. 시간 제한과 새 경로의 패키지 연결 지연 때문에 Vitest 완료 결과, 전체 lint·format 검사·typecheck·test·build 및 브라우저 다운로드 확인은 확보하지 못했다.
- 검증이 끝나면 이 인계 파일을 최종 PR 범위에서 제거하고, 실제 결과를 PR 본문에 반영한다.

```powershell
git switch feature/fe/221-admin-settlement-report-ui-resume-1202
Set-Location frontend
pnpm install --frozen-lockfile
pnpm exec vitest run apps/admin/src/components/sales-report apps/admin/src/components/settlement apps/admin/src/lib/notification
pnpm lint
pnpm format:check
pnpm typecheck
pnpm test
pnpm build
```
