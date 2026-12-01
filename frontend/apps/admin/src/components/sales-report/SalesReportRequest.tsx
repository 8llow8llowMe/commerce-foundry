'use client';

import { ApiError, createIdempotencyKey } from '@cf/api-client';
import { Button } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useRef, useState, useSyncExternalStore, type FormEvent } from 'react';
import { trackedJobs } from '@/lib/job/tracked-jobs';
import { isPeriodType, isReportId, PERIOD_LABELS, type PeriodType } from '@/lib/sales-report/query';
import { isReportDate } from '@/lib/sales-report/report';
import { requestFailure, requestSalesReport, type ReportRequest } from '@/lib/sales-report/request';

type State =
  | { kind: 'editable'; message?: string }
  | { kind: 'sending' }
  | { kind: 'limited'; request: ReportRequest; retryAt: number; ready: boolean }
  | { kind: 'accepted'; receipt: Awaited<ReturnType<typeof requestSalesReport>> }
  | { kind: 'unknown' | 'blocked' | 'disabled'; message: string };

const ATTEMPT_EVENT = 'cf:sales-report-request';
const PENDING_PREFIX = 'pending:';

function attemptKey(operatorId: string) {
  return 'cf:sales-report-request:' + operatorId;
}

function getAttempt(operatorId: string): string | null {
  try {
    const value = window.sessionStorage.getItem(attemptKey(operatorId));
    return value?.startsWith(PENDING_PREFIX) || isReportId(value) ? value : null;
  } catch {
    return null;
  }
}

function saveAttempt(operatorId: string, value: string | null) {
  try {
    const store = window.sessionStorage;
    if (value === null) store.removeItem(attemptKey(operatorId));
    else store.setItem(attemptKey(operatorId), value);
    window.dispatchEvent(new Event(ATTEMPT_EVENT));
  } catch {
    // If session storage is unavailable, the mounted form still retains its mutation state.
  }
}

function subscribeToAttempt(listener: () => void) {
  window.addEventListener(ATTEMPT_EVENT, listener);
  return () => window.removeEventListener(ATTEMPT_EVENT, listener);
}

