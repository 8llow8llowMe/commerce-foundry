import Link from 'next/link';
import {
  lowStockFlags,
  lowStockOptionLabel,
  lowStockThresholdSource,
  type LowStockItem,
} from '@/lib/stock/low';

const count = new Intl.NumberFormat('ko-KR');

/** 행의 "기준 바꾸기" 버튼 아이디 — 패널을 닫으면 이 버튼으로 포커스를 돌려준다 */
export const lowStockPolicyButtonId = (skuId: string) => `low-stock-policy-${skuId}`;

/**
 * 품절 임박 SKU 표(#225). 서버 순서(판매 가능 수량 적은 순)를 그대로 그린다.
 * 기준 칸은 적용 기준 수량과 출처(판매 속도로 올렸는지 · 직접 정한 기준)를 보인다(#229). 출처 코드 문자열은 보이지 않는다.
 * 상태 칸은 상품 숨김 · 정상이 아닌 판매 상태만 보인다. 옵션 값 아이디는 보이지 않는다.
 */
export function LowStockTable({
  rows,
  canManage = true,
  openSkuId = null,
  onOpenPolicy,
}: {
  rows: LowStockItem[];
  canManage?: boolean;
  /** 지금 기준 패널이 열린 옵션 */
  openSkuId?: string | null;
  /** 없으면 "기준 바꾸기" 버튼을 그리지 않는다 */
  onOpenPolicy?: (row: LowStockItem) => void;
}) {
  const policyText = canManage ? '기준 바꾸기' : '기준 보기';
  return (
    <div className="relative overflow-x-auto">
      <table className="w-full min-w-[44rem] text-left text-sm">
        <caption className="sr-only">품절 임박 SKU 목록</caption>
        <thead className="text-muted-fg">
          <tr>
            <th scope="col" className="py-2 pr-4 font-medium">
              상품
            </th>
            <th scope="col" className="py-2 pr-4 text-right font-medium">
              판매 가능
            </th>
            <th scope="col" className="py-2 pr-4 text-right font-medium">
              기준
            </th>
            <th scope="col" className="py-2 pr-4 font-medium">
              상태
            </th>
            <th scope="col" className="py-2 font-medium">
              <span className="sr-only">동작</span>
            </th>
          </tr>
        </thead>
        <tbody>
          {rows.map((row) => {
            const flags = lowStockFlags(row);
            const source = lowStockThresholdSource(row);
            const target = `${row.productName} ${lowStockOptionLabel(row)}`;
            return (
              <tr key={row.skuId} className="border-t border-border align-top">
                <th scope="row" className="max-w-[20rem] py-3 pr-4 font-normal">
                  <span className="font-medium">{row.productName}</span>
                  <p className="mt-1 text-xs text-muted-fg">{lowStockOptionLabel(row)}</p>
                </th>
                <td className="py-3 pr-4 text-right font-semibold tabular-nums">
                  {count.format(row.availableQuantity)}
                </td>
                <td className="py-3 pr-4 text-right">
                  <span data-threshold className="tabular-nums">
                    {count.format(row.thresholdQuantity)}
                  </span>
                  {source.label && <p className="mt-1 text-xs text-muted-fg">{source.label}</p>}
                  {source.detail && (
                    <p className="text-xs text-muted-fg tabular-nums">{source.detail}</p>
                  )}
                </td>
                <td className="py-3 pr-4">
                  {flags.length === 0 ? (
                    <span className="text-muted-fg">—</span>
                  ) : (
                    <ul className="flex flex-col gap-1 text-xs">
                      {flags.map((flag) => (
                        <li key={flag}>{flag}</li>
                      ))}
                    </ul>
                  )}
                </td>
                <td className="py-3">
                  <div className="flex flex-wrap items-center justify-end gap-3">
                    {onOpenPolicy && (
                      <button
                        type="button"
                        id={lowStockPolicyButtonId(row.skuId)}
                        aria-expanded={openSkuId === row.skuId}
                        aria-label={`${target} 품절 임박 ${policyText}`}
                        onClick={() => onOpenPolicy(row)}
                        className="rounded-md border border-border px-3 py-1.5 whitespace-nowrap hover:bg-muted"
                      >
                        {policyText}
                      </button>
                    )}
                    <Link
                      href={`/stocks/${encodeURIComponent(row.productId)}`}
                      aria-label={`${target} 재고 보기`}
                      className="whitespace-nowrap underline underline-offset-4"
                    >
                      재고 보기
                    </Link>
                  </div>
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
