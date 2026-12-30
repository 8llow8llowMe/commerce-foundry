'use client';

import { apiFetch } from '@cf/api-client';
import { Button, cx } from '@cf/ui';
import {
  useCallback,
  useEffect,
  useId,
  useRef,
  useState,
  type FormEvent,
  type ReactNode,
  type Ref,
} from 'react';
import {
  FORBIDDEN_INLINE,
  FORBIDDEN_TITLE,
  SESSION_EXPIRED_ON_SAVE,
  type AccessDenied,
} from '@/lib/api-errors';
import { formatDateTime } from '@/lib/display/text';
import { CONVERSATION_OPERATOR_HEADER } from '@/lib/support/conversations';
import {
  confirmsHoldWrite,
  HOLD_REASONS,
  HOLD_RESULT_UNKNOWN,
  holdReadFailure,
  holdWritePath,
  parseRetentionHolds,
  RELEASE_REASONS,
  retentionHoldFailure,
  retentionHoldsPath,
  type HoldAction,
  type HoldReason,
  type HoldWrite,
  type ReleaseReason,
  type RetentionHold,
  type RetentionHolds,
} from '@/lib/support/retention-hold';

type ReadResult = { kind: 'ready'; holds: RetentionHolds } | { kind: 'failed'; message: string };
type Notice = { tone: 'status' | 'alert'; text: string };

const OTHERS_STILL_WORK = '상담의 다른 기능은 그대로 쓸 수 있습니다.';
const READ_FAILED = `보류 상태를 불러오지 못했습니다. ${OTHERS_STILL_WORK}`;
const READ_FORBIDDEN = `${FORBIDDEN_TITLE} ${OTHERS_STILL_WORK}`;
const READ_LIMITED = `${READ_FAILED} 요청이 많아 잠시 뒤에 다시 불러올 수 있습니다.`;
const REASON_REQUIRED = '사유를 선택해 주세요.';
const ARIA_DISABLED = 'aria-disabled:cursor-not-allowed aria-disabled:opacity-50';

const ACTIONS = {
  place: { label: '보류 걸기', legend: '보류 사유', reasons: HOLD_REASONS },
  release: { label: '보류 풀기', legend: '해제 사유', reasons: RELEASE_REASONS },
} as const satisfies Record<HoldAction, unknown>;

/**
 * 상담 본문 삭제 보류(#223 · BE #470). 상세 · 메시지 조회와 따로 읽고, 실패는 이 영역 안에서만 보인다.
 * 상태를 모르면(읽는 중 · 실패) 이전 값도 버튼도 두지 않는다 — "보류 없음"으로 잘못 읽히지 않게.
 * 쓰기는 읽기가 끝난 뒤에만 열리고 보내는 동안 다시 읽지 않으므로, 옛 조회가 쓰기 결과를 덮지 못한다.
 */
