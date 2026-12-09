# 페이지 빌더 라이브러리 비교와 선정 (#75)

**현재 #74 스키마 1 편집 경로는 제품 코드가 소유하는 제한형 그리드와 기존 dnd-kit을 사용한다.**
#1117에서는 이 조합을 첫 검증 후보로 권고했다. #1132는 개발 전용 App Router 경로에서 12열 그리드,
PC·모바일 칸 수, 포인터·키보드 재정렬과 v1 JSON 출력을 검증했다. 이후 같은 편집 모델이
실제 관리자 초안 경로에 연결됐다. 문서 배열을 직접 편집하고 같은 #74 원문을 공개 렌더러가 읽으므로
편집기 프로젝트 모델로 왕복 변환할 필요가 없다. 그리드와 #57 디자인 제약도 각 앱이 계속 책임진다.
[#75 페이지 빌더](https://github.com/8llow8llowMe/commerce-foundry/issues/75) · [#1117 후보 비교](https://github.com/8llow8llowMe/commerce-foundry/pull/1117) · [#1132 개발 검증](https://github.com/8llow8llowMe/commerce-foundry/pull/1132) · [#74 계약](../../backend/docs/page-document-guide.md)

이 선정은 현재 구현의 기술 선택을 기록한다. 운영 출시 여부와 시점은 v1.0 스토어 오픈 뒤
1·2단계(#71·#73) 운영 피드백과 출시 게이트를 검토해 결정한다.

## 비교 기준과 결론

| 후보 | App Router와 React 블록 | #74에 저장하는 방법 | 버전·라이선스 및 판단 |
|------|------------------------|---------------------|-----------------------|
| 직접 구현 + dnd-kit | 어드민 Client Component가 센서와 조작 버튼을 소유한다. 어드민 미리보기와 공개 서버 렌더러는 v1과 배치 규칙을 공유하고 각각의 React 컴포넌트로 그린다. | v1 트리의 배열·칸 수·내용을 직접 편집한다. 드래그 식별자와 선택 상태는 편집 세션에 둔다. | 기존 `@dnd-kit/core` 6.3.1, `sortable` 10.0.0, `utilities` 3.2.2 (MIT). 현재 v1 구현에 사용. [저장소 catalog](../pnpm-workspace.yaml) · [npm 메타데이터](https://registry.npmjs.org/@dnd-kit/core/6.3.1) |
| Puck | `<Puck>`은 클라이언트에 두고, 등록한 React 컴포넌트를 캔버스에서 사용한다. `<Render>`의 RSC 지원은 서버 호환 config가 필요하다. | `content[]` → 블록, `props` → 칸 수·내용, 그룹의 `slot` 배열 → `children`으로 명시적으로 변환한다. 불러오기는 역변환한다. | `@puckeditor/core` 0.24.2 (MIT), React peer 18/19. 태그의 Next 예제는 Next `^16.4.6`, React·DOM `^19.2.1`을 선언한다. 이 예제는 현재 Next 16.4.5의 런타임 검증 근거가 아니다. [npm 메타데이터](https://registry.npmjs.org/@puckeditor%2fcore/0.24.2) · [태그의 Next 예제](https://github.com/puckeditor/puck/blob/v0.24.2/recipes/next/package.json) |
| GrapesJS | DOM과 iframe을 사용하는 편집기를 클라이언트에서 초기화한다. 공식 React 래퍼는 편집기 주변 UI와 상태를 React로 구성한다. 캔버스는 GrapesJS 컴포넌트 모델을 사용하므로 실제 공용 React 블록을 붙이려면 별도 통합이 필요하다. | 허용한 모델 타입·traits·자식에서 v1 필드만 읽고, 저장 문서에서 편집 프로젝트를 다시 구성하는 양방향 의미 변환이 필요하다. | 코어 `grapesjs` 0.23.9 (BSD-3-Clause). 래퍼 `@grapesjs/react` 2.0.0 (MIT)은 코어 `^0.22.5`를 요구해 0.23.9와 범위가 겹치지 않는다. 래퍼 문서의 Next 환경은 15이며 현재 Next 16.4.5에서의 실행은 확인하지 않았다. [코어 npm](https://registry.npmjs.org/grapesjs/0.23.9) · [래퍼 npm](https://registry.npmjs.org/@grapesjs%2freact/2.0.0) · [래퍼 README](https://github.com/GrapesJS/react/blob/a26371c41ed00af92e99d08a7205ff560b391c1d/packages/grapesjs-react/README.md) |

배포 시 MIT와 BSD-3-Clause의 저작권·라이선스 고지를 보존하고, GrapesJS 코어에는 BSD의 비보증 문구와 재배포 조건을 적용한다.
[dnd-kit 6.3.1 라이선스](https://github.com/clauderic/dnd-kit/blob/e9215e820798459ae036896fce7fd9a6fe855772/LICENSE) · [Puck 0.24.2 라이선스](https://github.com/puckeditor/puck/blob/v0.24.2/LICENSE) · [GrapesJS 0.23.9 라이선스](https://github.com/GrapesJS/grapesjs/blob/v0.23.9/packages/core/LICENSE) · [GrapesJS React 2.0.0 라이선스](https://github.com/GrapesJS/react/blob/a26371c41ed00af92e99d08a7205ff560b391c1d/packages/grapesjs-react/LICENSE)

현재 프런트엔드는 Next 16.4.5와 React·DOM 19.3.1을 고정한다.
관리자 `/displays/pages/{pageId}`는 Client Component인 `GridPublicationEditor`를 연다.
dnd-kit의 `DndContext`와 `SortableContext`는 최상위 블록 순서를 바꾼다. PC·모바일 칸 수는
편집기에서 별도로 고른다. 어드민은 `@cf/ui` 버튼과 중립 토큰, 네이티브 입력을 사용한다.
[관리자 진입 경로](../apps/admin/src/app/%28console%29/displays/pages/%5BpageId%5D/page.tsx) · [편집기](../apps/admin/src/app/grid-preview-prototype/GridPreviewPrototype.tsx) · [공용 UI exports](../packages/ui/src/index.ts)

공개 `/pages/{slug}`의 서버 컴포넌트는 #74 게시 원문을 익명으로 읽는다. v1 블록을 파싱하고
공개 상품·룩 참조를 해석한 뒤 스토어프론트 소유의 `PageDocumentBlocksGrid`로 그린다.
공개 렌더러는 편집기 런타임이나 CSS를 요구하지 않는다. 알 수 없는 블록은 표시에서 생략하고,
미지원 문서 버전은 빈 블록으로 처리해 색인하지 않는다. 쓰기 검증은 미지원 블록과 버전을 거부한다.
공개 서버 경로는 `STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED=true`에서 열린다.
[스토어프론트 서버 경로](../apps/storefront/src/app/%5Blocale%5D/pages/%5Bslug%5D/page.tsx) · [공개 렌더러의 운영 게이트](page-builder-public-renderer.md)

다른 편집기를 검증할 때도 브라우저 초기화는 어드민 Client Component에 둔다. Puck의 서버 렌더링은
RSC용 export와 서버 호환 설정을 별도로 사용할 수 있다. 현재 공개 렌더러를 교체할 근거는 검증하지 않았다.
[Next App Router lazy loading](https://nextjs.org/docs/app/guides/lazy-loading) · [Puck RSC 가이드 v0.24.2](https://github.com/puckeditor/puck/blob/v0.24.2/apps/docs/pages/docs/editor/data-and-rendering/server-components.mdx)

- **직접 구현**은 기존 전시 편집기의 키보드 센서·스크린리더 안내·이동 버튼과 메뉴 트리의 중첩 편집 경험을 재사용할 수 있다.
  블록 등록, 속성 폼, 중첩 경계, 미리보기와 포커스 관리는 앱의 구현 범위다.
  [전시 편집기](../apps/admin/src/components/display/DisplayManager.tsx) · [메뉴 트리](../apps/admin/src/components/store/StoreNavigationTree.tsx) · [dnd-kit 접근성 가이드](https://github.com/dnd-kit/docs/blob/3cf8f8e6ac8ed776b34499a4ee2c65a6acd76d6c/guides/accessibility.md)
- **Puck**은 중첩 슬롯과 속성 입력을 제공한다. v1으로 변환할 때 Puck 루트 데이터 `root`와 편집 식별자 `props.id`를 제외하고, 제목과
  버전은 API 요청의 별도 필드에 둔다. 리치 텍스트 기본 사용례는 HTML을 다루므로 `runs` 전용 필드를 사용하거나
  굵게·기울임만 명시적으로 변환해야 한다. 브라우저에서 편집·삽입 후 다시 불러오기와 디자인 제한을 확인하면 후보의 이점을 판단할 수 있다.
  [Puck Data](https://puckeditor.com/docs/api-reference/data-model/data) · [Slot](https://puckeditor.com/docs/editor/api-reference/fields/slot) · [Richtext](https://puckeditor.com/docs/editor/api-reference/fields/richtext)
- **GrapesJS**의 `getProjectData()`는 에셋·스타일·페이지와 자체 컴포넌트 트리를 반환한다. 프로젝트나 HTML/CSS 내보내기 대신,
  4개 전용 컴포넌트 타입을 등록하고 트리·칸 수·텍스트 `runs`·참조 문자열의 의미를 매핑해야 한다. 자동·로컬 저장,
  임의 CSS·HTML 입력, 자유 위치 조작을 제어하고 저장 문서만으로 편집기를 재구성할 수 있어야 한다. JSX 입력 역시
  GrapesJS 컴포넌트 정의로 파싱된다. 초기 설정의 `pages[].component` 축약은 프로젝트 저장 시
  `pages[].frames[].component`의 래퍼 트리로 표현된다.
  [GrapesJS 페이지 모델](https://github.com/GrapesJS/grapesjs/blob/v0.23.9/packages/core/src/pages/model/Page.ts#L62-L79) · [GrapesJS Storage](https://grapesjs.com/docs/modules/Storage.html) · [Components](https://grapesjs.com/docs/modules/Components.html#jsx-syntax)

## #74 계약으로 한정한 편집 범위

- **레이아웃**은 `group`의 `children`을 포함해 각 배열의 공통 순서와 블록당 `desktopSpan`, `mobileSpan`으로 표현한다.
  두 값은 각각 12열의 1–12 정수다. PC·모바일 미리보기는 같은 트리를 두 폭에서 그리며, 기기별 독립 순서·행·시작 열은
  v1에 표현할 수 없다. 독립 배치가 필요한 경우 스키마 합의가 선행된다. 현재 드래그는 최상위 배열 순서를 바꾸며 칸 수는 선택 입력에서 바꾼다.
  루트 `blocks`는 비어 있어도 되며, 그룹에는 하위 블록이 하나 이상 있어야 한다.
  [#74 v1 스키마](../../backend/docs/page-document-guide.md#문서-스키마-1)
- **블록과 스타일**은 v1의 `group`, `text`, `product`, `look`에 한정한다. #75가 요청하는 히어로·스토리·디테일·이미지·영상·여백 등
  추가 블록은 계약 확장 대상이다. 블록이 #57 디자인 제약을 적용한다. 글자 크기는 명세의 다섯 단계, 제목은 최대 두 줄,
  모서리는 0으로 고정하며 그림자·그라데이션·둥근 카드 설정은 입력 폼에 두지 않는다. 편집 입력은
  텍스트와 상품·룩 선택을 제공한다. 문구를 바꿀 때 구간의 기존 `bold`·`italic` 표시는 유지되며, 각 서식을 명시적으로 바꿀 수 있다.
  텍스트는 React 텍스트 노드와 정해진 서식
  컴포넌트로 그린다. 어드민 미리보기는 중립 토큰을 사용하고 저장된 기울임 표시를 미리 보여 준다. 공개 렌더러는
  스토어프론트 토큰을 사용하며, #57에 따라 두 단어 이상인 연속 기울임 구간을 표시한다.
  [#57 디자인](https://github.com/8llow8llowMe/commerce-foundry/issues/57) · [스타일 규칙](styling-theme.md#2-1-디자인-금지-목록-57-5-118)
- **저장**은 어드민 BFF를 통해 생성 시 `POST /api/v1/admin/pages`로 `{ slug, title, documentJson }`을 보내고,
  갱신 시 `PUT /api/v1/admin/pages/{pageId}`로 `{ expectedVersion, title, documentJson }`을 보낸다.
  `documentJson`에 v1 JSON 문자열을 넣는다. 최대 65,536 UTF-8 바이트는 이 문자열 원문 기준이다. 서버는 전체
  블록 60개, 깊이 4단계, 텍스트·참조 제한과 참조 존재 여부도 확인한다. 페이지·상품·룩 ID는 문자열로 유지하며,
  제목과 작업자 등의 메타데이터는 문서 트리 밖에 둔다. 쓰기는 `CATALOG_MANAGE`, 읽기는 `CATALOG_READ`와
  `CATALOG_MANAGE`가 필요하다. `409 PAGE_DOCUMENT_021`이면 최신 초안을 재조회하고 편집 내용은 운영자가 대조한 뒤 저장한다.
  [#74 초안 API](../../backend/docs/page-document-guide.md#관리자-초안-api) · [프런트엔드 BFF](architecture.md#2-요청-흐름-bff)
- **이력**은 `GET .../{pageId}/versions`에서 메타데이터를 읽고 `GET .../{pageId}/versions/{version}`에서 당시 원문을 읽는다.
  선택한 버전과 마지막에 읽거나 저장한 최신 초안의 `version`을 따로 유지한다. 과거 내용을 편집 입력으로 가져와 새 초안을
  저장하는 경우에도 `expectedVersion`은 최신 초안의 버전이다. 별도의 게시·복원 계약에서는 게시 이력을
  새 초안으로 복원해도 공개본은 마지막 게시 원문을 유지한다. 공개 고객 조회는 명시적 재게시 뒤 바뀐다.
  [#74 이력 API](../../backend/docs/page-document-guide.md#관리자-버전-이력-api) · [게시와 초안 복원](../../backend/docs/page-document-guide.md#관리자-게시-이력과-초안-복원)

## 검증 근거와 남은 조건

[Vitest 비교](../apps/admin/src/lib/page-builder/library-contract.evaluation.test.tsx)는 굵게·기울임을 담은 텍스트,
JavaScript 안전 정수 범위를 넘는 상품·룩 ID, PC·모바일 칸 수를 가진 합성 문서를 사용한다. 그룹 하나의 하위 슬롯에서
기존 dnd-kit의 `arrayMove`로 형제 블록을 재정렬한 뒤, 직접 편집 모델과 Puck 형식을 왕복한 모델이 바이트 단위로 같은
`documentJson`과 PUT 본문을 만든다. GrapesJS 형식의 합성 프로젝트를 원문으로 넣으면 루트 필드가 맞지 않는다.
빈 루트 문서의 허용과 빈 그룹, 미지원 필드·블록·서식, 임의 스타일·HTML, 숫자형 ID와 범위 밖 span의 거부를 검증한다. UTF-8 65,536/65,537바이트,
이력 원문과 저장 버전의 구분도 확인한다. 공용 `Button`은 React 서버 정적 마크업에서 폼을 제출하지 않는 이동 버튼으로 그려진다.

#1117에서 합성 모델과 마크업의 Vitest 비교 14건, 기존 Java `PageDocumentDomainTest` 34건을 확인했다.
Puck 슬롯과 GrapesJS 프로젝트는 후보의 구조를 모사한 입력이다. 두 후보의 에디터를 설치해서 현재 앱에서 실행한 증거는 없다.
[#1117 발행 기록](https://github.com/8llow8llowMe/commerce-foundry/pull/1117) · [기존 Java 도메인 테스트](../../backend/service/product-service/src/test/java/com/commercefoundry/domainlayer/pagedocument/PageDocumentDomainTest.java)

- #1132는 합성 미리보기의 1440·768·390px, 포인터·키보드 재정렬과 v1 원문을 확인했다. 이후 초안–렌더러 시험은
  실제 키를 이용한 블록 추가·이동·취소, 저장·재조회와 같은 원문의 서버 렌더링을 확인했다.
  [#1132](https://github.com/8llow8llowMe/commerce-foundry/pull/1132) · [초안–렌더러 시험](../browser-tests/grid-draft-renderer-contract.test.mjs)
- #1396은 합성 Next/BFF 환경에서 지원 블록과 PC·모바일 배치를 저장하고 게시 전 미노출과 게시 후 국·영문 읽기를 확인했다.
  #1316은 공개 경로의 1440·768·390px, 가로 넘침, 미지원 블록 생략과 금지 스타일을 검증했다.
  [게시 왕복 시험](../browser-tests/page-builder-operator-publish-workflow.test.mjs) · [공개 반응형 시험](../browser-tests/public-page-grid-responsive-contract.test.mjs)

운영 활성화, 공개 목록·메뉴·사이트맵 연결과 실제 보조 기술 검증은 후속이다. 키보드 조작과
화면의 라이브 알림 검증은 실제 스크린리더 검증과 구분한다. 드래그 없는 이동 버튼을 제공하며
그룹 간 이동이나 추가 블록·독립 배치를 도입할 때는 #74 저장 계약과 조작 대안을 함께 검토한다.
관리형 이미지·영상은 자산 소유권과 게시·회수 정책이 선행된다.
[WCAG 2.5.7](https://www.w3.org/WAI/WCAG22/Understanding/dragging-movements) · [관리형 미디어 계약 제안](page-builder-managed-media-contract.md)

후보를 다시 비교할 때는 운영자 관찰을 바탕으로 Puck 슬롯의 양방향 변환과 GrapesJS 모델 매핑을 실제 앱에서
검증한다. Puck 0.24.2의 캔버스와 아웃라인 기본 센서는 포인터 입력을 등록한다. 중첩 이동의 키보드·포인터 대안,
포커스 복귀와 읽기 안내는 후보별 기본 센서나 키맵과 별도로 확인한다.
[Puck 캔버스 센서](https://github.com/puckeditor/puck/blob/v0.24.2/packages/core/lib/dnd/use-sensors.ts#L47-L80) · [Puck 아웃라인 센서](https://github.com/puckeditor/puck/blob/v0.24.2/packages/core/components/LayerTree/components/outline-dnd-provider/index.tsx#L34-L53) · [GrapesJS Keymaps](https://grapesjs.com/docs/api/keymaps.html)
