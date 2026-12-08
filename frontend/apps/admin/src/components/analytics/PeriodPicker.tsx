'use client';

import { Button, cx, FieldError, TextField } from '@cf/ui';
import { useRouter } from 'next/navigation';
import { useId, useState, type ChangeEvent, type FormEvent } from 'react';
import {
  analyticsHref,
  earliestDay,
  formatPeriod,
  matchQuickRanges,
  PERIOD_ERROR_TEXT,
  QUICK_RANGE_LABELS,
  QUICK_RANGES,
  quickRange,
  validatePeriod,
  type Period,
  type PeriodError,
} from '@/lib/analytics/period';
import { VISIT_GUIDE_TARGETS } from './VisitAnalyticsGuide';

/**
 * 방문 분석 기간 — 빠른 선택(최근 7일 · 최근 30일 · 이번 달 · 지난 달)과 직접 고르기(시작일 · 종료일).
 * 고른 기간은 주소(`?from=&to=`)로 간다 — 새로 고침 · 공유해도 같은 기간이다. 주소가 바뀌면 입력 값을 동기화하고 컨트롤의 초점을 유지한다.
 * 직접 고른 기간은 보내기 전에 검사한다(시작 > 끝 · 오늘 이후 · 31일 초과 · 보관 기간 밖).
 */
export function PeriodPicker({ period, today }: { period: Period; today: string }) {
  const id = useId();
  const router = useRouter();
  const initial = { applied: period, ...period, error: null };
  const [draft, setDraft] = useState<Period & { applied: Period; error: PeriodError | null }>(
    initial,
  );
  const { from, to, error } = draft;
  if (draft.applied.from !== period.from || draft.applied.to !== period.to) {
    setDraft(initial);
  }
  // 같은 기간에 맞는 빠른 선택은 모두 눌림이다(매달 7일의 이번 달 = 최근 7일)
  const active = matchQuickRanges(period, today);

  function apply(next: Period) {
    setDraft({ ...draft, ...next, error: null });
    router.push(analyticsHref(next), { scroll: false });
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const problem = validatePeriod(from, to, today);
    if (problem === null) apply({ from, to });
    else setDraft({ ...draft, error: problem });
  }

  // 날짜를 고치면 지난 안내는 지운다 — 다시 "조회" 할 때 검사한다
  const dateProps = (field: keyof Period) => ({
    type: 'date',
    value: draft[field],
    min: earliestDay(today),
    max: today,
    'aria-invalid': error ? true : undefined,
    'aria-describedby': error ? `${id}-hint ${id}-error` : `${id}-hint`,
    onChange: (event: ChangeEvent<HTMLInputElement>) => {
      setDraft({ ...draft, [field]: event.currentTarget.value, error: null });
    },
    className: 'sm:w-44',
  });

  return (
    <section
      aria-label="기간"
      data-tour={VISIT_GUIDE_TARGETS.period}
      className="flex flex-col gap-4 rounded-md bg-muted/50 p-4"
    >
      <div role="group" aria-label="빠른 선택" className="flex flex-wrap gap-2">
        {QUICK_RANGES.map((kind) => (
          <button
            key={kind}
            type="button"
            aria-pressed={active.includes(kind)}
            onClick={() => apply(quickRange(kind, today))}
            className={cx(
              'h-9 cursor-pointer rounded-md px-3 text-sm font-medium focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-primary',
              active.includes(kind) ? 'bg-primary text-primary-fg' : 'bg-bg text-fg hover:bg-muted',
            )}
          >
            {QUICK_RANGE_LABELS[kind]}
          </button>
        ))}
      </div>
      <form
        noValidate
        onSubmit={submit}
        aria-label="기간 직접 고르기"
        className="flex flex-col gap-3 sm:flex-row sm:items-end"
      >
        <TextField label="시작일" {...dateProps('from')} />
        <TextField label="종료일" {...dateProps('to')} />
        <Button type="submit">조회</Button>
      </form>
      <p id={`${id}-hint`} className="text-sm text-muted-fg">
        한국 날짜 기준으로 시작일과 종료일을 포함해 최대 31일까지 조회할 수 있습니다.
      </p>
      {error && <FieldError id={`${id}-error`} messages={[PERIOD_ERROR_TEXT[error]]} />}
      <p role="status" className="text-sm text-muted-fg tabular-nums">
        {formatPeriod(period)}
      </p>
    </section>
  );
}