export function ConversationRetentionHold({
  ref,
  conversationId,
  operatorId,
  canWrite,
  onWriteForbidden,
  onReadDenied,
  onReadMissing,
}: {
  ref?: Ref<HTMLElement>;
  conversationId: string;
  operatorId: string | null;
  canWrite: boolean;
  onWriteForbidden: () => void;
  onReadDenied: (denied: AccessDenied, sessionChanged?: boolean) => void;
  onReadMissing: () => void;
}) {
  const id = useId();
  const [request, setRequest] = useState(0);
  const [read, setRead] = useState<{ request: number; result: ReadResult } | null>(null);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [formOpen, setFormOpen] = useState(false);
  const [reason, setReason] = useState<HoldReason | ReleaseReason | null>(null);
  const [fieldError, setFieldError] = useState<{ text: string } | null>(null);
  const [pending, setPending] = useState(false);
  /** 새로고침으로 읽은 요청 번호. 결과를 늘 있는 status 영역에 알린다 */
  const [refreshed, setRefreshed] = useState<number | null>(null);
  const [readCoolingDown, coolDownRead] = useCooldown();
  const [writeCoolingDown, coolDownWrite] = useCooldown();
  const sending = useRef(false);
  const mounted = useRef(false);
  const restoreOpenFocus = useRef(false);
  const noticeRef = useRef<HTMLParagraphElement>(null);
  const formRef = useRef<HTMLFormElement>(null);
  const buttonsRef = useRef<HTMLDivElement>(null);

  const result = read?.request === request ? read.result : null;
  const holds = result?.kind === 'ready' ? result.holds : null;
  const activeHold = holds?.activeHold ?? null;
  const action = ACTIONS[activeHold ? 'release' : 'place'];
  const refreshBlocked = !result || pending || readCoolingDown;

  useEffect(() => {
    // 영역이 사라진 뒤(계정 전환 · 화면 이동) 끝난 쓰기는 아무것도 바꾸지 않는다
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const save = (result: ReadResult) => setRead({ request, result });
    apiFetch<unknown>(retentionHoldsPath(conversationId), {
      signal: controller.signal,
      cache: 'no-store',
      headers: operatorId ? { [CONVERSATION_OPERATOR_HEADER]: operatorId } : undefined,
    }).then(
      (body) => {
        if (controller.signal.aborted) return;
        const holds = parseRetentionHolds(body, conversationId);
        save(holds ? { kind: 'ready', holds } : { kind: 'failed', message: READ_FAILED });
      },
      (cause: unknown) => {
        if (controller.signal.aborted) return;
        const failure = holdReadFailure(cause);
        switch (failure.kind) {
          case 'unauthorized':
            onReadDenied('unauthorized', failure.sessionChanged);
            break;
          case 'missing':
            onReadMissing();
            break;
          case 'forbidden':
            save({ kind: 'failed', message: READ_FORBIDDEN });
            break;
          case 'rateLimited':
            coolDownRead(failure.retryAfterSec);
            save({ kind: 'failed', message: READ_LIMITED });
            break;
          default:
            save({ kind: 'failed', message: READ_FAILED });
        }
      },
    );
    return () => controller.abort();
  }, [conversationId, operatorId, request, onReadDenied, onReadMissing, coolDownRead]);

  // 보내는 동안 답장을 쓰기 시작했으면 초점을 빼앗지 않는다. 안내는 role 로 읽힌다
  useEffect(() => {
    if (notice && canMoveFocus(buttonsRef.current)) noticeRef.current?.focus();
  }, [notice]);

  useEffect(() => {
    if (formOpen) focusReason(formRef.current);
    else if (restoreOpenFocus.current) buttonsRef.current?.querySelector('button')?.focus();
    restoreOpenFocus.current = false;
  }, [formOpen]);

  useEffect(() => {
    if (fieldError && canMoveFocus(buttonsRef.current)) focusReason(formRef.current);
  }, [fieldError]);

  /** 폼을 닫고 처음부터 다시 읽는다. 쓰기 뒤 안내는 지우지 않는다 */
  function reload() {
    setFormOpen(false);
    setRequest((value) => value + 1);
  }

  function refresh() {
    if (refreshBlocked) return;
    // 새로 읽은 상태와 어긋날 수 있는 이전 안내는 지운다. 읽기 실패를 다시 읽을 때는 쓰기 안내가 아직 필요하다
    if (holds) setNotice(null);
    setRefreshed(request + 1);
    reload();
  }

  function openForm() {
    setReason(null);
    setFieldError(null);
    setRefreshed(null);
    // 전송이 막혀 있는 동안에는 그 이유를 남긴다
    if (!writeCoolingDown) setNotice(null);
    setFormOpen(true);
  }

  function cancel() {
    if (sending.current) return;
    restoreOpenFocus.current = true;
    setFormOpen(false);
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (sending.current || !operatorId || !canWrite || !holds || writeCoolingDown) return;
    if (!reason) {
      setFieldError({ text: REASON_REQUIRED });
      return;
    }
    // 폼은 지금 상태에 맞는 사유만 보인다
    const write = (
      activeHold
        ? { action: 'release', holdId: activeHold.holdId, reason }
        : { action: 'place', reason }
    ) as HoldWrite;
    sending.current = true;
    setPending(true);
    setNotice(null);
    setFieldError(null);
    try {
      const body = await apiFetch<unknown>(holdWritePath(conversationId, write), {
        method: 'POST',
        json: { reason },
        headers: { [CONVERSATION_OPERATOR_HEADER]: operatorId },
      });
      if (!mounted.current) return;
      const saved = parseRetentionHolds(body, conversationId);
      if (!saved || !confirmsHoldWrite(saved, write)) {
        setNotice({ tone: 'alert', text: HOLD_RESULT_UNKNOWN });
        reload();
        return;
      }
      setRead({ request, result: { kind: 'ready', holds: saved } });
      setFormOpen(false);
      setNotice({ tone: 'status', text: savedText(write.action, saved) });
    } catch (cause: unknown) {
      if (!mounted.current) return;
      const failure = retentionHoldFailure(write.action, cause);
      switch (failure.kind) {
        case 'unauthorized':
          if (failure.sessionChanged) onReadDenied('unauthorized', true);
          else setNotice({ tone: 'alert', text: SESSION_EXPIRED_ON_SAVE });
          break;
        case 'missing':
          onReadMissing();
          break;
        case 'forbidden':
          setFormOpen(false);
          setNotice({ tone: 'alert', text: FORBIDDEN_INLINE });
          onWriteForbidden();
          break;
        case 'field':
          setFieldError({ text: failure.message });
          break;
        case 'rateLimited':
          coolDownWrite(failure.retryAfterSec);
          setNotice({ tone: 'alert', text: failure.message });
          break;
        case 'rejected':
          setNotice({ tone: 'alert', text: failure.message });
          break;
        default:
          setNotice({ tone: 'alert', text: failure.message });
          reload();
      }
    } finally {
      sending.current = false;
      setPending(false);
    }
  }

  return (
    <section
      ref={ref}
      aria-labelledby="conversation-retention-hold"
      className="rounded-md border border-border p-4 text-sm"
    >
      <h2 id="conversation-retention-hold" className="text-base font-semibold">
        본문 삭제 보류
      </h2>
      {notice && (
        <p
          ref={noticeRef}
          tabIndex={-1}
          role={notice.tone}
          className="mt-3 rounded-md bg-muted px-4 py-3"
        >
          {notice.text}
        </p>
      )}
      {/* 늘 두는 알림 영역 — 문구를 새로 넣을 때 읽힌다. 비어 있으면 자리를 차지하지 않는다 */}
      <p role="status" className="mt-3 text-muted-fg empty:sr-only">
        {!result && '보류 상태를 불러오는 중…'}
        {holds && refreshed === request && refreshedText(holds)}
      </p>
      {result?.kind === 'failed' && (
        <p role="alert" className="mt-3 text-danger">
          {result.message}
        </p>
      )}
      {holds && <CurrentHold holds={holds} operatorId={operatorId} />}

      {holds && !canWrite && (
        <p className="mt-3 text-muted-fg">보류를 걸거나 풀 권한이 없습니다.</p>
      )}
      {holds && canWrite && formOpen && (
        <form
          ref={formRef}
          noValidate
          onSubmit={(event) => void submit(event)}
          onKeyDown={(event) => {
            if (event.key !== 'Escape') return;
            event.preventDefault();
            cancel();
          }}
          className="mt-4 flex flex-col gap-3 rounded-md border border-border p-4"
        >
          {/* 보내는 동안 disabled 로 바꾸면 초점이 빠진다. 영역이 사라질 때 이어 줄 수 있게 남긴다 */}
          <fieldset
            aria-disabled={pending}
            aria-describedby={fieldError ? `${id}-reason-error` : undefined}
          >
            <legend className="font-medium">{action.legend}</legend>
            <div className="mt-2 flex flex-wrap gap-x-4 gap-y-2">
              {action.reasons.map(([code, label]) => (
                <label key={code} className="flex items-center gap-1">
                  <input
                    type="radio"
                    name={`${id}-reason`}
                    value={code}
                    checked={reason === code}
                    onChange={() => {
                      if (sending.current) return;
                      setReason(code);
                      setFieldError(null);
                    }}
                  />
                  {label}
                </label>
              ))}
            </div>
            {fieldError && (
              <p id={`${id}-reason-error`} role="alert" className="mt-2 text-danger">
                {fieldError.text}
              </p>
            )}
          </fieldset>
          {activeHold && <p>풀면 다음 정리부터 본문이 지워질 수 있습니다.</p>}
          <div className="flex flex-wrap gap-2">
            <Button
              type="submit"
              className={ARIA_DISABLED}
              aria-disabled={pending}
              disabled={writeCoolingDown}
            >
              {pending ? '처리 중…' : action.label}
            </Button>
            <Button variant="secondary" disabled={pending} onClick={cancel}>
              취소
            </Button>
          </div>
        </form>
      )}
      <div ref={buttonsRef} className="mt-4 flex flex-wrap gap-2">
        {holds && canWrite && !formOpen && <Button onClick={openForm}>{action.label}</Button>}
        {/* 다시 읽는 동안에도 초점이 남도록 지우거나 disabled 로 바꾸지 않는다 */}
        <Button
          variant="secondary"
          className={ARIA_DISABLED}
          aria-disabled={refreshBlocked}
          aria-label={result?.kind === 'failed' ? '보류 상태 다시 불러오기' : undefined}
          onClick={refresh}
        >
          {result?.kind === 'failed' ? '다시 불러오기' : '보류 상태 새로고침'}
        </Button>
      </div>

      {holds && <HoldHistory holds={holds.holds} operatorId={operatorId} />}
    </section>
  );
}

