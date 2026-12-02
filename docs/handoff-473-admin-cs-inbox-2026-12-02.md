# #473 어드민 상담 이력 후속 인계

- 기준 브랜치와 커밋은 `origin/develop`의 `4d9da28ac`다. 작업 브랜치는 `feature/fe/473-admin-cs-inbox-resume-1202`이며, 작업 위치는 `D:/ProjectWorkSpace/commerce-foundry-wt/473-admin-cs-inbox-resume-1202`다.
- 원본 `D:/ProjectWorkSpace/commerce-foundry-wt/473-admin-cs-inbox`의 HEAD는 `836bb4b0`이다. 미추적 상담 관련 14개 파일을 대조했다. #927과 #936이 같은 목록·상세·수락·답장·종료를 이미 제공해 원본 파일을 이식하지 않았다.

## 구현 범위

- 관리자 메시지 GET의 마지막 페이지에 도달하면 화면에 보이는 온라인 탭에서 10초마다 이어 읽는다. 연결이 돌아오거나 탭이 다시 보이면 기존 커서부터 재개한다. 밀린 페이지는 1초 간격으로 순차 복구하고, 메시지 순번으로 중복을 제거한다.
- 상세·메시지 화면의 운영자 ID와 현재 어드민 쿠키를 BFF에서 대조한다. 토큰은 서버에서만 읽고, 운영자 헤더는 게이트웨이로 전달하지 않는다. 기존 무헤더 GET은 호환한다.
- 401·403·404 시 상세와 대화 이력을 지우고 자동 조회를 멈춘다. BFF가 계정 불일치를 확인한 경우에는 이전 계정의 답장 작성 화면도 제거한다. 429 시 서버 대기 시간 또는 기본 대기 시간이 지난 뒤 운영자가 직접 조회를 재개할 수 있다.

## 검증과 다음 작업

- 설계, FE 및 최종 읽기 전용 검토를 진행했다. 높음 이상 지적은 없었다. 429 뒤 자동 재시도와 명시적으로 계정이 바뀌었을 때 이전 답장 초안이 보이는 지적을 반영했다. 기존 수락 POST가 운영자 헤더를 보내지 않아 계정 전환 직후 새 계정으로 수락할 수 있는 경합은 후속 확인 사항이다.
- 잠금 파일 설치 중 첫 `pnpm lint`, `pnpm typecheck`, `pnpm test`, `pnpm build`, `pnpm exec prettier`는 각 실행 파일 링크가 준비되기 전에 실패했다. 대상 Vitest 재시도도 실행 파일을 찾지 못해 테스트를 수행하지 못했다. 잠금 파일에 고정된 Prettier를 직접 호출해 변경 경로를 포맷했고 스테이징 diff 검사를 통과했다. 전체 FE 검사와 실제 백엔드 연동은 미검증이다.
- 다음 세션은 `frontend/`에서 `pnpm install --frozen-lockfile`, `pnpm exec vitest run apps/admin/src/components/support/ConversationDetailScreen.test.tsx apps/admin/src/app/api/[...path]/route.test.ts apps/admin/src/lib/support/conversations.test.ts`를 실행한다. 이어 `pnpm format:check`, `pnpm lint`, `pnpm typecheck`, `pnpm test`, `pnpm build`를 확인한 뒤 감독에게 PR을 넘긴다.
- 관리자 실시간 스트림, 서버 대기 시간 필터, AI 요약, 품질 피드백은 별도 계약 확인이 필요하다. 기존 `CS_HANDOFF` 알림 링크는 상담 상세를 가리킨다.
