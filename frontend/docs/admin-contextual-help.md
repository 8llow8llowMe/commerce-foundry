# 어드민 화면 도움말과 업무별 가이드 (#1411)

상단 **도움말**은 현재 화면부터 연다. 업무별 가이드 검색은 메뉴명과 업무 별칭을 찾으며 실제 메뉴로 이동한다.
도착한 화면에서 안내를 선택해 시작한다. 첫 사용 안내의 시작 체크리스트는 홈에서 확인하고 샘플 주문 연습은
기존 `/practice`에서 연다. 배포 파일이 등록된 뒤 매뉴얼 다운로드를 연결한다.

## 화면과 검색 항목 등록

1. 메뉴 링크는 `AdminShell`의 실제 메뉴 경로와 이름을 사용한다. [화면 메타데이터](../apps/admin/src/lib/tour/guide-index.ts)의
   `SCREEN_GUIDES`에 별칭을 추가한다. 예를 들어 `'/orders': { keywords: ['송장', '출고'] }`가 있으면
   운영자는 **송장**을 검색해 **주문 목록**을 열 수 있다. 임의 리소스 ID나 외부 주소를 검색 링크로 조립하지 않는다.
2. 현재 화면 설명은 [기존 화면 도움말](../apps/admin/src/lib/tour/tours.ts)에 등록한다. 용도와 FAQ는 기존
   `summary`와 `faq`를 사용한다. 검색 메타데이터의 `actions`와 `result`는 현재 화면의 해야 할 일과
   결과 확인 위치를 보강한다. 네 항목은 용도, 해야 할 일, 결과 확인 위치, 자주 막히는 상황 순으로 표시한다.
   내용이 없는 항목은 숨긴다. 상세 변형은 실제 경로와 유효 식별자 형태를 확인한 뒤
   명시적으로 매핑한다. 메뉴 강조용 접두사 매칭은 도움말에서 사용하지 않는다.
3. 검색 링크와 화면 안내는 기존 메뉴·화면의 읽기 권한과 역할 제한을 따른다. 확인되지 않은 역할에는 권한이 필요한
   안내를 표시하지 않는다. 선택 기능만 플래그가 필요하면 `FEATURE_GUIDES`에 고정 키와 실제 메뉴 경로를 등록한다.
   예를 들어 `legalDraftGeneration`은 기존 AI 초안 항목만 가리며 기본 약관 메뉴에는 영향이 없다. 선택 기능의
   직접 실행은 해당 화면의 기존 권한·활성 조건을 따른다.

## 업무 투어 등록과 배포

- 신규 업무 투어는 `Tour.manualOnly: true`로 등록한다. 예시인 `store-navigation-v1`은 메뉴 편집 화면에서
  서버에 처음 등록할 메뉴 편집 안내로 다루며 운영자가 선택해 시작한다. 첫 콘솔 안내와 나머지 기존 자동 화면 안내는 계속 동작한다.
- FE 투어 ID `<guideKey>-v<guideVersion>`은 [서버 키·버전](../apps/admin/src/lib/tour/onboarding-api.ts)으로
  분리된다. `store-navigation-v1`은 `store-navigation` / `1`이다. 키는 소문자·숫자·하이픈을 사용하고
  소문자로 시작하며 최대 64자다. 버전은 1 이상의 정수다. 이름이나 검색어만 고칠 때는 키와 버전을 유지한다.
- 계정에 기록할 투어는 #1412에서 `operations.onboarding.guides`에 합의한 키와 버전을 먼저 등록한다.
  배포 전 `GET /api/v1/admin/onboarding/me`의 `tours`를 FE 목록과 대조한다. 같은 키와 같은 버전이 확인된 뒤에만
  기존 PATCH로 시작·완료·건너뜀·다시 보기를 기록한다. 전체 다시 보기도 이 번들이 지원하는 정확한 버전만 초기화한다. 미등록·불일치·읽기 실패에서는 브라우저 안내를 사용할 수 있다.
  [서버 설정](../../backend/service/operations-service/src/main/resources/application.yml) · [#1412](https://github.com/8llow8llowMe/commerce-foundry/issues/1412)
- 새 투어 앵커는 [실행기](../apps/admin/src/components/tour/TourRunner.tsx)에 맞춰 `data-tour`로 지정한다.
  빈 목록처럼 없을 수 있는 요소는 `optional: true`로 표시한다. API 호출이나 저장 버튼 자동 클릭은 추가하지 않는다.
  열람은 진행 상태를 바꾸지 않으며, 투어 진행·완료는 [시작 체크리스트](../apps/admin/src/components/onboarding/StartChecklist.tsx)의 실제 업무 완료와 구분된다.

권한 또는 플래그가 꺼진 경로, 유사 상세 경로, 검색 빈 결과, 좁은 화면의 Tab·Esc와 안내 종료 후
도움말 버튼 초점 복귀를 확인한다. 영역별 가이드의 문안·추가 투어와 PDF 배포는 담당 영역에서 연결한다.
