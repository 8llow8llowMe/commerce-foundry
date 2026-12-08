'use client';

import { Button, TextField } from '@cf/ui';
import { useEffect, useId, useState, type ReactNode } from 'react';
import { LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import {
  loadCountries,
  loadReferrers,
  loadUtm,
  loadVisitSummary,
  PAGE_LABELS,
  type BreakdownLoad,
  type CountryBreakdown,
  type ReferrerRow,
  type UtmRow,
  type VisitSummary,
} from '@/lib/analytics/breakdowns';
import { PERIOD_REJECTED_TEXT, type Period } from '@/lib/analytics/period';
import { formatCount } from '@/lib/analytics/series';
import { CountryVisitMap } from './CountryVisitMap';
import { VISIT_GUIDE_TARGETS } from './VisitAnalyticsGuide';

function useBreakdown<T>(
  { from, to }: Period,
  load: (period: Period, signal: AbortSignal) => Promise<BreakdownLoad<T>>,
  onDenied: (denied: AccessDenied) => void,
) {
  type Loaded = {
    from: string;
    to: string;
    tick: number;
    result: BreakdownLoad<T>;
    retryAt: number | null;
  };
  const [tick, setTick] = useState(0);
  const [loaded, setLoaded] = useState<Loaded | null>(null);
  const [retryUnlocked, setRetryUnlocked] = useState<Loaded | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    load({ from, to }, controller.signal).then(
      (result) => {
        if (controller.signal.aborted) return;
        if (result.kind === 'denied') onDenied(result.denied);
        const retryAt =
          result.kind === 'rateLimited' ? Date.now() + result.retryAfterSec * 1000 : null;
        setLoaded({ from, to, tick, result, retryAt });
      },
      () => undefined, // 취소한 요청은 반영하지 않는다.
    );
    return () => controller.abort();
  }, [from, to, tick, load, onDenied]);

  const current = loaded?.from === from && loaded.to === to && loaded.tick === tick ? loaded : null;
  useEffect(() => {
    if (!current || current.retryAt === null) return;
    const timer = window.setTimeout(
      () => setRetryUnlocked(current),
      Math.max(0, current.retryAt - Date.now()),
    );
    return () => window.clearTimeout(timer);
  }, [current]);

  const retryLocked = current !== null && current.retryAt !== null && retryUnlocked !== current;
  return {
    result: current?.result ?? null,
    retryLocked,
    retry: () => {
      if (!retryLocked) setTick((value) => value + 1);
    },
  };
}

export function VisitBreakdowns({
  period,
  onDenied,
}: {
  period: Period;
  onDenied: (denied: AccessDenied) => void;
}) {
  const summary = useBreakdown(period, loadVisitSummary, onDenied);
  const referrers = useBreakdown(period, loadReferrers, onDenied);
  const utm = useBreakdown(period, loadUtm, onDenied);
  const countries = useBreakdown(period, loadCountries, onDenied);

  return (
    <div className="flex flex-col gap-6">
      <BreakdownSection
        title="방문 요약과 체류 시간"
        guideTarget={VISIT_GUIDE_TARGETS.summary}
        note="유입 수는 첫 페이지 조회의 집계입니다. —는 체류 시간 표본이 없음을 나타냅니다."
        {...summary}
      >
        {(data) => <Summary data={data} />}
      </BreakdownSection>
      <BreakdownSection title="유입 경로" guideTarget={VISIT_GUIDE_TARGETS.traffic} {...referrers}>
        {(rows) => (
          <TrafficFilter
            label="유입 경로 검색"
            rows={rows}
            values={(row) => [optionalLabel(row.host, '직접 유입')]}
          >
            {(filtered) => <Referrers rows={filtered} />}
          </TrafficFilter>
        )}
      </BreakdownSection>
      <BreakdownSection title="UTM 유입" {...utm}>
        {(rows) => (
          <TrafficFilter
            label="UTM 유입 검색"
            rows={rows}
            values={(row) =>
              [row.source, row.medium, row.campaign].map((value) => optionalLabel(value))
            }
          >
            {(filtered) => <Utm rows={filtered} />}
          </TrafficFilter>
        )}
      </BreakdownSection>
      <BreakdownSection
        title="국가별 유입"
        guideTarget={VISIT_GUIDE_TARGETS.countries}
        unavailableMessage="국가별 유입 집계를 사용할 수 없습니다."
        {...countries}
      >
        {(data) => <Countries data={data} />}
      </BreakdownSection>
    </div>
  );
}

