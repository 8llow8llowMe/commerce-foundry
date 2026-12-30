'use client';

import { ApiError, apiFetch, createIdempotencyKey } from '@cf/api-client';
import { useEffect, useEffectEvent, useRef, useState, useSyncExternalStore } from 'react';
import { accessDeniedOf } from '@/lib/api-errors';
import { JOB_POLL_INTERVAL_MS } from '@/lib/job/detail';
import {
  isUnfinished,
  submissionFailure,
  submitJob,
  type AssistantJob,
  type JobAttempt,
  type JobProblem,
  type JobView,
  type SubmissionFailure,
} from './job-request';
import { createPageReadStore } from './page-read-store';

/** 자동 조회 상한(약 5분). 넘으면 사용자가 "다시 확인"을 눌러야 이어서 읽는다. 탭을 오가도 새로 세지 않는다. */
export const MAX_AUTO_READS = 100;

type Seen<Result> = {
  key: string;
  round: number;
  view: JobView<Result> | null;
  problem: JobProblem | null;
  paused: boolean;
};

export type JobPoll<Result> = {
  /** 마지막으로 확인한 상태. 다시 읽는 동안에도 남긴다. 숨은 탭에서는 null 이다 */
  view: JobView<Result> | null;
  problem: JobProblem | null;
  /** 자동 조회 상한에서 멈췄다 */
  paused: boolean;
  loading: boolean;
  /** 아직 진행 중으로 보고 새 요청을 막는다. 상한 · 조회 실패 뒤에는 풀린다 */
  pending: boolean;
  /** 조회가 멈춰 끝났는지 모른다. 새 요청은 열려 있지만 앞 요청과 겹칠 수 있다 */
  unsettled: boolean;
  /** 같은 작업을 GET 으로 다시 읽는다. 다시 접수하지 않는다 */
  refresh: () => void;
};

/**
 * 접수한 작업의 진행 조회. 바로 한 번 읽고, 끝나지 않았으면 응답을 받은 뒤 3초 뒤에 다시 읽는다.
 * `onLost` 는 이 세션의 결과가 아니라고 답한 때(401 · 403 · 404) 부른다.
 */