function CurrentHold({ holds, operatorId }: { holds: RetentionHolds; operatorId: string | null }) {
  const { activeHold, contentErased } = holds;
  return (
    <>
      {activeHold ? (
        <div className="mt-3">
          <p className="font-medium">보류 중 — 풀기 전까지 본문을 지우지 않습니다.</p>
          <dl className="mt-3 grid grid-cols-2 gap-4 sm:grid-cols-3">
            <Field label="사유" wide>
              {activeHold.reason.name}
              {activeHold.reason.description && (
                <span className="block font-normal text-muted-fg">
                  {activeHold.reason.description}
                </span>
              )}
            </Field>
            <Field label="건 사람">{memberLabel(activeHold.placedByMemberId, operatorId)}</Field>
            <Field label="건 시각">
              <Time at={activeHold.placedAt} />
            </Field>
          </dl>
        </div>
      ) : (
        <p className="mt-3 font-medium">
          보류 없음 — 보존 기간이 지나면 본문이 지워질 수 있습니다.
        </p>
      )}
      {contentErased && (
        <p className="mt-3">
          보존 기간이 지나 이미 지운 메시지가 있습니다. 보류해도 지운 본문은 되돌릴 수 없습니다.
        </p>
      )}
    </>
  );
}

function HoldHistory({ holds, operatorId }: { holds: RetentionHold[]; operatorId: string | null }) {
  return (
    <>
      <h3 className="mt-4 font-medium">보류 이력</h3>
      {holds.length === 0 ? (
        <p className="mt-2 text-muted-fg">보류 이력이 없습니다.</p>
      ) : (
        <ol className="mt-2 divide-y divide-border">
          {holds.map(({ holdId, reason, placedByMemberId, placedAt, release }) => (
            <li key={holdId} className="py-2 wrap-anywhere">
              <p className="font-medium">{reason.name}</p>
              <p className="text-muted-fg">
                걸기 · {memberLabel(placedByMemberId, operatorId)} · <Time at={placedAt} />
              </p>
              <p className="text-muted-fg">
                {release ? (
                  <>
                    풀기 · {release.reason.name} ·{' '}
                    {memberLabel(release.releasedByMemberId, operatorId)} ·{' '}
                    <Time at={release.releasedAt} />
                  </>
                ) : (
                  '보류 중'
                )}
              </p>
            </li>
          ))}
        </ol>
      )}
    </>
  );
}