function BreakdownSection<T>({
  title,
  note,
  guideTarget,
  unavailableMessage,
  result,
  retry,
  retryLocked,
  children,
}: {
  title: string;
  note?: string;
  guideTarget?: string;
  unavailableMessage?: string;
  result: BreakdownLoad<T> | null;
  retry: () => void;
  retryLocked: boolean;
  children: (data: T) => ReactNode;
}) {
  const heading = useId();
  return (
    <section
      aria-labelledby={heading}
      data-tour={result?.kind === 'ok' ? guideTarget : undefined}
      className="min-w-0 rounded-md border border-border p-4 sm:p-5"
    >
      <h2 id={heading} className="text-base font-semibold">
        {title}
      </h2>
      {note && <p className="mt-1 text-sm text-muted-fg">{note}</p>}
      <div className="mt-4">
        {!result && (
          <p role="status" className="text-sm text-muted-fg">
            불러오는 중…
          </p>
        )}
        {result?.kind === 'ok' && children(result.data)}
        {result?.kind === 'unavailable' && (
          <p role="status" className="text-sm text-muted-fg">
            {unavailableMessage}
          </p>
        )}
        {result?.kind === 'invalidPeriod' && (
          <p role="alert" className="text-sm text-danger">
            {PERIOD_REJECTED_TEXT}
          </p>
        )}
        {(result?.kind === 'failed' || result?.kind === 'rateLimited') && (
          <div role="alert" className="flex flex-wrap items-center gap-3">
            <p className="text-sm text-danger">
              {result.kind === 'rateLimited'
                ? '조회 요청이 제한되었습니다. 잠시 후 다시 조회할 수 있습니다.'
                : LOAD_FAILED}
            </p>
            <Button
              variant="secondary"
              aria-label={`${title} 다시 불러오기`}
              disabled={retryLocked}
              onClick={retry}
            >
              다시 불러오기
            </Button>
          </div>
        )}
      </div>
    </section>
  );
}

const numberCell = 'px-3 py-2 text-right tabular-nums whitespace-nowrap';
const labelCell = 'px-3 py-2 [overflow-wrap:anywhere]';
const duration = (seconds: number | null) => (seconds === null ? '—' : `${formatCount(seconds)}초`);
const optionalLabel = (value: string | null, absent = '—') =>
  value === '*' ? '기타' : (value ?? absent);

function Summary({ data }: { data: VisitSummary }) {
  return (
    <>
      <dl className="mb-4 grid gap-2 sm:grid-cols-3">
        <div className="rounded-md bg-muted px-3 py-2">
          <dt className="text-sm text-muted-fg">페이지 조회수</dt>
          <dd className="font-semibold tabular-nums">{formatCount(data.pageViews)}</dd>
        </div>
        <div className="rounded-md bg-muted px-3 py-2">
          <dt className="text-sm text-muted-fg">유입 수</dt>
          <dd className="font-semibold tabular-nums">{formatCount(data.visits)}</dd>
        </div>
        <div className="rounded-md bg-muted px-3 py-2">
          <dt className="text-sm text-muted-fg">평균 체류 시간</dt>
          <dd className="font-semibold tabular-nums">{duration(data.averageDwellSeconds)}</dd>
        </div>
      </dl>
      <BreakdownTable
        caption="페이지별 방문 분석"
        headings={['페이지 종류', '조회수', '유입 수', '평균 체류 시간']}
        numericFrom={1}
        empty="이 기간에 집계된 페이지 조회가 없습니다."
      >
        {data.pages.map((row) => (
          <tr key={row.page} className="border-b border-border">
            <th scope="row" className={`${labelCell} text-left font-medium`}>
              {PAGE_LABELS[row.page]}
            </th>
            <td className={numberCell}>{formatCount(row.views)}</td>
            <td className={numberCell}>{formatCount(row.visits)}</td>
            <td className={numberCell}>{duration(row.averageDwellSeconds)}</td>
          </tr>
        ))}
      </BreakdownTable>
    </>
  );
}

function TrafficFilter<T>({
  label,
  rows,
  values,
  children,
}: {
  label: string;
  rows: T[];
  values: (row: T) => string[];
  children: (filtered: T[]) => ReactNode;
}) {
  const id = useId();
  const [query, setQuery] = useState('');
  const term = query.trim().toLowerCase();
  const filtered = term
    ? rows.filter((row) => values(row).some((value) => value.toLowerCase().includes(term)))
    : rows;

  if (rows.length === 0) return children(rows);
  return (
    <>
      <TextField
        type="search"
        label={label}
        value={query}
        aria-describedby={id}
        onChange={(event) => setQuery(event.currentTarget.value)}
        className="max-w-sm"
      />
      <p id={id} className="mt-1 text-sm text-muted-fg">
        현재 기간에 불러온 집계 결과(최대 20개)에서 검색합니다.
      </p>
      <p role="status" className="my-2 text-sm text-muted-fg">
        {term &&
          (filtered.length === 0
            ? '검색어와 일치하는 항목이 없습니다.'
            : `${formatCount(filtered.length)}개 항목이 일치합니다.`)}
      </p>
      {filtered.length > 0 && children(filtered)}
    </>
  );
}