export function useAssistantJobPoll<Body extends object, Result>(
  job: AssistantJob<Body, Result>,
  id: string | null,
  onLost?: () => void,
): JobPoll<Result> {
  const [page] = useState(createPageReadStore);
  const version = useSyncExternalStore(page.subscribe, page.getSnapshot, () => 0);
  const [round, setRound] = useState(0);
  const [seen, setSeen] = useState<Seen<Result> | null>(null);
  const key = id === null || version === null ? null : `${id}:${version}`;
  const lose = useEffectEvent(() => onLost?.());
  const spent = useRef({ of: '', reads: 0 });

  useEffect(() => {
    if (id === null || key === null) return;
    const controller = new AbortController();
    const { signal } = controller;
    let timer: number | undefined;
    const of = `${id}:${round}`;
    if (spent.current.of !== of) spent.current = { of, reads: 0 };
    const budget = spent.current;
    const save = (next: Partial<Seen<Result>>) =>
      setSeen((previous) => ({
        key,
        round,
        view: previous?.key === key ? previous.view : null,
        problem: null,
        paused: false,
        ...next,
      }));
    const read = async () => {
      budget.reads += 1;
      try {
        const data = await apiFetch<unknown>(`${job.path}/${encodeURIComponent(id)}`, {
          cache: 'no-store',
          signal,
        });
        if (signal.aborted) return;
        const view = job.readView(data, id);
        if (view === null) {
          save({ problem: 'invalid' });
          return;
        }
        const unfinished = isUnfinished(view);
        const paused = unfinished && budget.reads >= MAX_AUTO_READS;
        save({ view, paused });
        if (unfinished && !paused) timer = window.setTimeout(read, JOB_POLL_INTERVAL_MS);
      } catch (cause) {
        if (signal.aborted) return;
        const lost =
          accessDeniedOf(cause) ??
          (cause instanceof ApiError && cause.kind === 'notFound' ? 'notFound' : null);
        if (lost === null) {
          save({ problem: 'failed' });
          return;
        }
        lose();
        save({ view: null, problem: lost });
      }
    };
    void read();
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [job, id, key, round]);

  const current = seen !== null && seen.key === key ? seen : null;
  const loading = key !== null && current?.round !== round;
  const view = current?.view ?? null;
  const problem = current?.problem ?? null;
  const paused = current?.paused ?? false;
  const unfinished = view === null || isUnfinished(view);
  return {
    view,
    problem,
    paused,
    loading,
    pending:
      id !== null &&
      (key === null || loading || (unfinished && problem === null && paused === false)),
    unsettled: !loading && unfinished && (paused || problem === 'failed' || problem === 'invalid'),
    refresh: () => {
      if (!loading && (problem !== null || paused)) setRound((value) => value + 1);
    },
  };
}

export type IntakeState<Body> =
  | { kind: 'editable'; message?: string; input?: boolean }
  | { kind: 'sending'; recheck: boolean; body: Body }
  | { kind: 'unknown'; message: string; body: Body }
  /** `body` 는 보관한 시도의 본문이다. 입력을 바꿔 버렸으면 null */
  | { kind: 'limited'; retryAt: number; ready: boolean; recheck: boolean; body: Body | null }
  | { kind: 'locked'; reason: 'disabled' | 'forbidden' | 'session' | 'signedOut'; message: string };

/**
 * 접수와 그 뒤의 진행 조회. 접수 규칙은 `HomeAssistantQuestionIntake` 와 같다 —
 * 시도(본문 + 키)는 결과를 모르는 실패와 429 뒤에만 이 화면의 메모리에 남고, 자동으로 다시 보내지 않는다.
 */
export function useAssistantJobRequest<Body extends object, Result>(
  job: AssistantJob<Body, Result>,
  operatorId: string,
) {
  const [state, setState] = useState<IntakeState<Body>>({ kind: 'editable' });
  /** 접수된 마지막 작업. 다른 계정의 결과일 수 있다는 답을 받으면 보낸 본문만 지운다 */
  const [accepted, setAccepted] = useState<{ id: string; body: Body | null } | null>(null);
  const poll = useAssistantJobPoll(job, accepted?.id ?? null, () =>
    setAccepted((previous) => previous && { ...previous, body: null }),
  );
  // 렌더가 반영되기 전에 들어온 클릭도 지금 상태를 보게 한다(이전 렌더의 클로저를 믿지 않는다).
  const currentState = useRef(state);
  const busy = useRef(false);
  const pending = useRef(false);
  const retained = useRef<JobAttempt<Body> | null>(null);
  const controller = useRef<AbortController | null>(null);

  useEffect(() => {
    pending.current = poll.pending;
  }, [accepted, poll.pending]);

  useEffect(
    () => () => {
      // 화면을 떠나면 진행 중인 요청을 끊는다. 끊긴 요청은 상태를 바꾸지 않는다.
      controller.current?.abort();
    },
    [],
  );

  function update(next: IntakeState<Body>) {
    currentState.current = next;
    setState(next);
  }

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

  /** 입력을 바꾸기 전에 부른다. 이전 시도와 다른 요청이므로 보관한 키를 버린다. 요청 중이면 false. */
  function edit(): boolean {
    const current = currentState.current;
    if (busy.current || current.kind === 'locked') return false;
    retained.current = null;
    if (current.kind === 'limited') update({ ...current, recheck: false, body: null });
    else update({ kind: 'editable' });
    return true;
  }

  /** `prepare` 는 새 시도가 필요할 때만 부른다. 문자열이면 입력 오류라 보내지 않는다. 접수되면 true. */
  async function send(prepare: () => Body | string): Promise<boolean> {
    const current = currentState.current;
    if (busy.current || current.kind === 'locked') return false;
    if (current.kind === 'limited' && Date.now() < current.retryAt) return false;
    let attempt = retained.current;
    const recheck =
      attempt !== null &&
      (current.kind === 'unknown' || (current.kind === 'limited' && current.recheck));
    // 이미 보낸 요청의 확인은 앞 작업이 돌고 있어도 막지 않는다. 늦어지면 같은 키가 새 작업을 만들 수 있다.
    if (pending.current && !recheck) return false;
    if (attempt === null) {
      const body = prepare();
      if (typeof body === 'string') {
        update({ kind: 'editable', message: body, input: true });
        return false;
      }
      attempt = { body, key: createIdempotencyKey() };
    }
    busy.current = true;
    retained.current = attempt;
    const request = new AbortController();
    controller.current = request;
    update({ kind: 'sending', recheck, body: attempt.body });
    try {
      const id = await submitJob(job, attempt, operatorId, request.signal);
      if (request.signal.aborted) return false;
      retained.current = null;
      // 진행 조회가 렌더에 반영되기 전의 재클릭도 새 요청으로 보지 않게 먼저 막는다.
      pending.current = true;
      setAccepted({ id, body: attempt.body });
      update({ kind: 'editable' });
      return true;
    } catch (cause) {
      if (request.signal.aborted) return false;
      const failure = submissionFailure(cause, job.copy);
      if (failure.kind !== 'unknown' && failure.kind !== 'limited') retained.current = null;
      // 지금 세션으로는 앞서 보인 결과도 볼 수 없다.
      if (['session', 'signedOut', 'forbidden'].includes(failure.kind)) setAccepted(null);
      update(failedState(failure, attempt.body, recheck));
      return false;
    } finally {
      if (controller.current === request) controller.current = null;
      busy.current = false;
    }
  }

  return { state, accepted, poll, edit, send };
}

function failedState<Body>(
  failure: SubmissionFailure,
  body: Body,
  recheck: boolean,
): IntakeState<Body> {
  switch (failure.kind) {
    case 'unknown':
      return { kind: 'unknown', message: failure.message, body };
    case 'limited':
      return {
        kind: 'limited',
        retryAt: Date.now() + failure.waitMs,
        ready: false,
        recheck,
        body,
      };
    case 'retry':
      return { kind: 'editable', message: failure.message };
    case 'input':
      return { kind: 'editable', message: failure.message, input: true };
    default:
      return { kind: 'locked', reason: failure.kind, message: failure.message };
  }
}
