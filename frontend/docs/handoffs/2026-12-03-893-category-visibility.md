# #893 국내 스토어 빈 카테고리 노출 재개 인계

## 작업 위치와 상태

- 전용 워크트리 `D:/ProjectWorkSpace/commerce-foundry-wt/893-sellable-category-visibility`
- 브랜치 `feature/fe/893-sellable-category-visibility`, 기능 커밋 `12b5a068df119923ba84f97977c8067221c0a646`, 기준 `develop@a6ca0655f441c8cf83806bbc6fccbefa7531251d`
- 기능 구현과 대상 검증을 마쳤다. 전체 FE 테스트의 수정 후 통과와 PR CI 확인은 남았다. 이 브랜치는 WIP 인계이며 PR 게시·이슈 갱신·머지는 감독이 맡는다.

## 완료한 동작

- #998의 공개 가용성 API를 국문 국내 화면에서 `market=KR`로 익명 호출한다. 정상 응답의 명시적 `false`만 게시 내비·홈·SHOP 진입점에 반영한다. 오류·누락·영문 국제 스토어에는 기존 노출 규칙을 적용한다.
- 비대상 하위 링크와 SHOP 직접 링크/북마크의 카테고리 제목·선택·정렬·상품 조회를 유지한다. 홈의 국문 `/ko/shop` 별칭에도 같은 규칙을 적용한다.
- 기존 브랜드 내비/공개 트리 규칙, 일반·외부 링크, 장바구니 합계와 공용 의존성/락파일을 보존했다. FE·최종 독립 검토에서 확인한 누락 자손과 국내 별칭 테스트를 추가했다.

## 검증 결과

- `pnpm install --frozen-lockfile`, 전체 `pnpm lint`, `pnpm format:check`, `pnpm typecheck --concurrency=1`(6/6) 통과. 이후 수정은 테스트 fixture에 한정했고 최종 fixture 대상 Prettier도 통과했다.
- `pnpm build --concurrency=1`로 스토어프론트와 어드민 프로덕션 빌드 2/2 통과. 격리된 합성 게이트웨이와 standalone 스토어프론트에서 KR 필터, 영문 유지, 누락·503 시 폴백, 홈·내비, 직접 링크와 선택 상태를 확인했다.
- 최초 전체 `pnpm test --maxWorkers=2 --reporter=dot`는 3674건 통과, 4건 실패 및 워커 시작 오류 2건이었다. 실패 원인은 테스트 훅에 모의 호출 함수가 반환되어 정리 훅으로 등록된 점과, 외부 링크 표본이 기존 안전 정책에 따라 거절되는 예약 도메인을 사용한 점이었다.
- 두 시험 fixture를 수정하고 #893 회귀 5파일 및 워커 시작 오류가 난 어드민 2파일을 재실행했다. 7파일 75건 통과, 실패 0건.
- 수정 후 전체 Vitest 재실행과 GitHub CI는 미실행이다. 로컬 로그는 `%TEMP%/cf893-vitest.log`, `cf893-targeted-final.log`, `cf893-build.log`, `cf893-storefront-ssr-retry.log`에 있다.

## 재개 명령

```powershell
git fetch origin
git status --short --branch
git log -2 --oneline
Set-Location frontend
pnpm install --frozen-lockfile
pnpm lint
pnpm format:check
pnpm typecheck --concurrency=1
pnpm test --maxWorkers=2 --reporter=dot
pnpm build --concurrency=1
```

전체 테스트에서 Windows의 워커 시작 오류가 반복되면 실패 파일을 확인한 후 낮은 동시성으로 다시 실행한다. 공개 구매가 허용된 시장 범위가 바뀌면 해당 시장의 응답 계약부터 확인한다. PR 게시 전 공유 의존성 변경의 최신 develop 반영 여부와 전체 검증 결과를 감독과 대조한다.