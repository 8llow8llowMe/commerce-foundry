'use client';

import { apiFetch, ApiError } from '@cf/api-client';
import { Button, TextField } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useId, useRef, useState, type ChangeEvent, type FormEvent } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { AreaGuide } from '@/components/member-support-guide/AreaGuide';
import { SUPPORT_DAILY_METRICS_TOUR } from '@/components/member-support-guide/guides';
import type { Period } from '@/lib/analytics/period';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import { CONVERSATIONS_HREF } from '@/lib/support/conversations';
import {
  AI_COST_AMOUNTS,
  METRIC_COUNTS,
  METRICS_PERIOD_ERROR,
  metricsApiPath,
  metricsPeriodError,
  parseMetricsDays,
  type MetricsDay,
} from '@/lib/support/daily-metrics';

type Result =
  | { kind: 'ready'; days: MetricsDay[] }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'failed'; message: string };

const number = new Intl.NumberFormat('ko-KR');
const percent = new Intl.NumberFormat('ko-KR', { style: 'percent', maximumFractionDigits: 2 });

export function ConversationDailyMetrics({ initialPeriod }: { initialPeriod: Period }) {
  const id = useId();
  const periodForm = useRef<HTMLFormElement>(null);
  const [period, setPeriod] = useState(initialPeriod);
  const [draft, setDraft] = useState(initialPeriod);
  const [invalid, setInvalid] = useState(false);
  const [loaded, setLoaded] = useState<{ period: Period; result: Result } | null>(null);
  const current = loaded?.period === period ? loaded.result : null;
  const empty = current?.kind === 'ready' && current.days.every(({ asOf }) => asOf === null);
  const status = !current
    ? '불러오는 중…'
    : current.kind === 'ready'
      ? empty
        ? '선택한 기간에 저장된 집계가 없습니다.'
        : '일별 지표를 불러왔습니다.'
      : '';

  useEffect(() => {
    const controller = new AbortController();
    const save = (result: Result) => {
      if (!controller.signal.aborted) setLoaded({ period, result });
    };
    void apiFetch<unknown>(metricsApiPath(period), { cache: 'no-store', signal: controller.signal })
      .then((body) => {
        const days = parseMetricsDays(body, period);
        save(days ? { kind: 'ready', days } : { kind: 'failed', message: LOAD_FAILED });
      })
      .catch((cause: unknown) => {
        const denied = accessDeniedOf(cause);
        const periodRejected =
          cause instanceof ApiError &&
          ['SUPPORT_124', 'SUPPORT_198', 'SUPPORT_199'].includes(cause.code ?? '');
        save(
          denied
            ? { kind: 'denied', denied }
            : { kind: 'failed', message: periodRejected ? METRICS_PERIOD_ERROR : LOAD_FAILED },
        );
      });
    return () => controller.abort();
  }, [period]);

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const error = metricsPeriodError(draft);
    setInvalid(error !== null);
    if (!error) setPeriod({ ...draft });
  }

  const field = (name: keyof Period) => ({
    type: 'date',
    min: '0001-01-01',
    max: '9999-12-31',
    value: draft[name],
    'aria-invalid': invalid || undefined,
    'aria-describedby': invalid ? `${id}-rules ${id}-error` : `${id}-rules`,
    onChange: (event: ChangeEvent<HTMLInputElement>) => {
      setDraft({ ...draft, [name]: event.currentTarget.value });
      setInvalid(false);
    },
  });

  return (
    <div className="flex max-w-6xl flex-col gap-6">
      <header className="flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-xl font-semibold">상담 일별 지표</h1>
        <Link href={CONVERSATIONS_HREF} className="text-sm underline underline-offset-4">
          상담 인박스로 돌아가기
        </Link>
      </header>

      {current?.kind === 'ready' && <AreaGuide tour={SUPPORT_DAILY_METRICS_TOUR} />}

      {current?.kind === 'denied' ? (
        <AccessNotice denied={current.denied} />
      ) : (
        <div className="flex flex-col gap-3">
          <p
            id={`${id}-rules`}
            className="text-sm text-muted-fg"
            data-tour="support-metrics-period"
          >
            서울 날짜로 조회합니다. 시작일은 포함하고 종료일은 제외합니다(최대 31일).
          </p>
          <form
            ref={periodForm}
            noValidate
            onSubmit={submit}
            className="flex flex-wrap items-end gap-3"
          >
            <TextField label="시작일 (포함)" {...field('from')} />
            <TextField label="종료일 (제외)" {...field('to')} />
            <Button type="submit">조회</Button>
          </form>
          {invalid && (
            <p id={`${id}-error`} role="alert" className="text-sm text-danger">
              {METRICS_PERIOD_ERROR}
            </p>
          )}
          <p className="text-sm text-muted-fg">
            조회 기간 (서울) {period.from} ~ {period.to} 직전
          </p>
          <p role="status" className={!current || empty ? 'text-sm text-muted-fg' : 'sr-only'}>
            {status}
          </p>
          {current?.kind === 'failed' && (
            <div className="flex flex-wrap items-center gap-3">
              <p role="alert" className="text-sm text-danger">
                {current.message}
              </p>
              <Button
                variant="secondary"
                onClick={() => {
                  periodForm.current
                    ?.querySelector<HTMLButtonElement>('button[type="submit"]')
                    ?.focus();
                  setPeriod({ ...period });
                }}
              >
                다시 불러오기
              </Button>
            </div>
          )}
          {current?.kind === 'ready' && !empty && (
            <>
              <DailyMetricsTable days={current.days} />
              <DailyAiUsageTable days={current.days} />
            </>
          )}
        </div>
      )}
    </div>
  );
}