export function SalesReportRequest({
  operatorId,
  initialPeriod,
  onUnauthorized,
}: {
  operatorId: string;
  initialPeriod: PeriodType;
  onUnauthorized?: () => void;
}) {
  const [period, setPeriod] = useState(initialPeriod);
  const [date, setDate] = useState('');
  const [state, setState] = useState<State>({ kind: 'editable' });
  const currentState = useRef(state);
  const previous = useSyncExternalStore(
    subscribeToAttempt,
    () => getAttempt(operatorId),
    () => null,
  );
  const restored = state.kind === 'editable' ? previous : null;
  const restoredJobId = isReportId(restored) ? restored : null;
  const unresolved = state.kind === 'unknown' || (restored !== null && !restoredJobId);
  const outcome = useRef<HTMLParagraphElement>(null);
  const finished =
    restored !== null ||
    state.kind === 'accepted' ||
    state.kind === 'unknown' ||
    state.kind === 'blocked' ||
    state.kind === 'disabled';

  useEffect(() => {
    if (finished) outcome.current?.focus();
  }, [finished]);

  useEffect(() => {
    if (state.kind !== 'limited' || state.ready) return;
    const timer = setTimeout(
      () => {
        if (currentState.current !== state) return;
        const next = { ...state, ready: true };
        currentState.current = next;
        setState(next);
      },
      Math.max(0, state.retryAt - Date.now()),
    );
    return () => clearTimeout(timer);
  }, [state]);

  function updateState(next: State) {
    // 렌더가 갱신되기 전 들어온 두 번째 제출도 처리 중인 상태를 본다.
    currentState.current = next;
    setState(next);
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const current = currentState.current;
    if (current.kind !== 'editable' && current.kind !== 'limited') return;
    if (getAttempt(operatorId) !== null) return;
    if (current.kind === 'limited' && Date.now() < current.retryAt) return;
    if (current.kind === 'editable' && date && (!isReportDate(date) || date.startsWith('0000-'))) {
      updateState({ kind: 'editable', message: '기준 날짜를 확인해 주세요.' });
      return;
    }

    let request: ReportRequest;
    try {
      request =
        current.kind === 'limited'
          ? current.request
          : { period, date, key: createIdempotencyKey() };
    } catch {
      updateState({
        kind: 'editable',
        message: '요청 키를 만들 수 없습니다. 페이지를 다시 열어 주세요.',
      });
      return;
    }
    const marker = PENDING_PREFIX + request.key;
    saveAttempt(operatorId, marker);
    updateState({ kind: 'sending' });

    let receipt: Awaited<ReturnType<typeof requestSalesReport>>;
    try {
      receipt = await requestSalesReport(request, operatorId);
    } catch (cause) {
      const failure = requestFailure(cause);
      if (failure.kind !== 'unknown' && getAttempt(operatorId) === marker)
        saveAttempt(operatorId, null);
      if (cause instanceof ApiError && cause.status === 401) onUnauthorized?.();
      if (failure.kind === 'limited') {
        updateState({
          kind: 'limited',
          request,
          retryAt: Date.now() + failure.waitMs,
          ready: false,
        });
      } else if (failure.kind === 'error') {
        updateState({ kind: 'editable', message: failure.message });
      } else {
        updateState({ kind: failure.kind, message: failure.message });
      }
      return;
    }
    if (getAttempt(operatorId) === marker) saveAttempt(operatorId, receipt.jobId);
    updateState({ kind: 'accepted', receipt });
    trackedJobs.track(receipt.jobId);
  }

  return (
    <section aria-label="매출 리포트 생성" className="rounded-md border border-border p-4">
      <h2 className="font-semibold">매출 리포트 생성</h2>
      {!finished && (
        <form onSubmit={(event) => void submit(event)} className="mt-3 space-y-3">
          <p className="text-sm text-muted-fg">
            입력한 날짜가 속한 기간을 요청합니다. 날짜를 비우면 매장 시간대 기준 최근 종료 기간을
            사용합니다.
          </p>
          <div className="flex flex-wrap items-end gap-3">
            <label className="grid gap-1 text-sm">
              생성 기간
              <select
                value={period}
                disabled={state.kind !== 'editable'}
                className="rounded-md border border-border bg-bg px-3 py-2"
                onChange={(event) => {
                  const value = event.currentTarget.value;
                  if (isPeriodType(value)) setPeriod(value);
                }}
              >
                {Object.entries(PERIOD_LABELS).map(([code, label]) => (
                  <option key={code} value={code}>
                    {label}
                  </option>
                ))}
              </select>
            </label>
            <label className="grid gap-1 text-sm">
              기준 날짜 (선택)
              <input
                type="date"
                min="0001-01-01"
                max="9999-12-31"
                value={date}
                disabled={state.kind !== 'editable'}
                className="rounded-md border border-border bg-bg px-3 py-2"
                onChange={(event) => setDate(event.currentTarget.value)}
              />
            </label>
            <Button
              type="submit"
              disabled={state.kind === 'sending' || (state.kind === 'limited' && !state.ready)}
            >
              {state.kind === 'limited'
                ? '같은 요청 다시 보내기'
                : state.kind === 'sending'
                  ? '요청 중…'
                  : '생성 요청'}
            </Button>
          </div>
          {state.kind === 'editable' && state.message && (
            <p role="alert" className="text-sm text-danger">
              {state.message}
            </p>
          )}
          {state.kind === 'limited' && (
            <p role="status" className="text-sm text-muted-fg">
              {state.ready
                ? '같은 요청을 다시 보낼 수 있습니다.'
                : '요청이 많습니다. 잠시 후 같은 요청을 다시 보낼 수 있습니다.'}
            </p>
          )}
        </form>
      )}
      {state.kind === 'accepted' && (
        <div className="mt-3 space-y-2 text-sm">
          <p ref={outcome} tabIndex={-1} role="status">
            리포트 생성 요청을 접수했습니다.
          </p>
          <p>
            {state.receipt.periodType.name} {state.receipt.startDate} ~ {state.receipt.endDate}
          </p>
          <Link
            href={`/jobs/${encodeURIComponent(state.receipt.jobId)}`}
            className="underline underline-offset-4"
          >
            작업 상세
          </Link>
        </div>
      )}
      {(state.kind === 'unknown' || state.kind === 'blocked' || state.kind === 'disabled') && (
        <p ref={outcome} tabIndex={-1} role="alert" className="mt-3 text-sm text-danger">
          {state.message}
        </p>
      )}
      {restoredJobId && (
        <div className="mt-3 space-y-1 text-sm">
          <p ref={outcome} tabIndex={-1} role="status">
            이 탭에서 접수한 리포트 생성 요청이 있습니다.
          </p>
          <Link
            href={`/jobs/${encodeURIComponent(restoredJobId)}`}
            className="underline underline-offset-4"
          >
            작업 상세
          </Link>
        </div>
      )}
      {restored && !restoredJobId && (
        <p ref={outcome} tabIndex={-1} role="alert" className="mt-3 text-sm text-danger">
          이 탭에서 요청한 리포트의 접수 여부를 확인할 수 없습니다.
        </p>
      )}
      {unresolved && (
        <div className="mt-2 flex flex-wrap gap-4 text-sm">
          <Link href="/jobs" className="underline underline-offset-4">
            작업 목록
          </Link>
          <a href="#saved-sales-reports" className="underline underline-offset-4">
            저장된 리포트 목록
          </a>
        </div>
      )}
      {(unresolved || restoredJobId || state.kind === 'accepted') && (
        <details className="mt-3 text-sm">
          <summary className="cursor-pointer">새 요청 준비</summary>
          <p className="my-2 text-muted-fg">
            기존 작업을 확인해 주세요. 같은 기간을 새로 요청하면 작업이 중복될 수 있습니다.
          </p>
          <Button
            type="button"
            variant="secondary"
            onClick={() => {
              saveAttempt(operatorId, null);
              setPeriod(initialPeriod);
              setDate('');
              updateState({ kind: 'editable' });
            }}
          >
            기존 작업을 확인하고 새 요청 준비
          </Button>
        </details>
      )}
    </section>
  );
}
