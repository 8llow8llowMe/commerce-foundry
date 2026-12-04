import Link from 'next/link';
import { lowStockFlags, lowStockOptionLabel, type LowStockItem } from '@/lib/stock/low';

const count = new Intl.NumberFormat('ko-KR');

/**
 * 품절 임박 SKU 표(#225). 서버 순서(판매 가능 수량 적은 순)를 그대로 그린다.
 * 상태 칸은 상품 숨김 · 정상이 아닌 판매 상태만 보인다. 옵션 값 아이디는 보이지 않는다.
 */
export function LowStockTable({ rows }: { rows: LowStockItem[] }) {
  return (
    <div className="relative overflow-x-auto">
      <table className="w-full min-w-[40rem] text-left text-sm">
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
              <span className="sr-only">재고 보기</span>
            </th>
          </tr>
        </thead>
        <tbody>
          {rows.map((row) => {
            const flags = lowStockFlags(row);
            return (
              <tr key={row.skuId} className="border-t border-border align-top">
                <th scope="row" className="max-w-[20rem] py-3 pr-4 font-normal">
                  <span className="font-medium">{row.productName}</span>
                  <p className="mt-1 text-xs text-muted-fg">{lowStockOptionLabel(row)}</p>
                </th>
                <td className="py-3 pr-4 text-right font-semibold tabular-nums">
                  {count.format(row.availableQuantity)}
                </td>
                <td className="py-3 pr-4 text-right tabular-nums">
                  {count.format(row.thresholdQuantity)}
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
                  <Link
                    href={`/stocks/${encodeURIComponent(row.productId)}`}
                    aria-label={`${row.productName} ${lowStockOptionLabel(row)} 재고 보기`}
                    className="whitespace-nowrap underline underline-offset-4"
                  >
                    재고 보기
                  </Link>
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
