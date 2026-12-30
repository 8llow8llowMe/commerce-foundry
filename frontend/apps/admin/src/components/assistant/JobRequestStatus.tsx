'use client';

import { Button } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useRef } from 'react';
import { FORBIDDEN_TITLE } from '@/lib/api-errors';
import { SIGNED_OUT, type JobCopy, type JobView } from '@/lib/assistant/job-request';
import type { IntakeState, JobPoll } from '@/lib/assistant/use-job-request';
import { loginHref } from '@/lib/auth/return-path';
import { formatDateTime } from '@/lib/display/text';

const linkClass = 'inline-flex min-h-10 items-center text-sm text-fg underline underline-offset-4';
const waitingButton = 'aria-disabled:cursor-not-allowed aria-disabled:opacity-50';

function LoginLink({ returnTo }: { returnTo: string }) {
  return (
    <Link href={loginHref(returnTo)} prefetch={false} className={linkClass}>
      다시 로그인
    </Link>
  );
}

function intakeProgress(state: IntakeState<unknown>, sending: string): string {
  if (state.kind === 'sending') {
    return state.recheck ? '접수 결과를 다시 확인하는 중입니다.' : sending;
  }
  if (state.kind !== 'limited') return '';
  return state.ready ? '다시 보낼 수 있습니다.' : '요청이 많습니다. 잠시 후 다시 보낼 수 있습니다.';
}

/** 접수의 진행과 실패 안내. 입력 칸의 오류는 그 칸이 보이므로 여기서 뺀다. */
export function IntakeStatus({
  state,
  sending,
  returnTo,
}: {
  state: IntakeState<unknown>;
  sending: string;
  returnTo: string;
}) {
  const notice = useRef<HTMLParagraphElement>(null);
  const message =
    state.kind === 'unknown' ||
    state.kind === 'locked' ||
    (state.kind === 'editable' && !state.input)
      ? state.message
      : undefined;

  useEffect(() => {
    if (message) notice.current?.focus();
  }, [state, message]);

  return (
    <>
      {message && (
        <p ref={notice} tabIndex={-1} role="alert" className="text-danger">
          {message}
        </p>
      )}
      {state.kind === 'locked' && state.reason === 'signedOut' && <LoginLink returnTo={returnTo} />}
      <p role="status" aria-atomic="true" className="text-muted-fg empty:sr-only">
        {intakeProgress(state, sending)}
      </p>
    </>
  );
}

/** 라벨만 바꾸는 한 버튼이다. 다시 확인 중에도 같은 요소라 초점이 남는다. */
export function IntakeButton({
  state,
  poll: { pending, unsettled },
  label,
  describedBy,
}: {
  state: IntakeState<unknown>;
  poll: Pick<JobPoll<unknown>, 'pending' | 'unsettled'>;
  label: string;
  describedBy: string;
}) {
  const rechecking = isRechecking(state);
  const blocked = pending && !rechecking;
  const waiting = blocked || state.kind === 'sending' || (state.kind === 'limited' && !state.ready);
  return (
    <div className="flex flex-col items-start gap-1">
      <Button
        type="submit"
        aria-disabled={waiting || undefined}
        aria-describedby={describedBy}
        className={waitingButton}
      >
        {rechecking ? '접수 결과 다시 확인' : label}
      </Button>
      <p id={describedBy} className="text-muted-fg">
        {blocked
          ? '앞서 보낸 요청을 확인하고 있습니다. 끝난 뒤 새로 보낼 수 있습니다.'
          : rechecking
            ? '같은 요청을 다시 보내 확인합니다. 첫 요청이 접수되지 않았거나 이미 끝났으면 새로 접수되어 AI 비용이 들 수 있습니다.'
            : unsettled
              ? '앞서 보낸 요청이 아직 진행 중일 수 있습니다. 먼저 아래의 ‘다시 확인’을 눌러 주세요. 새로 보내면 AI 비용이 또 들 수 있습니다.'
              : '보낼 때마다 AI 비용이 들 수 있습니다.'}
      </p>
    </div>
  );
}

function isRechecking(state: IntakeState<unknown>): boolean {
  return (
    state.kind === 'unknown' ||
    ((state.kind === 'sending' || state.kind === 'limited') && state.recheck)
  );
}

function viewText({ status, failureNotice, result }: JobView<unknown>): string {
  if (status.code === 'SUCCEEDED' && result === null) {
    return '끝났지만 저장된 결과를 읽을 수 없습니다.';
  }
  return `${status.name} — ${failureNotice ?? status.description}`;
}

function problemText({ problem }: JobPoll<unknown>, notFound: string): string {
  switch (problem) {
    case null:
      return '';
    case 'unauthorized':
      return SIGNED_OUT;
    case 'forbidden':
      return FORBIDDEN_TITLE;
    case 'notFound':
      return notFound;
    case 'invalid':
      return '서버 응답을 읽을 수 없습니다. 잠시 후 다시 확인해 주세요.';
    case 'failed':
      return '진행 상태를 불러오지 못했습니다. 잠시 후 다시 확인해 주세요.';
  }
}

/** 접수한 작업의 진행 상태. "다시 확인"은 같은 작업을 다시 읽기만 한다. */
export function JobProgress({
  poll,
  copy,
  returnTo,
}: {
  poll: JobPoll<unknown>;
  copy: Pick<JobCopy, 'notFound'>;
  returnTo: string;
}) {
  const { view, problem, paused, loading } = poll;
  const stopped = problem !== null || paused;
  const status = useRef<HTMLParagraphElement>(null);
  const rechecked = useRef(false);

  useEffect(() => {
    if (stopped || !rechecked.current) return;
    rechecked.current = false;
    // 누른 버튼이 사라지므로 새로 읽은 상태로 초점을 옮긴다.
    if (view) status.current?.focus();
  }, [stopped, view]);

  let text = view ? viewText(view) : '';
  if (loading && stopped) text = '다시 확인하는 중입니다.';
  else if (loading && !view) text = '진행 상태를 확인하는 중입니다.';
  else if (paused) text = '아직 끝나지 않았습니다. 자동 확인을 멈췄습니다.';
  else if (view && problem) text = `마지막으로 확인한 상태: ${text}`;

  return (
    <div className="flex flex-col items-start gap-1">
      <p
        ref={status}
        tabIndex={-1}
        role="status"
        aria-atomic="true"
        className="wrap-anywhere empty:sr-only"
      >
        {text}
      </p>
      {view?.retryScheduledAt && (
        <p className="text-muted-fg">
          다시 시도할 시각(이 기기 기준){' '}
          <time dateTime={view.retryScheduledAt}>{formatDateTime(view.retryScheduledAt)}</time>
        </p>
      )}
      <p role="alert" aria-atomic="true" className="text-danger empty:sr-only">
        {loading ? '' : problemText(poll, copy.notFound)}
      </p>
      {!loading && problem === 'unauthorized' && <LoginLink returnTo={returnTo} />}
      {stopped && (
        <Button
          variant="secondary"
          aria-disabled={loading || undefined}
          className={waitingButton}
          onClick={() => {
            rechecked.current = true;
            poll.refresh();
          }}
        >
          다시 확인
        </Button>
      )}
    </div>
  );
}
