import Link from 'next/link';
import { canAccessPath, permissionsOf, type OperatorRole } from '@/lib/auth/permissions';

export function ShippingPolicyHelp({
  scope,
  role,
}: {
  scope: 'domestic' | 'international';
  role: OperatorRole | null;
}) {
  const canSave = role === 'ADMIN' || role === 'OWNER';
  const canOpenOrders = canAccessPath(permissionsOf(role) ?? [], '/orders', role);
  const domestic = scope === 'domestic';

  return (
    <details className="rounded-md border border-border px-4 py-3 text-sm">
      <summary className="w-fit cursor-pointer font-medium">배송비 정책 도움말</summary>
      <dl className="mt-3 space-y-3">
        <div>
          <dt className="font-medium">적용 범위</dt>
          <dd className="text-muted-fg">
            {domestic
              ? '배송지 국가가 한국(KR)이면 국내 정책이 적용됩니다. 주문 통화와 정책 통화가 같아야 합니다.'
              : '배송지가 한국 이외의 국가이고, 해외 배송 기능이 켜져 있으며 해당 국가가 정책의 국가 그룹에 있어야 합니다. 주문 통화와 정책 통화가 같아야 합니다. 이 화면에서 정책을 준비할 수 있으며 해외 배송 기능은 배포 설정에서 별도로 관리합니다.'}
          </dd>
        </div>
        <div>
          <dt className="font-medium">{canSave ? '금액 입력' : '금액 확인'}</dt>
          <dd className="text-muted-fg">
            {canSave &&
              '첫 저장 때 정책 통화를 고릅니다. KRW는 원 단위 정수, USD는 달러 단위로 소수 둘째 자리까지 입력합니다. '}
            {canSave &&
              (domestic
                ? '기본 배송비를 입력하고 필요한 경우 무료배송 기준과 도서산간 구간을 추가합니다. '
                : '기본료를 입력한 뒤 국가 그룹 이름과 국가 코드, 무게 구간 요금을 하나 이상 입력합니다. ')}
            무료배송 기준은 배송비를 뺀 할인 후 상품 합계에 적용됩니다. 기준을 비우면 무료배송
            기준을 적용하지 않습니다.
          </dd>
        </div>
        <div>
          <dt className="font-medium">{domestic ? '도서산간' : '국가 그룹과 무게 요금'}</dt>
          <dd className="text-muted-fg">
            {domestic
              ? '도서산간은 시작·끝 5자리 우편번호를 포함합니다. 무료배송 기준을 충족하면 기본 배송비가 면제됩니다. 구간끼리 겹칠 수 없고 해당 구간의 추가금은 여전히 붙습니다.'
              : '국가 그룹에는 배송할 국가의 두 글자 코드(예: US, CA)를 쉼표로 구분해 사용합니다. 한국(KR)은 국내 정책을 쓰고, 같은 국가는 한 그룹에만 둡니다. 주문 무게(g) 이상인 가장 작은 최대 무게 구간의 요금이 기본료에 더해집니다. 최대 구간을 넘는 무게는 배송 대상에서 제외되며 무료배송 기준을 충족하면 기본료와 무게 요금이 면제됩니다.'}
          </dd>
          {!domestic && (
            <dd className="mt-1 text-muted-fg">
              해외 배송 기능이 켜져 있으면 저장한 관세 안내가 영문 스토어 상품 상세에 표시됩니다.
            </dd>
          )}
        </div>
        <div>
          <dt className="font-medium">권한과 결과 확인</dt>
          <dd className="text-muted-fg">
            {canSave
              ? '대표 관리자는 입력을 확인한 뒤 폼 아래 저장을 눌러 반영할 수 있습니다. ‘저장했습니다.’ 메시지와 화면 위 마지막 저장 시각을 확인하세요. '
              : '현재 역할에서는 정책을 조회할 수 있습니다. 첫 설정과 변경 저장은 대표 관리자에게 요청하세요. '}
            {domestic
              ? '폼 아래 변경 이력에서 국내 정책이 바뀐 내용을 확인할 수 있습니다. 홈 시작 체크리스트는 실제 국내 정책 저장 기록을 기준으로 갱신됩니다.'
              : '해외 정책의 현재 값은 이 화면을 다시 열어 확인할 수 있습니다.'}
          </dd>
        </div>
        {canOpenOrders && (
          <div>
            <dt className="font-medium">송장과 배송 상태</dt>
            <dd className="text-muted-fg">
              <Link href="/orders" className="text-fg underline underline-offset-4">
                주문 목록
              </Link>
              에서 주문 상세를 열면 현재 상태와 상태 이력을 볼 수 있습니다. 송장은 출고 권한이 있는
              운영자가 상품 준비중 주문에서 등록합니다. 택배사와 송장 번호는 등록 직후 결과에서
              확인할 수 있습니다.
            </dd>
          </div>
        )}
      </dl>
    </details>
  );
}