function Field({ label, wide, children }: { label: string; wide?: boolean; children: ReactNode }) {
  return (
    <div className={cx(wide && 'col-span-2 sm:col-span-3')}>
      <dt className="text-muted-fg">{label}</dt>
      <dd className="mt-1 font-medium wrap-anywhere">{children}</dd>
    </div>
  );
}

function Time({ at }: { at: string }) {
  return <time dateTime={at}>{formatDateTime(at)}</time>;
}

function memberLabel(memberId: string, operatorId: string | null): string {
  return memberId === operatorId ? '나' : `운영자 ID ${memberId}`;
}

/** 201(새로 저장)과 200(이미 그 상태)에 모두 맞는 문구 */
function savedText(action: HoldAction, { activeHold }: RetentionHolds): string {
  if (action === 'place') return '보류가 걸려 있습니다.';
  return activeHold
    ? '요청한 보류는 풀려 있습니다. 지금은 다른 보류가 걸려 있습니다.'
    : '보류가 풀려 있습니다.';
}

function refreshedText({ activeHold }: RetentionHolds): string {
  const state = activeHold ? `보류 중(${activeHold.reason.name})` : '보류 없음';
  return `최신 보류 상태를 불러왔습니다: ${state}.`;
}

/** 초점이 이 영역 안이거나 아무 데도 없을 때만 옮긴다 */
function canMoveFocus(inside: HTMLElement | null): boolean {
  const { activeElement } = document;
  return (
    !activeElement ||
    activeElement === document.body ||
    Boolean(inside?.closest('section')?.contains(activeElement))
  );
}

function focusReason(form: HTMLFormElement | null) {
  const radio =
    form?.querySelector<HTMLInputElement>('input:checked') ??
    form?.querySelector<HTMLInputElement>('input');
  radio?.focus();
}

/** 429 의 Retry-After(없으면 3초, 1초~1시간) 동안 참이다 */
function useCooldown() {
  const [deadline, setDeadline] = useState<number | null>(null);

  useEffect(() => {
    if (deadline === null) return;
    const timer = setTimeout(() => setDeadline(null), Math.max(0, deadline - Date.now()));
    return () => clearTimeout(timer);
  }, [deadline]);

  const start = useCallback((seconds: number | null) => {
    setDeadline(Date.now() + Math.min(3_600, Math.max(1, seconds ?? 3)) * 1_000);
  }, []);

  return [deadline !== null, start] as const;
}
