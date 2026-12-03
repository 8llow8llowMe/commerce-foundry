'use client';

import { createIdempotencyKey } from '@cf/api-client';
import { Button } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useRef, useState, useSyncExternalStore, type FormEvent } from 'react';
import {
  isSourceId,
  PREFLIGHT_ENCODINGS,
  PREFLIGHT_JOBS_HREF,
  type PreflightEncoding,
} from '@/lib/cafe24-preflight/contract';
import {
  registerPreflight,
  registrationIssue,
  UNKNOWN_REGISTRATION,
  type PreflightAttempt,
} from '@/lib/cafe24-preflight/request';
import { trackedJobs } from '@/lib/job/tracked-jobs';

type State =
  | { kind: 'submitting' }
  | { kind: 'error' | 'blocked' | 'unknown'; message: string }
  | { kind: 'limited'; attempt: PreflightAttempt; waitMs: number; waiting: boolean }
  | { kind: 'accepted'; jobId: string };

const sourceHelp = '준비된 파일을 가리키는 소문자 UUIDv7 입력 ID를 입력해 주세요.';
const noSubscription = () => () => {};
const noUnresolvedRegistration = () => false;
const storageKey = (operatorId: string) => `cf.admin.cafe24-preflight.unresolved.${operatorId}`;

function isUnresolved(operatorId: string): boolean {
  try {
    return sessionStorage.getItem(storageKey(operatorId)) === '1';
  } catch {
    return false;
  }
}

function saveUnresolved(operatorId: string, unresolved: boolean): void {
  // 이 탭의 계정별 접수 미확인 표시만 저장한다. 입력 ID, 요청 키, URL은 저장하지 않는다.
  try {
    if (unresolved) sessionStorage.setItem(storageKey(operatorId), '1');
    else sessionStorage.removeItem(storageKey(operatorId));
  } catch {
    // 저장소를 사용할 수 없는 경우 현재 화면의 요청 상태로 재전송을 막는다.
  }
}