const headings = [
  '기준일 (서울)',
  '관측 기준 (UTC)',
  ...METRIC_COUNTS.slice(0, 2).map(([, label]) => label),
  '이관률',
  ...METRIC_COUNTS.slice(2).map(([, label]) => label),
];

function DailyMetricsTable({ days }: { days: MetricsDay[] }) {
  return (
    <>
      <p className="text-sm text-muted-fg">
        관측 기준 시각 직전까지 반영된 저장 집계입니다. 서울 날짜가 끝나기 전의 관측이면 부분 집계로
        표시합니다.
      </p>
      <p className="text-sm text-muted-fg">
        이관률은 이관 요청을 접수로 나눈 값입니다. 접수가 0건이면 미산출입니다. 최초 종료는 상담이
        처음 해결 종료 또는 일반 종료된 건수입니다.
      </p>
      <p className="text-sm text-muted-fg">
        자동 해결률, 재문의율, 미확인 종료 전체 및 이탈은 미산출입니다.
      </p>
      <div
        role="region"
        aria-label="일별 지표 표"
        tabIndex={0}
        className="overflow-x-auto rounded-md border border-border focus-visible:outline-2 focus-visible:outline-primary"
      >
        <table className="w-full min-w-[62rem] text-left text-sm">
          <caption className="sr-only">서울 날짜별 상담 지표</caption>
          <thead className="border-b border-border bg-muted text-muted-fg">
            <tr>
              {headings.map((heading) => (
                <th key={heading} scope="col" className="px-3 py-2 font-medium">
                  {heading}
                </th>
              ))}
            </tr>
          </thead>
          <tbody className="divide-y divide-border">
            {days.map((day) => (
              <tr key={day.metricDate}>
                <th scope="row" className="px-3 py-2 font-medium tabular-nums">
                  {day.metricDate}
                </th>
                {day.asOf === null ? (
                  <td colSpan={headings.length - 1} className="px-3 py-2 text-muted-fg">
                    미집계
                  </td>
                ) : (
                  <>
                    <td className="px-3 py-2 tabular-nums">
                      <time dateTime={day.asOf}>{day.asOf}</time>
                      {day.partial && (
                        <span className="block text-xs font-medium text-muted-fg">부분 집계</span>
                      )}
                    </td>
                    <td className="px-3 py-2 tabular-nums">{number.format(day.receivedCount)}</td>
                    <td className="px-3 py-2 tabular-nums">
                      {number.format(day.handoffRequestedCount)}
                    </td>
                    <td className="px-3 py-2 tabular-nums">
                      {day.handoffRate === null ? '미산출' : percent.format(day.handoffRate)}
                    </td>
                    {METRIC_COUNTS.slice(2).map(([key]) => (
                      <td key={key} className="px-3 py-2 tabular-nums">
                        {number.format(day[key])}
                      </td>
                    ))}
                  </>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  );
}

const costStatuses = {
  NOT_AGGREGATED: '미집계',
  UNAVAILABLE: '비용 조회 불가',
  UNOBSERVED: '비용 미관측 · 보존된 호출 기록 없음',
  OBSERVED: '비용 관측',
};
const costHeadings = [
  '기준일 (서울)',
  '비용 관측 상태',
  '모델',
  '공급자',
  ...AI_COST_AMOUNTS.map(([, label]) => label),
];

function formatCost(micros: number | null): string {
  if (micros === null) return '미관측';
  const amount = BigInt(micros);
  const whole = number.format(amount / 1_000_000n);
  const fraction = (amount % 1_000_000n).toString().padStart(6, '0');
  return `${whole}.${fraction} USD`;
}

function DailyAiUsageTable({ days }: { days: MetricsDay[] }) {
  return (
    <section className="flex flex-col gap-3 pt-3">
      <h2 className="text-lg font-semibold">일별 AI 비용</h2>
      <p className="text-sm text-muted-fg">
        비용은 같은 날의 관측 기준 시각으로 조회한 원장 기록입니다. 정산액에는 실측분과 추정분이
        포함되며, 미정산 예약액은 별도로 표시합니다. 보존 기간이 지난 호출은 원장에서 빠질 수
        있습니다.
      </p>
      <div
        role="region"
        aria-label="일별 AI 비용 표"
        tabIndex={0}
        className="overflow-x-auto rounded-md border border-border focus-visible:outline-2 focus-visible:outline-primary"
      >
        <table className="w-full min-w-[54rem] text-left text-sm">
          <caption className="sr-only">서울 날짜별 AI 모델 비용 (USD)</caption>
          <thead className="border-b border-border bg-muted text-muted-fg">
            <tr>
              {costHeadings.map((heading) => (
                <th key={heading} scope="col" className="px-3 py-2 font-medium">
                  {heading}
                </th>
              ))}
            </tr>
          </thead>
          {days.map(({ metricDate, aiUsage }) => {
            const rowSpan = aiUsage.status === 'OBSERVED' ? aiUsage.groups.length : 1;
            const identity = (
              <>
                <th
                  scope="rowgroup"
                  rowSpan={rowSpan}
                  className="px-3 py-2 font-medium tabular-nums"
                >
                  {metricDate}
                </th>
                <td rowSpan={rowSpan} className="px-3 py-2">
                  {costStatuses[aiUsage.status]}
                  {(aiUsage.status === 'OBSERVED' || aiUsage.status === 'UNOBSERVED') && (
                    <div className="text-xs text-muted-fg">
                      {aiUsage.capturedAt === null ? (
                        '조회 시점에 보존된 원장 확인'
                      ) : (
                        <>
                          저장 관측 시각 (UTC){' '}
                          <time dateTime={aiUsage.capturedAt}>{aiUsage.capturedAt}</time>
                        </>
                      )}
                    </div>
                  )}
                </td>
              </>
            );
            return (
              <tbody key={metricDate} className="border-t border-border">
                {aiUsage.status === 'OBSERVED' ? (
                  aiUsage.groups.map((group, index) => (
                    <tr key={JSON.stringify([group.provider, group.model])}>
                      {index === 0 && identity}
                      <th scope="row" className="px-3 py-2 font-medium">
                        {group.model}
                      </th>
                      <th scope="row" className="px-3 py-2 font-normal">
                        {group.provider ?? '미기록'}
                      </th>
                      {AI_COST_AMOUNTS.map(([key]) => (
                        <td key={key} className="px-3 py-2 whitespace-nowrap tabular-nums">
                          {formatCost(group[key])}
                        </td>
                      ))}
                    </tr>
                  ))
                ) : (
                  <tr>
                    {identity}
                    <td colSpan={costHeadings.length - 2} />
                  </tr>
                )}
              </tbody>
            );
          })}
        </table>
      </div>
    </section>
  );
}