function Referrers({ rows }: { rows: ReferrerRow[] }) {
  return (
    <BreakdownTable
      caption="유입 경로 집계"
      headings={['출처 호스트', '유입 수']}
      numericFrom={1}
      empty="이 기간에 집계된 유입 경로가 없습니다."
    >
      {rows.map((row, index) => (
        <tr key={index} className="border-b border-border">
          <th scope="row" className={`${labelCell} text-left font-medium`}>
            {optionalLabel(row.host, '직접 유입')}
          </th>
          <td className={numberCell}>{formatCount(row.visits)}</td>
        </tr>
      ))}
    </BreakdownTable>
  );
}

function Utm({ rows }: { rows: UtmRow[] }) {
  return (
    <BreakdownTable
      caption="UTM 유입 집계"
      headings={['소스', '매체', '캠페인', '유입 수']}
      numericFrom={3}
      empty="이 기간에 집계된 UTM 유입이 없습니다."
    >
      {rows.map((row, index) => (
        <tr key={index} className="border-b border-border">
          <td className={labelCell}>{optionalLabel(row.source)}</td>
          <td className={labelCell}>{optionalLabel(row.medium)}</td>
          <td className={labelCell}>{optionalLabel(row.campaign)}</td>
          <td className={numberCell}>{formatCount(row.visits)}</td>
        </tr>
      ))}
    </BreakdownTable>
  );
}

function Countries({ data }: { data: CountryBreakdown }) {
  return (
    <>
      {data.rows.length > 0 && (
        <div className="mb-4">
          <dl>
            <dt className="text-sm text-muted-fg">국가별 유입 합계</dt>
            <dd className="font-semibold tabular-nums">{formatCount(data.totalVisits)}</dd>
          </dl>
          <p className="mt-1 text-sm text-muted-fg">
            막대는 미분류를 포함한 국가별 유입 합계 대비 각 항목의 비중을 나타냅니다.
          </p>
        </div>
      )}
      <CountryVisitMap data={data} />
      <BreakdownTable
        caption="국가별 유입 집계"
        headings={['국가 코드', '유입 수']}
        numericFrom={1}
        empty="이 기간에 집계된 국가별 유입이 없습니다."
      >
        {data.rows.map((row) => (
          <tr key={row.countryCode ?? 'unclassified'} className="border-b border-border">
            <th scope="row" className={`${labelCell} text-left font-medium`}>
              {row.countryCode ?? '미분류'}
            </th>
            <td className={numberCell}>
              {formatCount(row.visits)}
              <span
                aria-hidden="true"
                className="mt-1 ml-auto block h-1.5 w-full max-w-32 overflow-hidden rounded-full bg-muted"
              >
                <span
                  className="block h-full rounded-full bg-primary"
                  style={{ width: `${(row.visits / data.totalVisits) * 100}%` }}
                />
              </span>
            </td>
          </tr>
        ))}
      </BreakdownTable>
    </>
  );
}

function BreakdownTable({
  caption,
  headings,
  numericFrom,
  empty,
  children,
}: {
  caption: string;
  headings: readonly string[];
  numericFrom: number;
  empty: string;
  children: ReactNode[];
}) {
  if (children.length === 0)
    return (
      <p role="status" className="text-sm text-muted-fg">
        {empty}
      </p>
    );
  const scrollable = headings.length > 2;
  return (
    <div
      className="overflow-x-auto focus-visible:outline-2 focus-visible:outline-primary"
      role={scrollable ? 'region' : undefined}
      aria-label={scrollable ? caption : undefined}
      tabIndex={scrollable ? 0 : undefined}
    >
      <table
        className={
          scrollable
            ? 'w-full min-w-md table-fixed border-collapse text-sm'
            : 'w-full table-fixed border-collapse text-sm'
        }
      >
        <caption className="sr-only">{caption}</caption>
        <thead className="border-b border-border text-muted-fg">
          <tr>
            {headings.map((heading, index) => (
              <th
                key={heading}
                scope="col"
                className={`${labelCell} ${index >= numericFrom ? 'text-right' : 'text-left'}`}
              >
                {heading}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>{children}</tbody>
      </table>
    </div>
  );
}