export function PreflightRegistration({ operatorId }: { operatorId: string }) {
  const [sourceId, setSourceId] = useState('');
  const [encoding, setEncoding] = useState<PreflightEncoding>('UTF_8');
  const [state, setState] = useState<State | null>(null);
  const [sourceInvalid, setSourceInvalid] = useState(false);
  const [openedList, setOpenedList] = useState(false);
  const inFlight = useRef(false);
  const unresolved = useSyncExternalStore(
    noSubscription,
    () => isUnresolved(operatorId),
    noUnresolvedRegistration,
  );
  const view: State | null =
    state ?? (unresolved ? { kind: 'unknown', message: UNKNOWN_REGISTRATION } : null);
  const busy = view?.kind === 'submitting';
  const limited = view?.kind === 'limited';
  const blocked = view?.kind === 'blocked';

  useEffect(() => {
    if (state?.kind !== 'limited' || !state.waiting) return;
    const timer = window.setTimeout(() => setState({ ...state, waiting: false }), state.waitMs);
    return () => window.clearTimeout(timer);
  }, [state]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (
      inFlight.current ||
      busy ||
      view?.kind === 'unknown' ||
      view?.kind === 'accepted' ||
      blocked ||
      (view?.kind === 'limited' && view.waiting) ||
      (!view && isUnresolved(operatorId))
    ) {
      return;
    }
    if (!isSourceId(sourceId)) {
      setSourceInvalid(true);
      return;
    }
    const attempt =
      view?.kind === 'limited' ? view.attempt : { sourceId, encoding, key: createIdempotencyKey() };
    inFlight.current = true;
    setSourceInvalid(false);
    setState({ kind: 'submitting' });
    saveUnresolved(operatorId, true);
    try {
      const jobId = await registerPreflight(attempt, operatorId);
      saveUnresolved(operatorId, false);
      trackedJobs.track(jobId);
      setState({ kind: 'accepted', jobId });
    } catch (cause) {
      const issue = registrationIssue(cause);
      if (issue.kind === 'limited') {
        setState({ kind: 'limited', attempt, waitMs: issue.waitMs, waiting: true });
      } else {
        saveUnresolved(operatorId, issue.kind === 'unknown');
        setState(issue);
      }
    } finally {
      inFlight.current = false;
    }
  }

  if (view?.kind === 'accepted') {
    return (
      <div className="rounded-md border border-border p-4">
        <p role="status" className="text-sm">
          사전 검증 작업을 등록했습니다.
        </p>
        <Link
          href={`/jobs/${view.jobId}`}
          className="mt-2 inline-block text-sm underline underline-offset-4"
        >
          작업 상세 보기
        </Link>
      </div>
    );
  }

  if (view?.kind === 'unknown') {
    return (
      <div className="flex flex-col items-start gap-3 rounded-md border border-border p-4">
        <p role="alert" className="text-sm text-danger">
          {view.message}
        </p>
        <p className="text-sm text-muted-fg">
          같은 요청을 등록하기 전에 작업 목록에서 접수 여부를 확인해 주세요.
        </p>
        <Link
          href={PREFLIGHT_JOBS_HREF}
          target="_blank"
          rel="noopener noreferrer"
          onClick={() => setOpenedList(true)}
          className="text-sm underline underline-offset-4"
        >
          내 사전 검증 작업 확인 (새 탭)
        </Link>
        <Button
          type="button"
          variant="secondary"
          disabled={!openedList}
          onClick={() => {
            saveUnresolved(operatorId, false);
            setSourceId('');
            setEncoding('UTF_8');
            setOpenedList(false);
            setState(null);
          }}
        >
          확인했습니다. 새 요청 작성
        </Button>
      </div>
    );
  }

  return (
    <form noValidate onSubmit={(event) => void submit(event)} className="flex flex-col gap-4">
      <p className="text-sm text-muted-fg">
        미리 준비된 상품 CSV의 형식과 데이터를 검사합니다. 등록한 계정에서 검증 결과를 내려받을 수
        있습니다.
      </p>
      <div className="flex flex-col gap-1">
        <label htmlFor="preflight-source-id" className="text-sm font-medium">
          입력 ID
        </label>
        <input
          id="preflight-source-id"
          type="text"
          required
          maxLength={36}
          value={sourceId}
          disabled={busy || limited || blocked}
          autoComplete="off"
          autoCapitalize="none"
          spellCheck={false}
          aria-invalid={sourceInvalid}
          aria-describedby={sourceInvalid ? 'preflight-source-error' : 'preflight-source-help'}
          className="rounded-md border border-border bg-bg px-3 py-2 text-sm text-fg focus-visible:ring-2 focus-visible:ring-primary"
          onChange={(event) => {
            setSourceId(event.target.value);
            setSourceInvalid(false);
          }}
        />
        <p id="preflight-source-help" className="text-sm text-muted-fg">
          {sourceHelp}
        </p>
        {sourceInvalid && (
          <p id="preflight-source-error" role="alert" className="text-sm text-danger">
            입력 ID의 형식을 확인해 주세요.
          </p>
        )}
      </div>
      <div className="flex flex-col gap-1">
        <label htmlFor="preflight-encoding" className="text-sm font-medium">
          CSV 인코딩
        </label>
        <select
          id="preflight-encoding"
          value={encoding}
          disabled={busy || limited || blocked}
          onChange={(event) => setEncoding(event.target.value === 'MS949' ? 'MS949' : 'UTF_8')}
          className="rounded-md border border-border bg-bg px-3 py-2 text-sm text-fg focus-visible:ring-2 focus-visible:ring-primary"
        >
          <option value="UTF_8">{PREFLIGHT_ENCODINGS.UTF_8}</option>
          <option value="MS949">{PREFLIGHT_ENCODINGS.MS949}</option>
        </select>
      </div>
      <p role="status" className="text-sm text-muted-fg empty:hidden">
        {busy
          ? '사전 검증 작업 등록 중…'
          : limited
            ? view.waiting
              ? '요청이 많습니다. 기다린 뒤 같은 요청을 다시 보낼 수 있습니다.'
              : '같은 요청을 다시 보낼 수 있습니다.'
            : ''}
      </p>
      {(view?.kind === 'error' || blocked) && (
        <p role="alert" className="text-sm text-danger">
          {view.message}
        </p>
      )}
      <div className="flex flex-wrap items-center gap-4">
        <Button type="submit" disabled={busy || blocked || (limited && view.waiting)}>
          {limited ? '같은 요청 다시 보내기' : '사전 검증 등록'}
        </Button>
        <Link href={PREFLIGHT_JOBS_HREF} className="text-sm underline underline-offset-4">
          내 사전 검증 작업
        </Link>
      </div>
    </form>
  );
}
