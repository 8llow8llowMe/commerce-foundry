'use client';

import { Button } from '@cf/ui';
import { useCallback, useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import { loadDailyViews, loadTopProducts, type AnalyticsLoad } from '@/lib/analytics/load';
import { PERIOD_REJECTED_TEXT, type Period } from '@/lib/analytics/period';
import {
  failedNameIds,
  loadProductNames,
  productLabel,
  type ProductName,
} from '@/lib/analytics/product-names';
import { fillDailyViews, rankingRows } from '@/lib/analytics/series';
import type { DailyViews, TopProduct } from '@/lib/analytics/types';
import { DailyViewsChart } from './DailyViewsChart';
import { PeriodPicker } from './PeriodPicker';
import { ProductRanking } from './ProductRanking';
import { VISIT_GUIDE_TARGETS, VisitAnalyticsGuide } from './VisitAnalyticsGuide';
import { VisitBreakdowns } from './VisitBreakdowns';

/** 응답 + 어느 요청의 응답인지. 지금 요청과 다르면(늦게 온 이전 응답) 쓰지 않는다 */
type Loaded<T> = AnalyticsLoad<T> & { key: string; tick: number };

export const INTRO_TEXT =
  '방문 분석에 동의한 고객의 활동을 집계합니다. 상품 순위는 상세 조회수 기준입니다.';
export const EMPTY_TEXT = '이 기간에 집계된 상품 조회가 없습니다.';
export const EMPTY_HINT =
  '방문 분석에 동의한 고객이 아직 없거나, 집계가 아직 시작되지 않았을 수 있습니다.';
export const ADJUSTED_TEXT = '주소의 기간을 볼 수 없어 이번 달로 보여 드립니다.';
export const INVALID_PRODUCT_TEXT =
  '이 상품의 일별 추이를 볼 수 없습니다. 순위에서 다른 상품을 골라 주세요.';

/** 순위 · 추이가 나란히 놓이는 폭(Tailwind `lg`). 이보다 좁으면 추이가 순위 아래에 있다 */
const SIDE_BY_SIDE = '(min-width: 64rem)';

/**
 * 어드민 방문 분석(#227 · BE #226) — 기간 → 상품 조회수 순위(최대 20위) → 고른 상품의 일별 추이.
 * 기간은 주소가 정본이다(`PeriodPicker`). 기간을 빠르게 바꿔도 이전 요청은 취소하고, 늦게 온 응답은 요청 키로 버린다.
 * 401 · 403 은 `AccessNotice`, 400 기간 · 상품 오류는 안내 문구, 그 밖은 "다시 불러오기" 다.
 *
 * 상품 순위와 방문 요약·유입은 같은 기간으로 각각 읽는다.
 */
export function VisitAnalytics({
  period,
  today,
  adjusted,
}: {
  period: Period;
  today: string;
  adjusted: boolean;
}) {
  const { from, to } = period;
  const periodKey = `${from}~${to}`;

  const [ranking, setRanking] = useState<Loaded<TopProduct> | null>(null);
  const [rankingTick, setRankingTick] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    // 취소한 뒤에 끝난 응답(이미 받아 두었던 것)도 버린다 — 지금 기간의 결과를 덮지 않게
    loadTopProducts({ from, to }, controller.signal).then(
      (result) => {
        if (!controller.signal.aborted) {
          setRanking({ ...result, key: `${from}~${to}`, tick: rankingTick });
        }
      },
      () => undefined, // 취소뿐이다
    );
    return () => controller.abort();
  }, [from, to, rankingTick]);
  const currentRanking =
    ranking?.key === periodKey && ranking.tick === rankingTick ? ranking : null;
  const rows = currentRanking?.kind === 'ok' ? rankingRows(currentRanking.rows) : [];

  // 상품 이름 — 기간을 바꿔도 다시 읽지 않게 화면에 머무는 동안 들고 있는다.
  // 실패한 이름은 다음 순위 읽기 · "이름 다시 불러오기" 때 그것만 다시 부른다
  const namesRef = useRef(new Map<string, ProductName>());
  const [names, setNames] = useState<ReadonlyMap<string, ProductName>>(() => new Map());
  const [namesTick, setNamesTick] = useState(0);
  const rankingIds = rows.map((row) => row.productId).join(',');
  useEffect(() => {
    if (rankingIds === '') return;
    const pending = rankingIds.split(',').filter((productId) => {
      const known = namesRef.current.get(productId);
      return known === undefined || known.kind === 'failed';
    });
    if (pending.length === 0) return;
    const controller = new AbortController();
    loadProductNames(
      pending,
      (productId, name) => {
        namesRef.current.set(productId, name);
        setNames(new Map(namesRef.current));
      },
      { signal: controller.signal },
    ).catch(() => undefined); // 취소뿐이다
    return () => controller.abort();
  }, [rankingIds, rankingTick, namesTick]);
  const failedNames = failedNameIds(
    rows.map((row) => row.productId),
    names,
  );

  // 처음에는 1위, 고른 상품이 새 순위에 없으면 다시 1위
  const [chosen, setChosen] = useState<string | null>(null);
  const selectedId = rows.some((row) => row.productId === chosen)
    ? chosen
    : (rows[0]?.productId ?? null);

  const [daily, setDaily] = useState<Loaded<DailyViews> | null>(null);
  const [dailyTick, setDailyTick] = useState(0);
  const dailyKey = selectedId === null ? null : `${selectedId}@${periodKey}`;
  useEffect(() => {
    if (selectedId === null) return;
    const controller = new AbortController();
    loadDailyViews(selectedId, { from, to }, controller.signal).then(
      (result) => {
        if (!controller.signal.aborted) {
          setDaily({ ...result, key: `${selectedId}@${from}~${to}`, tick: dailyTick });
        }
      },
      () => undefined,
    );
    return () => controller.abort();
  }, [selectedId, from, to, dailyTick]);
  const currentDaily = daily?.key === dailyKey && daily.tick === dailyTick ? daily : null;
  // "표로 보기" 는 상품 · 기간을 바꿔도 유지한다
  const [table, setTable] = useState(false);

  const rankingHeading = useId();
  const dailyHeading = useId();
  const dailyRef = useRef<HTMLElement>(null);
  const [announcement, setAnnouncement] = useState('');
  const [breakdownAccess, setBreakdownAccess] = useState<{
    key: string;
    denied: AccessDenied | null;
  }>(() => ({ key: periodKey, denied: null }));
  if (breakdownAccess.key !== periodKey) {
    setBreakdownAccess({ key: periodKey, denied: null });
  }
  const onBreakdownDenied = useCallback(
    (denied: AccessDenied) => {
      setBreakdownAccess((current) =>
        current.key !== periodKey || current.denied === 'unauthorized'
          ? current
          : { key: periodKey, denied },
      );
    },
    [periodKey],
  );
  const rankDenial = currentRanking?.kind === 'denied' ? currentRanking.denied : null;
  const reportDenial = breakdownAccess.key === periodKey ? breakdownAccess.denied : null;
  const denied =
    rankDenial === 'unauthorized' || reportDenial === 'unauthorized'
      ? 'unauthorized'
      : (rankDenial ?? reportDenial);
  const selectedLabel =
    selectedId === null ? null : productLabel(selectedId, names.get(selectedId));

  // 좁은 화면에서는 추이가 순위 아래라 고른 것이 보이지 않는다 — 추이로 옮기고 짧게 알린다
  const select = (productId: string) => {
    setChosen(productId);
    if (typeof window.matchMedia !== 'function' || window.matchMedia(SIDE_BY_SIDE).matches) return;
    const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    dailyRef.current?.scrollIntoView?.({ behavior: reduced ? 'auto' : 'smooth', block: 'start' });
    const { title } = productLabel(productId, names.get(productId));
    setAnnouncement(`${title} 일별 추이로 옮겼습니다.`);
  };

  return (
    <div className="flex max-w-6xl flex-col gap-6">
      <div>
        <h1 className="text-xl font-semibold">방문 분석</h1>
        <p className="mt-1 text-sm text-muted-fg">{INTRO_TEXT}</p>
      </div>

      {denied ? (
        <AccessNotice denied={denied} />
      ) : (
        <>
          {adjusted && (
            <p role="status" className="text-sm text-muted-fg">
              {ADJUSTED_TEXT}
            </p>
          )}
          <VisitAnalyticsGuide key={`guide:${periodKey}`} />
          <PeriodPicker period={period} today={today} />

          {!currentRanking && <p className="text-sm text-muted-fg">불러오는 중…</p>}
          {currentRanking?.kind === 'invalidPeriod' && (
            <p role="alert" className="text-sm text-danger">
              {PERIOD_REJECTED_TEXT}
            </p>
          )}
          {(currentRanking?.kind === 'failed' || currentRanking?.kind === 'invalidProduct') && (
            <Retry onRetry={() => setRankingTick((n) => n + 1)} />
          )}
          {currentRanking?.kind === 'ok' && rows.length === 0 && (
            <div role="status" className="rounded-md bg-muted px-5 py-6">
              <p className="font-medium">{EMPTY_TEXT}</p>
              <p className="mt-1 text-sm text-muted-fg">{EMPTY_HINT}</p>
            </div>
          )}
          {rows.length > 0 && selectedId !== null && selectedLabel && (
            <div className="grid gap-10 lg:grid-cols-5 lg:gap-8">
              <section
                aria-labelledby={rankingHeading}
                data-tour={VISIT_GUIDE_TARGETS.ranking}
                className="min-w-0 lg:col-span-3"
              >
                <SectionHeading
                  id={rankingHeading}
                  note="막대를 누르면 그 상품의 일별 추이를 봅니다."
                >
                  상품 조회수 순위
                </SectionHeading>
                <ProductRanking
                  rows={rows}
                  names={names}
                  selectedId={selectedId}
                  onSelect={select}
                />
                {failedNames.length > 0 && (
                  <button
                    type="button"
                    onClick={() => setNamesTick((n) => n + 1)}
                    className="mt-2 cursor-pointer text-sm underline underline-offset-4 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-primary"
                  >
                    이름 다시 불러오기
                  </button>
                )}
              </section>
              <section
                ref={dailyRef}
                aria-labelledby={dailyHeading}
                className="min-w-0 scroll-mt-4 lg:col-span-2"
              >
                <SectionHeading id={dailyHeading} note="조회가 없는 날은 0 으로 보입니다.">
                  <span className="block truncate">{selectedLabel.title}</span>
                  <span className="block text-sm font-normal text-muted-fg">일별 조회수</span>
                </SectionHeading>
                {!currentDaily && <p className="text-sm text-muted-fg">불러오는 중…</p>}
                {currentDaily?.kind === 'ok' && (
                  <DailyViewsChart
                    key={dailyKey}
                    days={fillDailyViews(period, currentDaily.rows)}
                    label={selectedLabel.title}
                    table={table}
                    onTableChange={setTable}
                  />
                )}
                {currentDaily?.kind === 'denied' && <AccessNotice denied={currentDaily.denied} />}
                {currentDaily?.kind === 'invalidPeriod' && (
                  <p role="alert" className="text-sm text-danger">
                    {PERIOD_REJECTED_TEXT}
                  </p>
                )}
                {currentDaily?.kind === 'invalidProduct' && (
                  <p role="alert" className="text-sm text-danger">
                    {INVALID_PRODUCT_TEXT}
                  </p>
                )}
                {currentDaily?.kind === 'failed' && (
                  <Retry onRetry={() => setDailyTick((n) => n + 1)} />
                )}
              </section>
            </div>
          )}
          <VisitBreakdowns key={periodKey} period={period} onDenied={onBreakdownDenied} />
          <p aria-live="polite" className="sr-only">
            {announcement}
          </p>
        </>
      )}
    </div>
  );
}

function SectionHeading({ id, note, children }: { id: string; note: string; children: ReactNode }) {
  return (
    <div className="mb-3">
      <h2 id={id} className="text-base font-semibold">
        {children}
      </h2>
      <p className="mt-0.5 text-xs text-muted-fg">{note}</p>
    </div>
  );
}

function Retry({ onRetry }: { onRetry: () => void }) {
  return (
    <div role="alert" className="flex items-center gap-4">
      <p className="text-sm text-danger">{LOAD_FAILED}</p>
      <Button variant="secondary" onClick={onRetry}>
        다시 불러오기
      </Button>
    </div>
  );
}
