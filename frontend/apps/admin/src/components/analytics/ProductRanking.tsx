import { cx } from '@cf/ui';
import Link from 'next/link';
import { productLabel, type ProductName } from '@/lib/analytics/product-names';
import { barPercent, formatCount, type RankingRow } from '@/lib/analytics/series';

/**
 * 상품 조회수 순위 표(최대 20위) — 순위 · 상품 · 조회수 · 1위 대비 막대. 화면에서 눈에 띄는 것은 막대 열 하나다.
 * 막대(단색 `bg-primary`, 끝만 둥글게)를 누르면 그 상품의 일별 추이를 본다(`aria-pressed`). 상품 이름은 상품 상세로 가는 링크다.
 * 숫자는 막대 색이 아니라 글자 토큰으로 쓴다.
 */
export function ProductRanking({
  rows,
  names,
  selectedId,
  onSelect,
}: {
  rows: readonly RankingRow[];
  names: ReadonlyMap<string, ProductName>;
  selectedId: string | null;
  onSelect: (productId: string) => void;
}) {
  return (
    <table className="w-full table-fixed text-sm">
      <caption className="sr-only">
        상품 조회수 순위. 막대를 누르면 그 상품의 일별 추이를 봅니다.
      </caption>
      <thead className="text-left text-xs text-muted-fg">
        <tr className="border-b border-border">
          <th scope="col" className="w-10 py-2 font-medium">
            순위
          </th>
          <th scope="col" className="py-2 font-medium">
            상품
          </th>
          <th scope="col" className="w-16 py-2 text-right font-medium">
            조회수
          </th>
          <th scope="col" className="w-1/3 py-2 pl-3 font-medium">
            <span className="sr-only">일별 추이 보기</span>
          </th>
        </tr>
      </thead>
      <tbody>
        {rows.map((row) => {
          const name = names.get(row.productId);
          const label = productLabel(row.productId, name);
          const selected = row.productId === selectedId;
          return (
            <tr
              key={row.productId}
              data-selected={selected || undefined}
              className={cx('border-b border-border', selected && 'bg-muted')}
            >
              <td className="py-2 pl-1 text-muted-fg tabular-nums">{row.rank}</td>
              <td className="py-2 pr-2">
                {name?.kind === 'missing' ? (
                  <span className="block truncate font-medium">{label.title}</span>
                ) : (
                  <Link
                    href={`/products/${row.productId}`}
                    className="block truncate font-medium underline-offset-4 hover:underline"
                  >
                    {label.title}
                  </Link>
                )}
                {label.note && <span className="block text-xs text-muted-fg">{label.note}</span>}
              </td>
              <td className="py-2 text-right tabular-nums">{formatCount(row.views)}</td>
              <td className="py-2 pl-3">
                <button
                  type="button"
                  aria-pressed={selected}
                  aria-label={`${label.title} 일별 추이 보기`}
                  onClick={() => onSelect(row.productId)}
                  className="flex h-8 w-full cursor-pointer items-center rounded-md hover:bg-muted focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-primary"
                >
                  <span
                    className="block h-2 rounded-r-sm bg-primary"
                    style={{ width: `${barPercent(row)}%` }}
                  />
                </button>
              </td>
            </tr>
          );
        })}
      </tbody>
    </table>
  );
}
