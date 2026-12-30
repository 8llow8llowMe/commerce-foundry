'use client';

import type { Currency } from '@cf/api-client';
import { Button } from '@cf/ui';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useEffect, useId, useRef, useState, useTransition, type FormEvent } from 'react';
import {
  intakeFailure,
  keepsAttempt,
  nextAttempt,
  prepareQuestion,
  QUESTION_CURRENCIES,
  QUESTION_PRESETS,
  submitQuestion,
  type QuestionAttempt,
} from '@/lib/assistant/question-intake';
import { questionResultHref } from '@/lib/assistant/question-result';
import { loginHref } from '@/lib/auth/return-path';
import { SALES_REPORTS_HREF, type PeriodType } from '@/lib/sales-report/query';

type State =
  | { kind: 'editable'; message?: string }
  | { kind: 'noReport' }
  | { kind: 'sending'; stage: 'observation' | 'submission'; recheck: boolean }
  | { kind: 'unknown'; message: string }
  | { kind: 'limited'; retryAt: number; ready: boolean }
  | { kind: 'locked'; reason: 'disabled' | 'forbidden' | 'session' | 'signedOut'; message: string }
  | { kind: 'opening' };

const linkClass = 'inline-flex min-h-10 items-center text-sm text-fg underline underline-offset-4';
const lockedButton = 'aria-disabled:cursor-not-allowed aria-disabled:opacity-50';

function progressText(state: State): string {
  if (state.kind === 'sending') {
    return state.stage === 'observation'
      ? '근거가 될 매출 리포트를 확인하는 중입니다.'
      : '질문을 보내는 중입니다.';
  }
  if (state.kind === 'opening') return '질문 결과 화면을 여는 중입니다.';
  if (state.kind === 'limited') {
    return state.ready
      ? '다시 보낼 수 있습니다.'
      : '요청이 많습니다. 잠시 후 다시 보낼 수 있습니다.';
  }
  return '';
}

