import { createIdempotencyKey } from '@cf/api-client';
import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { trackedJobs } from '@/lib/job/tracked-jobs';
import { registerIssue, type Attempt, type IssueNotice } from './request';

/** `unsure` — 앞서 보낸 결과를 한 번이라도 확인하지 못했다. 다시 보낸 요청이 거절돼도 첫 요청의 결과는 여전히 모른다 */
type SentAttempt = Attempt & { unsure: boolean };

export type JobRequestView =
  | { kind: 'submitting' }
  | IssueNotice
  | { kind: 'limited'; attempt: SentAttempt; waitMs: number; waiting: boolean }
  /** `attempt` 가 null 이면 화면을 다시 연 것이라 같은 요청을 다시 보낼 수 없다. `refused` 는 다시 보낸 요청이 거절된 이유다 */
  | { kind: 'unknown'; attempt: SentAttempt | null; refused?: IssueNotice }
  | { kind: 'accepted'; jobId: string };

const noSubscription = () => () => {};

function isUnresolved(storageKey: string): boolean {
  try {
    return sessionStorage.getItem(storageKey) === '1';
  } catch {
    return false;
  }
}

function saveUnresolved(storageKey: string, unresolved: boolean): void {
  // 접수 미확인 표시만 저장한다. 요청 키와 확인 주소는 저장하지 않는다.
  try {
    if (unresolved) sessionStorage.setItem(storageKey, '1');
    else sessionStorage.removeItem(storageKey);
  } catch {
    // 저장소를 쓸 수 없으면 현재 화면의 상태로만 다시 보내기를 막는다.
  }
}

/**
 * 취득 · 반영 작업 등록 한 건의 상태. 자동으로 다시 보내지 않는다. 결과를 모르면 운영자가 작업 목록을 확인한 뒤
 * 같은 키 · 같은 내용으로 다시 보낸다 — 아직 진행 중인 작업이 있으면 서버가 그 작업을 돌려준다.
 */
export function useJobRequest({
  storageKey,
  send,
  onIssue,
}: {
  storageKey: string;
  send: (attempt: Attempt) => Promise<string>;
  onIssue?: (issue: IssueNotice) => void;
}) {
  // undefined 는 이 화면에서 아직 아무것도 하지 않은 상태다. 이때만 앞서 남긴 접수 미확인 표시를 본다
  const [state, setState] = useState<JobRequestView | null>();
  const inFlight = useRef(false);
  const unresolved = useSyncExternalStore(
    noSubscription,
    () => isUnresolved(storageKey),
    () => false,
  );
  const view: JobRequestView | null =
    state === undefined ? (unresolved ? { kind: 'unknown', attempt: null } : null) : state;

  useEffect(() => {
    if (state?.kind !== 'limited' || !state.waiting) return;
    const timer = window.setTimeout(() => setState({ ...state, waiting: false }), state.waitMs);
    return () => window.clearTimeout(timer);
  }, [state]);

  async function submit(attempt: SentAttempt) {
    if (inFlight.current) return;
    inFlight.current = true;
    setState({ kind: 'submitting' });
    saveUnresolved(storageKey, true);
    try {
      const jobId = await send(attempt);
      saveUnresolved(storageKey, false);
      trackedJobs.track(jobId);
      setState({ kind: 'accepted', jobId });
    } catch (cause) {
      const issue = registerIssue(cause);
      saveUnresolved(storageKey, issue.kind === 'unknown' || attempt.unsure);
      if (issue.kind === 'unknown') {
        setState({ kind: 'unknown', attempt: { ...attempt, unsure: true } });
      } else if (issue.kind === 'limited') {
        setState({ kind: 'limited', attempt, waitMs: issue.waitMs, waiting: true });
      } else {
        // 거절된 것은 다시 보낸 요청이다. 새 요청으로 넘어가지 않게 미확인 상태를 유지한다
        setState(attempt.unsure ? { kind: 'unknown', attempt, refused: issue } : issue);
        onIssue?.(issue);
      }
    } finally {
      inFlight.current = false;
    }
  }

  return {
    view,
    /** 새 요청. 앞 요청의 결과를 모르거나 이미 접수됐으면 보내지 않는다 */
    start: (id: string, shas?: readonly string[]) => {
      if (view ? view.kind !== 'error' : isUnresolved(storageKey)) return;
      void submit({ id, key: createIdempotencyKey(), shas, unsure: false });
    },
    /** 같은 키 · 같은 내용으로 다시 보낸다 */
    resend: () => {
      if (view?.kind === 'limited' && view.waiting) return;
      if ((view?.kind === 'limited' || view?.kind === 'unknown') && view.attempt) {
        void submit(view.attempt);
      }
    },
    /** 접수되지 않은 것이 확실한 앞 요청(거절 · 대기가 끝난 429)의 안내를 거두고 새 요청을 받는다 */
    clear: () => {
      const refused = view?.kind === 'limited' && !view.waiting && !view.attempt.unsure;
      if (view?.kind === 'error' || refused) setState(null);
    },
    /** 작업 목록을 확인했다. 아무것도 보내지 않고 안내만 닫는다 */
    dismiss: () => {
      if (view?.kind !== 'unknown' && !(view?.kind === 'limited' && view.attempt.unsure)) return;
      saveUnresolved(storageKey, false);
      setState(null);
    },
  };
}
