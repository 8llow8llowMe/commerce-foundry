'use client';

import { Button } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useRef, useState, type RefObject } from 'react';
import { periodLength, type Period } from '@/lib/analytics/period';
import { trackedJobs } from '@/lib/job/tracked-jobs';
import {
  currentLatestDate,
  expectedJobCount,
  jobsToTrack,
  RECONCILE_REFRESH,
  RECONCILE_LOOKBACK_DAYS,
  reconcileBounds,
  reconcileFailure,
  reconcilePeriodError,
  requestSettlementReconcile,
  type ReconcileFailure,
  type ReconcilePeriodError,
  type ReconcileReceipt,
} from '@/lib/settlement/reconcile';

const input = 'rounded-md border border-border bg-bg px-2 py-1.5 text-fg';

type State =
  | {
      kind: 'editable';
      error?: ReconcilePeriodError;
      failure?: ReconcileFailure;
      focusFrom?: boolean;
    }
  | { kind: 'confirming'; period: Period }
  | { kind: 'sending'; period: Period }
  | { kind: 'accepted'; period: Period; receipt: ReconcileReceipt };

const jobHref = (jobId: string) => `/jobs/${encodeURIComponent(jobId)}`;
const HINT_ID = 'settlement-reconcile-from-hint';
const ERROR_ID = 'settlement-reconcile-error';

/** 입력 칸의 aria-describedby — 비면 속성을 두지 않는다 */
const describedBy = (...ids: (string | false)[]) => ids.filter(Boolean).join(' ') || undefined;

/**
 * 정산 대사 다시 실행(#221 · BE #219 PR3c). 기본 기간은 지금 조회 중인 매출일 기간이다.
 * 기간을 고르고 한 번 확인한 뒤 보낸다 — 대사가 끝나면 불일치 목록이 바뀔 수 있어서다. 서버가 진행 중 작업을 다시 돌려줘
 * 같은 요청을 다시 보내도 안전하지만, 연타로 요청이 겹치지 않게 보내는 동안은 막는다.
 * `canManage` 가 false(정산 쓰기 권한 없음)면 그리지 않고, 역할을 모르면(null) 보이고 서버 403 에 맡긴다.
 */
export function SettlementReconcileRequest({
  initialPeriod,
  latestDate,
  canManage,
}: {
  initialPeriod: Period;
  /** 한국 시간 어제 — 고를 수 있는 마지막 매출일 */
  latestDate: string;
  canManage: boolean | null;
}) {
  const [from, setFrom] = useState(initialPeriod.from);
  const [to, setTo] = useState(initialPeriod.to);
  const [state, setState] = useState<State>({ kind: 'editable' });
  /** 렌더 전에 들어온 두 번째 클릭도 막는다 */
  const sending = useRef(false);
  const confirmRef = useRef<HTMLParagraphElement>(null);
  const outcomeRef = useRef<HTMLParagraphElement>(null);
  const fromRef = useRef<HTMLInputElement>(null);
  const { earliest, latest } = reconcileBounds(latestDate);

  useEffect(() => {
    if (state.kind === 'confirming') confirmRef.current?.focus();
    if (state.kind === 'accepted' || (state.kind === 'editable' && state.failure))
      outcomeRef.current?.focus();
    // 확인을 취소하거나 새 요청을 준비하면 버튼이 사라진다 — 포커스를 시작일로 돌린다
    if (state.kind === 'editable' && state.focusFrom) fromRef.current?.focus();
  }, [state]);

  if (canManage === false) return null;

  const editing = state.kind === 'editable';
  const tooOldHint = from !== '' && from < earliest;
  const error = state.kind === 'editable' ? state.error : undefined;
  const invalid = (field: 'from' | 'to') => error?.fields.includes(field) ?? false;

  /** 지금 시각 기준으로 기간을 본다. 화면을 그린 뒤 날짜가 바뀌었으면 새로 고침을 덧붙인다 */
  function periodError(period: Period): ReconcilePeriodError | null {
    const today = currentLatestDate();
    const found = reconcilePeriodError(period, today);
    if (!found || today === latestDate) return found;
    return { ...found, message: `${found.message} ${RECONCILE_REFRESH}` };
  }

  /** 날짜를 바꾸면 앞선 검사 오류 · 실패 안내를 지운다 */
  function edit(set: (value: string) => void, value: string) {
    set(value);
    if (state.kind === 'editable' && (state.error || state.failure)) setState({ kind: 'editable' });
  }

  function review() {
    if (state.kind !== 'editable') return;
    const period = { from, to };
    const found = periodError(period);
    setState(found ? { kind: 'editable', error: found } : { kind: 'confirming', period });
  }

  async function send(period: Period) {
    if (sending.current) return;
    // 확인을 띄워 둔 사이 날짜가 바뀌었을 수 있다 — 보내기 직전에 다시 본다
    const found = periodError(period);
    if (found) {
      setState({ kind: 'editable', error: found });
      return;
    }
    sending.current = true;
    setState({ kind: 'sending', period });
    try {
      const receipt = await requestSettlementReconcile(period);
      setState({ kind: 'accepted', period, receipt });
      // 최신 묶음이 맨 앞에 오도록 오래된 것부터 더한다
      for (const jobId of jobsToTrack(receipt).reverse()) trackedJobs.track(jobId);
    } catch (cause) {
      setState({ kind: 'editable', failure: reconcileFailure(cause) });
    } finally {
      sending.current = false;
    }
  }

  return (
    <section aria-labelledby="settlement-reconcile">
      <h2 id="settlement-reconcile" className="text-lg font-semibold">
        대사 다시 실행
      </h2>
      <p className="mt-1 text-sm text-muted-fg">
        지난 매출일의 PG 정산 대사를 다시 실행합니다. 한국 시간 기준 어제까지, 최근{' '}
        {RECONCILE_LOOKBACK_DAYS}일 안의 매출일을 고를 수 있습니다.
      </p>
      <details className="mt-3 rounded-md border border-border p-4 text-sm">
        <summary className="cursor-pointer font-medium">기간을 골라 재대사 요청</summary>
        <div className="mt-3 space-y-3">
          <div className="flex flex-wrap items-end gap-3">
            <label className="grid gap-1">
              재대사 시작일
              <input
                ref={fromRef}
                type="date"
                min={earliest}
                max={latest}
                value={from}
                disabled={!editing}
                aria-invalid={invalid('from') || undefined}
                aria-describedby={describedBy(tooOldHint && HINT_ID, invalid('from') && ERROR_ID)}
                className={input}
                onChange={(event) => edit(setFrom, event.currentTarget.value)}
              />
            </label>
            <label className="grid gap-1">
              재대사 종료일
              <input
                type="date"
                min={earliest}
                max={latest}
                value={to}
                disabled={!editing}
                aria-invalid={invalid('to') || undefined}
                aria-describedby={describedBy(invalid('to') && ERROR_ID)}
                className={input}
                onChange={(event) => edit(setTo, event.currentTarget.value)}
              />
            </label>
            {state.kind !== 'accepted' && (
              <Button type="button" disabled={!editing} onClick={review}>
                재대사 요청
              </Button>
            )}
          </div>
          {tooOldHint && (
            <p id={HINT_ID} className="text-muted-fg">
              시작일이 최근 {RECONCILE_LOOKBACK_DAYS}일보다 앞섭니다. {earliest} 이후로 바꿔 주세요.
            </p>
          )}
          {error && (
            <p id={ERROR_ID} role="alert" className="text-danger">
              {error.message}
            </p>
          )}
          {state.kind === 'editable' && state.failure && (
            <div role="alert" className="space-y-1">
              <p ref={outcomeRef} tabIndex={-1} className="text-danger">
                {state.failure.message}
              </p>
              {state.failure.kind === 'unknown' && <JobsLink />}
            </div>
          )}
          {(state.kind === 'confirming' || state.kind === 'sending') && (
            <Confirm
              period={state.period}
              sending={state.kind === 'sending'}
              confirmRef={confirmRef}
              onConfirm={() => void send(state.period)}
              onCancel={() => setState({ kind: 'editable', focusFrom: true })}
            />
          )}
          {state.kind === 'accepted' && (
            <Accepted
              receipt={state.receipt}
              outcomeRef={outcomeRef}
              onReset={() => setState({ kind: 'editable', focusFrom: true })}
            />
          )}
        </div>
      </details>
    </section>
  );
}