export function HomeAssistantQuestionIntake({
  operatorId,
  canOpenReports,
}: {
  operatorId: string;
  canOpenReports: boolean;
}) {
  const router = useRouter();
  const namePrefix = useId();
  const [period, setPeriod] = useState<PeriodType>('DAILY');
  const [currency, setCurrency] = useState<Currency>('KRW');
  const [state, setState] = useState<State>({ kind: 'editable' });
  // 렌더가 반영되기 전에 들어온 클릭도 지금 상태를 보게 한다(이전 렌더의 state 클로저를 믿지 않는다).
  const currentState = useRef<State>(state);
  const [, startOpening] = useTransition();
  // 요청 중이거나 결과 화면으로 이동 중이면 true. 이동이 시작되면 다시 풀지 않는다.
  const busy = useRef(false);
  // 결과를 모르는 실패 · 요청 제한 뒤에만 남는 시도(본문 + 키). 이 화면 인스턴스 안에서만 보관한다 —
  // 새로 고침하거나 화면을 떠나면 사라지므로, 그 뒤 다시 보내면 새 키라 새 질문이 될 수 있다.
  const retained = useRef<QuestionAttempt | null>(null);
  const controller = useRef<AbortController | null>(null);
  const notice = useRef<HTMLParagraphElement>(null);

  useEffect(
    () => () => {
      // 화면을 떠나면 진행 중인 요청을 끊는다. 끊긴 요청은 상태를 바꾸지 않는다.
      controller.current?.abort();
    },
    [],
  );

  function updateState(next: State) {
    currentState.current = next;
    setState(next);
  }

  useEffect(() => {
    if (state.kind === 'limited' && !state.ready) {
      const timer = setTimeout(
        () => {
          if (currentState.current === state) updateState({ ...state, ready: true });
        },
        Math.max(0, state.retryAt - Date.now()),
      );
      return () => clearTimeout(timer);
    }
    if (
      (state.kind === 'editable' && state.message) ||
      state.kind === 'noReport' ||
      state.kind === 'unknown' ||
      state.kind === 'locked'
    ) {
      notice.current?.focus();
    }
  }, [state]);

  function choose(update: () => void) {
    if (busy.current) return;
    // 선택을 바꾸면 이전 시도와 다른 질문이다. 보관한 키를 버린다.
    retained.current = null;
    update();
    const current = currentState.current;
    if (current.kind !== 'locked' && current.kind !== 'limited') updateState({ kind: 'editable' });
  }

  async function send() {
    const current = currentState.current;
    if (busy.current || current.kind === 'locked' || current.kind === 'opening') return;
    if (current.kind === 'limited' && Date.now() < current.retryAt) return;
    busy.current = true;
    const request = new AbortController();
    controller.current = request;
    let stage: 'observation' | 'submission' = 'observation';
    let opening = false;
    try {
      let attempt = retained.current;
      const recheck = current.kind === 'unknown' && attempt !== null;
      if (attempt === null) {
        updateState({ kind: 'sending', stage, recheck });
        const body = await prepareQuestion(period, currency, request.signal);
        if (request.signal.aborted) return;
        if (body === null) {
          updateState({ kind: 'noReport' });
          return;
        }
        attempt = nextAttempt(null, body);
      }
      // 접수 결과를 모르게 되면 같은 화면에서 같은 시도로 다시 확인할 수 있게 보내기 전에 보관한다.
      retained.current = attempt;
      stage = 'submission';
      updateState({ kind: 'sending', stage, recheck });
      const questionId = await submitQuestion(attempt, operatorId, request.signal);
      if (request.signal.aborted) return;
      retained.current = null;
      opening = true;
      updateState({ kind: 'opening' });
      startOpening(() => router.push(questionResultHref(questionId)));
    } catch (cause) {
      if (request.signal.aborted) return;
      const failure = intakeFailure(cause, stage);
      if (!keepsAttempt(failure)) retained.current = null;
      if (failure.kind === 'limited') {
        updateState({ kind: 'limited', retryAt: Date.now() + failure.waitMs, ready: false });
      } else if (failure.kind === 'retry') {
        updateState({ kind: 'editable', message: failure.message });
      } else if (failure.kind === 'unknown') {
        updateState({ kind: 'unknown', message: failure.message });
      } else {
        updateState({ kind: 'locked', reason: failure.kind, message: failure.message });
      }
    } finally {
      if (controller.current === request) controller.current = null;
      // 결과 화면으로 이동 중이면 잠금을 유지해 같은 틱의 재클릭이 새 질문을 만들지 못하게 한다.
      if (!opening) busy.current = false;
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void send();
  }

  if (state.kind === 'locked') {
    return (
      <div className="mt-2 flex flex-col items-start gap-1">
        <p ref={notice} tabIndex={-1} role="alert" className="text-danger">
          {state.message}
        </p>
        {state.reason === 'signedOut' && (
          <Link href={loginHref('/')} prefetch={false} className={linkClass}>
            다시 로그인
          </Link>
        )}
      </div>
    );
  }

  const sending = state.kind === 'sending' || state.kind === 'opening';
  const waiting = sending || (state.kind === 'limited' && !state.ready);
  const rechecking = state.kind === 'unknown' || (state.kind === 'sending' && state.recheck);

  return (
    <form onSubmit={submit} aria-label="운영 비서 질문 접수" className="mt-2 flex flex-col gap-3">
      <p className="text-muted-fg">
        여기서는 정해진 질문만 할 수 있습니다. 가장 최근에 끝난 기간의 저장된 매출 리포트를 근거로
        답합니다.
      </p>
      <fieldset className="flex flex-col gap-1">
        <legend className="mb-1 font-medium">질문</legend>
        {QUESTION_PRESETS.map((preset) => (
          <label key={preset.period} className="flex min-h-10 items-center gap-2">
            <input
              type="radio"
              name={namePrefix + '-period'}
              value={preset.period}
              checked={period === preset.period}
              aria-disabled={sending || undefined}
              onChange={() => choose(() => setPeriod(preset.period))}
            />
            {preset.label}
          </label>
        ))}
      </fieldset>
      <fieldset className="flex flex-wrap gap-x-4">
        <legend className="mb-1 font-medium">통화</legend>
        {QUESTION_CURRENCIES.map((option) => (
          <label key={option.currency} className="flex min-h-10 items-center gap-2">
            <input
              type="radio"
              name={namePrefix + '-currency'}
              value={option.currency}
              checked={currency === option.currency}
              aria-disabled={sending || undefined}
              onChange={() => choose(() => setCurrency(option.currency))}
            />
            {option.label}
          </label>
        ))}
      </fieldset>
      {state.kind === 'unknown' && (
        <p ref={notice} tabIndex={-1} role="alert" className="text-danger">
          {state.message}
        </p>
      )}
      {/* 라벨만 바꾸는 한 버튼이다. 다시 확인 중에도 같은 요소라 초점이 남는다. */}
      <Button
        type="submit"
        aria-disabled={waiting || undefined}
        className={'self-start ' + lockedButton}
      >
        {rechecking ? '접수 결과 다시 확인' : '질문 보내기'}
      </Button>
      {state.kind === 'editable' && state.message && (
        <p ref={notice} tabIndex={-1} role="alert" className="text-danger">
          {state.message}
        </p>
      )}
      {state.kind === 'noReport' && (
        <div className="flex flex-col items-start gap-1">
          <p ref={notice} tabIndex={-1} role="alert">
            이 기간에 저장된 매출 리포트가 없어 아직 답할 수 없습니다.
          </p>
          {canOpenReports && (
            <Link href={SALES_REPORTS_HREF} prefetch={false} className={linkClass}>
              매출 리포트 화면
            </Link>
          )}
        </div>
      )}
      <p role="status" aria-atomic="true" className="text-muted-fg empty:sr-only">
        {progressText(state)}
      </p>
    </form>
  );
}
