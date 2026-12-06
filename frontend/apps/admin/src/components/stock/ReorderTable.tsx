import { cx } from '@cf/ui';
import Link from 'next/link';
import type { ReactNode } from 'react';
import {
  daysText,
  NEEDS_LEAD_TIME,
  quantityText,
  reorderExplanationOf,
  reorderOptionLabel,
  type ReorderSuggestion,
} from '@/lib/stock/reorder';

/** 행의 "재주문 설정" 버튼 — 패널을 닫으면 이 버튼으로 포커스를 돌려준다 */
export const settingButtonId = (skuId: string) => `reorder-setting-${skuId}`;

/**
 * 재주문 추천 표(#841). 서버가 정한 순서(상태 → 버틸 일수 짧은 순)를 그대로 그린다.
 * 상태 · 납기 출처 · 확인할 점은 서버 `name` 을 보이고 설명(`description`)은 title 로 둔다 — 영문 코드는 보이지 않는다.
 * 추천 수량이 이 화면의 답이라 가장 굵게 둔다. 납기가 없어 비면 납기 입력으로 이어 준다.
 */
export function ReorderTable({
  rows,
  showExplanations = true,
  explanationAction,
  openSkuId,
  onOpenSetting,
}: {
  rows: ReorderSuggestion[];
  showExplanations?: boolean;
  explanationAction?: (row: ReorderSuggestion, target: string) => ReactNode;
  /** 지금 설정 패널이 열린 옵션 */
  openSkuId: string | null;
  onOpenSetting: (row: ReorderSuggestion) => void;
}) {
  return (
    <div className="relative overflow-x-auto">
      <table className="w-full min-w-[68rem] text-left text-sm">
        <caption className="sr-only">재주문 추천 목록</caption>
        <thead className="text-muted-fg">
          <tr>
            <th scope="col" className="py-2 pr-4 font-medium">
              상품 · 옵션
            </th>
            <th scope="col" className="py-2 pr-4 font-medium">
              상태
            </th>
            <th scope="col" className="py-2 pr-4 text-right font-medium">
              추천 수량
            </th>
            <th scope="col" className="py-2 pr-4 text-right font-medium">
              재주문 시점
            </th>
            <th scope="col" className="py-2 pr-4 text-right font-medium">
              판매 가능
            </th>
            <th scope="col" className="py-2 pr-4 text-right font-medium">
              버틸 일수
            </th>
            <th scope="col" className="py-2 pr-4 font-medium">
              납기
            </th>
            <th scope="col" className="py-2 pr-4 text-right font-medium">
              입고 예정
            </th>
            <th scope="col" className="py-2 pr-4 text-right font-medium">
              판매
            </th>
            <th scope="col" className="py-2 pr-4 font-medium">
              확인할 점
            </th>
            <th scope="col" className="py-2 font-medium">
              <span className="sr-only">재주문 설정</span>
            </th>
          </tr>
        </thead>
        <tbody>
          {rows.map((row) => {
            const open = openSkuId === row.skuId;
            const explanation = showExplanations ? reorderExplanationOf(row) : null;
            // 행마다 같은 버튼이 반복돼 스크린리더에서 어느 상품인지 들리게 이름에 상품 · 옵션을 넣는다
            const optionLabel = reorderOptionLabel(row.optionName);
            const target = `${row.productName} ${optionLabel}`;
            return (
              <tr
                key={row.skuId}
                className={cx('border-t border-border align-top', open && 'bg-muted/50')}
              >
                <th scope="row" className="max-w-[16rem] py-3 pr-4 font-normal">
                  <Link
                    href={`/stocks/${encodeURIComponent(row.productId)}`}
                    className="font-medium underline underline-offset-4"
                  >
                    {row.productName}
                  </Link>
                  <p className="mt-1 text-xs text-muted-fg">{optionLabel}</p>
                </th>
                <td className="py-3 pr-4">
                  <span
                    title={row.status.description}
                    className={cx(
                      'whitespace-nowrap',
                      row.status.code === 'REORDER_NOW' && 'font-medium text-danger',
                    )}
                  >
                    {row.status.name}
                  </span>
                  <span className="sr-only">: {row.status.description}</span>
                </td>
                <td className="py-3 pr-4 text-right">
                  {row.recommendedQuantity === null ? (
                    <button
                      type="button"
                      aria-expanded={open}
                      aria-label={`${target} — ${NEEDS_LEAD_TIME}`}
                      onClick={() => onOpenSetting(row)}
                      className="text-left text-xs underline underline-offset-4"
                    >
                      {NEEDS_LEAD_TIME}
                    </button>
                  ) : (
                    <span className="text-base font-semibold tabular-nums">
                      {quantityText(row.recommendedQuantity, '')}
                    </span>
                  )}
                </td>
                <td className="py-3 pr-4 text-right tabular-nums">
                  {quantityText(row.reorderPointQuantity, '—')}
                </td>
                <td className="py-3 pr-4 text-right tabular-nums">
                  {quantityText(row.availableQuantity, '—')}
                </td>
                <td className="py-3 pr-4 text-right tabular-nums">
                  {daysText(row.daysOfCover, '판매 없음')}
                </td>
                <td className="py-3 pr-4">
                  <span className="whitespace-nowrap tabular-nums">
                    {daysText(row.leadTimeDays, '없음')}
                  </span>
                  <p title={row.leadTimeSource.description} className="mt-1 text-xs text-muted-fg">
                    {row.leadTimeSource.name}
                  </p>
                </td>
                <td className="py-3 pr-4 text-right tabular-nums">
                  {quantityText(row.incomingQuantity, '모름')}
                </td>
                <td className="py-3 pr-4 text-right tabular-nums">
                  <span className="whitespace-nowrap">
                    {quantityText(row.netSoldQuantity, '—')}
                  </span>
                  <p className="mt-1 text-xs whitespace-nowrap text-muted-fg">
                    최근 7일 {row.recentSoldQuantity} / 직전 7일 {row.previousSoldQuantity}
                  </p>
                </td>
                <td className="max-w-[14rem] py-3 pr-4">
                  {row.uncertainties.length === 0 ? (
                    <span className="text-muted-fg">—</span>
                  ) : (
                    <ul className="flex flex-col gap-1 text-xs">
                      {row.uncertainties.map((item) => (
                        <li key={item.code} title={item.description}>
                          {item.name}
                          <span className="sr-only">: {item.description}</span>
                        </li>
                      ))}
                    </ul>
                  )}
                  {explanation && (
                    <div className="mt-2 text-xs text-muted-fg">
                      <p className="font-medium">AI 설명</p>
                      <p className="mt-1 wrap-anywhere whitespace-pre-wrap">{explanation.text}</p>
                      <time className="mt-1 block" dateTime={explanation.generatedAt}>
                        {explanation.timeLabel}
                      </time>
                    </div>
                  )}
                  {explanationAction?.(row, target)}
                </td>
                <td className="py-3">
                  <button
                    type="button"
                    id={settingButtonId(row.skuId)}
                    aria-expanded={open}
                    aria-label={`${target} 재주문 설정`}
                    onClick={() => onOpenSetting(row)}
                    className="rounded-md border border-border px-3 py-1.5 whitespace-nowrap hover:bg-muted"
                  >
                    재주문 설정
                  </button>
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