function Confirm({
  period,
  sending,
  confirmRef,
  onConfirm,
  onCancel,
}: {
  period: Period;
  sending: boolean;
  confirmRef: RefObject<HTMLParagraphElement | null>;
  onConfirm: () => void;
  onCancel: () => void;
}) {
  return (
    <div role="group" aria-labelledby="settlement-reconcile-confirm" className="space-y-2">
      <p id="settlement-reconcile-confirm" ref={confirmRef} tabIndex={-1} className="font-medium">
        {period.from} ~ {period.to} ({periodLength(period)}일)의 대사를 다시 실행할까요?
      </p>
      <ul className="list-disc space-y-1 pl-5 text-muted-fg">
        <li>
          7일씩 나눠 작업 {expectedJobCount(period)}개로 접수합니다. 진행과 결과는 작업 화면에서
          확인합니다.
        </li>
        <li>
          대사가 끝나면 “대사 불일치” 목록이 바뀔 수 있습니다. 새 불일치가 생기거나 금액이 바뀐
          불일치가 다시 열릴 수 있습니다.
        </li>
      </ul>
      <div className="flex flex-wrap gap-3">
        <Button type="button" disabled={sending} onClick={onConfirm}>
          {sending ? '요청 중…' : '이 기간으로 요청'}
        </Button>
        <Button type="button" variant="secondary" disabled={sending} onClick={onCancel}>
          취소
        </Button>
      </div>
      {/* 확인 단계부터 비어 있는 채로 두어야 보내기 시작을 읽어 준다 */}
      <p role="status" className="text-muted-fg">
        {sending ? '요청 중…' : ''}
      </p>
    </div>
  );
}

function Accepted({
  receipt,
  outcomeRef,
  onReset,
}: {
  receipt: ReconcileReceipt;
  outcomeRef: RefObject<HTMLParagraphElement | null>;
  onReset: () => void;
}) {
  return (
    <div className="space-y-2">
      <p ref={outcomeRef} role="status" tabIndex={-1} className="font-medium">
        {receipt.dayCount}일 기간을 작업 {receipt.jobs.length}개로 접수했습니다.
      </p>
      <p className="text-muted-fg">
        각 작업에서 진행과 결과를 확인하세요. 이미 진행 중인 같은 기간 작업이 있으면 그 작업을 보여
        줍니다.
      </p>
      <ul className="space-y-1">
        {receipt.jobs.map((job, index) => (
          <li key={`${index}:${job.jobId}`}>
            <Link href={jobHref(job.jobId)} className="underline underline-offset-4">
              작업 {index + 1} · {job.from} ~ {job.to}
            </Link>
          </li>
        ))}
      </ul>
      <div className="flex flex-wrap items-center gap-3">
        <JobsLink />
        <Button type="button" variant="secondary" onClick={onReset}>
          다른 기간 요청
        </Button>
      </div>
    </div>
  );
}

function JobsLink() {
  return (
    <p>
      <Link href="/jobs" className="underline underline-offset-4">
        작업 목록
      </Link>
    </p>
  );
}
