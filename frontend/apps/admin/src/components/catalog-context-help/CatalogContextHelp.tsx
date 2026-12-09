const guides = {
  reorder: {
    title: '재주문 추천 업무 가이드',
    purpose:
      '상품 옵션별로 발주를 검토할 수량을 확인합니다. 추천을 확인하거나 설정을 저장해도 발주는 실행되지 않습니다.',
    action:
      '매니저는 추천과 설정을 조회할 수 있습니다. 대표 관리자는 추천 행의 재주문 설정에서 납기 (일)와 입고 예정 수량을 입력할 수 있습니다. 입고 예정 수량에는 이미 주문해 아직 받지 않은 수량을 적습니다.',
    result:
      '상단의 마지막 계산과 행의 추천 수량·확인할 점을 함께 봅니다. 설정 변경은 다음 정기 계산 후 새로 고침으로 확인합니다.',
    blocker:
      '첫 계산 전에는 추천 행이 없습니다. 계산 후 목록이 비어 있으면 상태 필터를 확인합니다. 납기가 필요한 행은 납기를 설정한 다음 계산 결과를 확인합니다.',
  },
  costList: {
    title: '원가 상품 선택 가이드',
    purpose: '대표 관리자가 상품 옵션별 매입 · 제작 원가와 포장 변동비를 관리합니다.',
    action: '상품명을 검색하고 상품을 선택합니다. 스토어에서 숨긴 상품도 선택할 수 있습니다.',
    result: '선택한 상품의 SKU 목록에서 해당 옵션의 원가 보기를 엽니다.',
    blocker: '검색 결과가 비어 있으면 상품 이름을 확인하거나 검색어를 지우고 다시 조회합니다.',
  },
  costDetail: {
    title: 'SKU 원가 업무 가이드',
    purpose: '대표 관리자가 선택한 SKU의 매입 · 제작 원가와 포장 변동비를 관리합니다.',
    action:
      '원가 보기를 엽니다. 원가 유형, 금액, 통화, 적용 시작과 변경 사유를 입력하고 원가 추가를 누릅니다. 변경할 때마다 새 행을 추가합니다.',
    result:
      '같은 SKU의 현재 원가에서 지금 적용되는 값을 보고 원가 이력에서 추가한 행을 확인합니다.',
    blocker:
      '미입력은 적용 중인 값이 없는 상태입니다. 0은 입력한 금액입니다. 원가 유형의 통화는 첫 등록 값으로 고정됩니다.',
  },
  sizeList: {
    title: '사이즈표 상품 선택 가이드',
    purpose:
      '상품별 치수표를 찾습니다. 매니저·스태프도 조회할 수 있으며 저장과 AI 초안 요청·적용은 대표 관리자 권한이 필요합니다.',
    action: '상품명을 검색하고 치수를 확인할 상품을 선택합니다.',
    result: '선택한 상품의 사이즈표 화면에서 템플릿과 치수를 확인합니다.',
    blocker:
      '상품 목록이 비어 있으면 검색어를 지우고 다시 조회합니다. 숨긴 상품도 선택할 수 있습니다.',
  },
  sizeDetail: {
    title: '상품 사이즈표 업무 가이드',
    purpose:
      '상품에 연결된 치수표를 확인합니다. 저장이나 템플릿 관리는 대표 관리자 권한이 필요합니다.',
    action:
      '템플릿을 고르면 측정 항목과 단위가 정해집니다. 관리 권한이 있으면 표에서 사이즈 이름과 치수를 입력하고 저장합니다. 템플릿을 바꾸면 치수는 지워지고 사이즈 이름은 남습니다.',
    result:
      '저장한 치수는 이 상품의 사이즈표 화면에서 다시 확인합니다. 공개 상품은 스토어 상품 상세의 사이즈 가이드에서 확인할 수 있습니다.',
    blocker:
      '사이즈표가 없으면 저장된 치수가 없는 상태입니다. 고를 템플릿이 없으면 대표 관리자가 템플릿 관리에서 먼저 준비합니다.',
  },
};

export function CatalogContextHelp({ screen }: { screen: keyof typeof guides }) {
  const { title, purpose, action, result, blocker } = guides[screen];
  const sections = [
    ['화면의 용도', purpose],
    ['해야 할 일', action],
    ['결과 확인 위치', result],
    ['자주 막히는 상황', blocker],
  ];

  return (
    <details className="rounded-md border border-border px-4 py-3 text-sm">
      <summary className="w-fit cursor-pointer font-medium">{title}</summary>
      <dl className="mt-3 space-y-3">
        {sections.map(([label, description]) => (
          <div key={label}>
            <dt className="font-medium">{label}</dt>
            <dd className="mt-0.5 max-w-prose text-muted-fg">{description}</dd>
          </div>
        ))}
      </dl>
    </details>
  );
}
