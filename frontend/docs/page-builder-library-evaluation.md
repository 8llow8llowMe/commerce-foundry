# 페이지 빌더 라이브러리 비교 (#75)

#74 초안 계약으로 운영자 편집을 검증한다면 **기존 dnd-kit과 공용 UI를 쓰는 제한형 직접 편집기**를 첫 후보로 권고한다.
같은 문서 트리를 편집하고 저장할 수 있어 데이터 변환 범위가 가장 작다. **Puck**은 중첩 블록 삽입·이동과 속성 패널이
운영자 작업을 줄이는지 확인할 두 번째 후보이며, **GrapesJS**는 자체 프로젝트 모델과 React 블록 사이의 통합 비용이 가장 크다.
이 권고는 도입 전 판단 자료다. #75의 빌더 착수 범위와 시점은 1·2단계 운영 피드백을 검토한 뒤 결정한다.
[#75 페이지 빌더](https://github.com/8llow8llowMe/commerce-foundry/issues/75) · [#74 계약](../../backend/docs/page-document-guide.md)

## 비교 기준과 결론

| 후보 | App Router와 React 블록 | #74에 저장하는 방법 | 버전·라이선스 및 판단 |
|------|------------------------|---------------------|-----------------------|
| 직접 구현 + dnd-kit | 어드민 Client Component에 센서와 조작 버튼을 붙이고, 캔버스와 서버 렌더러가 React 블록을 공유한다. 그룹 간 이동과 편집 패널은 앱에서 구현한다. | v1 트리의 배열·칸 수·내용을 직접 편집한다. 드래그 식별자와 선택 상태는 편집 세션에 둔다. | 기존 `@dnd-kit/core` 6.3.1, `sortable` 10.0.0, `utilities` 3.2.2 (MIT). 첫 검증 후보. [저장소 catalog](../pnpm-workspace.yaml) · [npm 메타데이터](https://registry.npmjs.org/@dnd-kit/core/6.3.1) |
| Puck | `<Puck>`은 클라이언트에 두고, 등록한 React 컴포넌트를 캔버스에서 사용한다. `<Render>`의 RSC 지원은 서버 호환 config가 필요하다. | `content[]` → 블록, `props` → 칸 수·내용, 그룹의 `slot` 배열 → `children`으로 명시적으로 변환한다. 불러오기는 역변환한다. | `@puckeditor/core` 0.24.2 (MIT), React peer 18/19. 태그의 Next 예제는 Next `^16.4.6`, React·DOM `^19.2.1`을 선언한다. 현재 고정 조합의 런타임 검증은 남아 있다. [npm 메타데이터](https://registry.npmjs.org/@puckeditor%2fcore/0.24.2) · [태그의 Next 예제](https://github.com/puckeditor/puck/blob/v0.24.2/recipes/next/package.json) |
| GrapesJS | DOM과 iframe을 사용하는 편집기를 클라이언트에서 초기화한다. 공식 React 래퍼는 편집기 주변 UI와 상태를 React로 구성한다. 캔버스는 GrapesJS 컴포넌트 모델을 사용하므로 실제 공용 React 블록을 붙이려면 별도 통합이 필요하다. | 허용한 모델 타입·traits·자식에서 v1 필드만 읽고, 저장 문서에서 편집 프로젝트를 다시 구성하는 양방향 의미 변환이 필요하다. | 코어 `grapesjs` 0.23.9 (BSD-3-Clause). 래퍼 `@grapesjs/react` 2.0.0 (MIT)은 코어 `^0.22.5`를 요구해 0.23.9와 범위가 겹치지 않는다. 래퍼 문서의 Next 환경은 15다. [코어 npm](https://registry.npmjs.org/grapesjs/0.23.9) · [래퍼 npm](https://registry.npmjs.org/@grapesjs%2freact/2.0.0) · [래퍼 README](https://github.com/GrapesJS/react/blob/main/packages/grapesjs-react/README.md) |

배포 시 MIT와 BSD-3-Clause의 저작권·라이선스 고지를 보존하고, GrapesJS 코어에는 BSD의 비보증 문구와 재배포 조건을 적용한다.
[dnd-kit 6.3.1 라이선스](https://github.com/clauderic/dnd-kit/blob/e9215e820798459ae036896fce7fd9a6fe855772/LICENSE) · [Puck 0.24.2 라이선스](https://github.com/puckeditor/puck/blob/v0.24.2/LICENSE) · [GrapesJS 0.23.9 라이선스](https://github.com/GrapesJS/grapesjs/blob/v0.23.9/packages/core/LICENSE) · [GrapesJS React 2.0.0 라이선스](https://github.com/GrapesJS/react/blob/a26371c41ed00af92e99d08a7205ff560b391c1d/packages/grapesjs-react/LICENSE)

현재 프런트엔드는 Next 16.4.5와 React·DOM 19.3.1을 고정한다. 편집기는 어드민의 Client Component에 두고,
브라우저 전용 초기화가 필요한 경우 그 경계 안에서 `next/dynamic`의 `ssr: false`를 사용한다. 후속 공개 경로
`/pages/{slug}`는 편집기 런타임이나 CSS 의존성 없이 v1을 읽는 서버 컴포넌트를 둔다. 타입별 렌더러는 공용 React 블록에
허용된 값을 넘기고, 미지원 **블록**은 공개 읽기에서 건너뛴다. 미지원 **문서 버전**의 읽기는 그 버전에 맞는 렌더러가
준비될 때까지 명시적으로 처리한다. 쓰기 검증은 계속 미지원 블록과 미지원 문서 버전을 거부한다.
[저장소 catalog](../pnpm-workspace.yaml) · [Next App Router lazy loading](https://nextjs.org/docs/app/guides/lazy-loading) · [Puck RSC](https://puckeditor.com/docs/editor/data-and-rendering/server-components)


현재 `@cf/ui`는 `Button`, `TextField`, `Checkbox`와 `tokens.css` 같은 공용 기반을 제공하며, `ProductCard`는
스토어프론트의 링크와 언어 컨텍스트를 사용하는 앱 컴포넌트다. 후속 구현에서 #74 문서 렌더러와 페이지 블록 등록을 추가하고,
각 앱이 데이터를 조회·매핑해 공유할 표시 블록의 props를 구성한다.
[공용 UI exports](../packages/ui/src/index.ts) · [토큰 exports](../packages/ui/package.json) · [스토어프론트 ProductCard](../apps/storefront/src/components/product/ProductCard.tsx)

- **직접 구현**은 기존 전시 편집기의 키보드 센서·스크린리더 안내·이동 버튼과 메뉴 트리의 중첩 편집 경험을 재사용할 수 있다.
  블록 등록, 속성 폼, 중첩 경계, 미리보기와 포커스 관리는 앱의 구현 범위다.
  [전시 편집기](../apps/admin/src/components/display/DisplayManager.tsx) · [메뉴 트리](../apps/admin/src/components/store/StoreNavigationTree.tsx) · [dnd-kit 접근성 가이드](https://github.com/dnd-kit/docs/blob/3cf8f8e6ac8ed776b34499a4ee2c65a6acd76d6c/guides/accessibility.md)
- **Puck**은 중첩 슬롯과 속성 입력을 제공한다. 저장할 때 `root`·`props.id` 같은 편집 메타데이터를 빼고, 제목과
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
  v1에 표현할 수 없다. 독립 배치가 필요한 경우 스키마 합의가 선행된다. 드래그로 바뀌는 값은 배열 순서나 허용된 칸 수다.
  루트 `blocks`는 비어 있어도 되며, 그룹에는 하위 블록이 하나 이상 있어야 한다.
  [#74 v1 스키마](../../backend/docs/page-document-guide.md#문서-스키마-1)
- **블록과 스타일**은 v1의 `group`, `text`, `product`, `look`에 한정한다. #75가 요청하는 히어로·스토리·디테일·이미지·영상·여백 등
  추가 블록은 계약 확장 대상이다. 블록이 #57 디자인 제약을 적용한다. 글자 크기는 명세의 다섯 단계, 제목은 최대 두 줄,
  모서리는 0으로 고정하며 그림자·그라데이션·둥근 카드 설정은 입력 폼에 두지 않는다. 임의 좌표·URL·스타일·HTML 대신
  텍스트와 허용된 `bold`·`italic` 서식, 상품·룩 선택을 제공한다. 텍스트는 React 텍스트 노드와 정해진 서식
  컴포넌트로 그린다. v1은 `italic`을 저장할 수 있고, 편집 화면과 렌더러에서는 한 단어만 기울이거나 색으로 강조하는
  표현을 막는 #57 규칙을 적용한다. 미리보기의 브랜드 토큰과 편집 조작부의 중립 토큰은 각각의 경계에 적용한다.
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
  저장하는 경우에도 `expectedVersion`은 최신 초안의 버전이다. 게시, 서버 복원, 고객 공개 조회와 공개 시 참조 재검증은 후속 계약이다.
  [#74 이력 API](../../backend/docs/page-document-guide.md#관리자-버전-이력-api)

## 증거와 후속 검증

[Vitest 비교](../apps/admin/src/lib/page-builder/library-contract.evaluation.test.tsx)는 굵게·기울임을 담은 텍스트,
JavaScript 안전 정수 범위를 넘는 상품·룩 ID, PC·모바일 칸 수를 가진 합성 문서를 사용한다. 그룹 하나의 하위 슬롯에서
기존 dnd-kit의 `arrayMove`로 형제 블록을 재정렬한 뒤, 직접 편집 모델과 Puck 형식을 왕복한 모델이 바이트 단위로 같은
`documentJson`과 PUT 본문을 만든다. GrapesJS 형식의 합성 프로젝트를 원문으로 넣으면 루트 필드가 맞지 않는다.
빈 루트 문서의 허용과 빈 그룹, 미지원 필드·블록·서식, 임의 스타일·HTML, 숫자형 ID와 범위 밖 span의 거부를 검증한다. UTF-8 65,536/65,537바이트,
이력 원문과 저장 버전의 구분도 확인한다. 공용 `Button`은 React 서버 정적 마크업에서 폼을 제출하지 않는 이동 버튼으로 그려진다.

합성 모델과 마크업을 확인한 Vitest 비교 14건과 저장소의 기존 Java `PageDocumentDomainTest` 34건이 통과했다. 이 비교 문서의 합성 입력을
실제 API에 보내는 통합 테스트, Puck·GrapesJS 실행, 브라우저 편집과 브레이크포인트, 키보드·보조 기술 동작은 확인 대상에 남는다.
[기존 Java 도메인 테스트](../../backend/service/product-service/src/test/java/com/commercefoundry/domainlayer/pagedocument/PageDocumentDomainTest.java)

1. 운영자 흐름에서 블록 삽입·삭제·중첩·이동, 두 종류의 칸 수 변경, 저장·재조회, 이력 읽기와 409 충돌 처리를 확인한다.
   마지막 자식을 옮기거나 삭제할 때는 해당 동작을 막거나 빈 그룹도 함께 제거하는 정책을 정하고 저장까지 확인한다.
   서버 렌더러와 미리보기의 1440·768·390px 너비에서 가로 스크롤과 #57 제한을 함께 점검한다. 합성 문서의 굵게·기울임은
   저장 계약의 서식 단위를 확인하며, 한 단어 강조 제한은 편집 화면과 렌더러에서 직접 검증한다.
2. 드래그 가능 항목은 키보드로 이동·취소할 수 있게 하고 결과를 스크린리더로 알리며 이동·취소 후 포커스를 복구한다.
   WCAG 2.2의 2.5.7은 포인터로도 드래그 없이 같은 작업을 완료할 수 있어야 하므로 위·아래와 그룹 간 이동을
   클릭하거나 터치할 수 있는 버튼이나 메뉴로 제공한다. Puck 0.24.2의 캔버스와 아웃라인의 기본 정렬 센서는 포인터 입력만 등록하므로
   앱이 제공하는 대안과 포커스·안내를 별도로 확인한다. GrapesJS 키맵도 이 전체 흐름을 보장하지 않는다.
   [WCAG 2.5.7](https://www.w3.org/WAI/WCAG22/Understanding/dragging-movements) · [Puck 캔버스 센서](https://github.com/puckeditor/puck/blob/v0.24.2/packages/core/lib/dnd/use-sensors.ts#L47-L80) · [Puck 아웃라인 센서](https://github.com/puckeditor/puck/blob/v0.24.2/packages/core/components/LayerTree/components/outline-dnd-provider/index.tsx#L34-L53) · [GrapesJS Keymaps](https://grapesjs.com/docs/api/keymaps.html)
3. 운영자 관찰을 바탕으로 직접 구현의 속성 폼·그룹 조작과 Puck의 문서 변환·화면 제약 비용을 비교한다. 판단이 끝나면
   #75가 제시한 라이브러리 선정·렌더러와 어드민 편집 화면 범위를 나누고, 별도 배치·추가 블록·공개 작업은 #74 후속 계약과 맞춘다.
