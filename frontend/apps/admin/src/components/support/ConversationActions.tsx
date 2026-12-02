'use client';

import { ApiError, apiFetch, createIdempotencyKey } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import {
  accessDeniedOf,
  FORBIDDEN_INLINE,
  SAVE_FAILED,
  SESSION_EXPIRED_ON_SAVE,
  type AccessDenied,
} from '@/lib/api-errors';
import {
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
  conversationPath,
  type ConversationDetail,
  type ConversationMessage,
} from '@/lib/support/conversations';

type ReplyAttempt = {
  conversationId: string;
  operatorId: string;
  content: string;
  key: string;
};
type Notice = { text: string; status?: boolean; checkClosed?: boolean };

const MAX_REPLY_LENGTH = 2000;
const RATE_LIMITED: Notice = { text: '요청이 많습니다. 잠시 후 다시 시도해 주세요.' };
const CLOSED: Notice = { text: '상담을 종료했습니다.', status: true };
const CLOSE_UNCERTAIN: Notice = {
  text: '종료 결과를 확인하지 못했습니다. 최신 상담 상태를 확인해 주세요.',
  checkClosed: true,
};
const STATE_CHANGED: Notice = {
  text: '상담 상태나 담당자가 바뀌었습니다. 최신 상담 정보를 확인해 주세요.',
};

export function ConversationActions({
  conversationId,
  operatorId,
  detail,
  knownClosed,
  isMutationLocked,
  acquireMutation,
  releaseMutation,
  onReconcile,
  onReadDenied,
}: {
  conversationId: string;
  operatorId: string;
  detail: ConversationDetail | null;
  knownClosed: boolean;
  isMutationLocked: () => boolean;
  acquireMutation: () => boolean;
  releaseMutation: () => void;
  onReadDenied: (denied: AccessDenied) => void;
  onReconcile: (update?: { closed?: ConversationDetail; reply?: ConversationMessage }) => void;
}) {
  const [draft, setDraft] = useState('');
  const [attempt, setAttempt] = useState<ReplyAttempt | null>(null);
  const [busy, setBusy] = useState(false);
  const [forbidden, setForbidden] = useState(false);
  const [confirming, setConfirming] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [replyCoolingDown, coolDownReply] = useActionCooldown();
  const [closeCoolingDown, coolDownClose] = useActionCooldown();
  const noticeRef = useRef<HTMLParagraphElement>(null);
  const panelRef = useRef<HTMLElement>(null);
  const actionsRef = useRef<HTMLElement>(null);
  const restoreCloseFocus = useRef(false);
  const labelId = useId();
  const confirmationId = useId();

  const canWrite = ownsActiveConversation(detail, conversationId, operatorId) && !forbidden;
  const validDraft = !!draft.trim() && draft.length <= MAX_REPLY_LENGTH && !draft.includes('\0');
  const displayNotice = notice?.checkClosed && knownClosed ? CLOSED : notice;
  const path = conversationPath(conversationId);

  useEffect(() => {
    if (displayNotice) noticeRef.current?.focus();
  }, [displayNotice]);

  useEffect(() => {
    if (confirming) {
      panelRef.current?.querySelector<HTMLButtonElement>('[data-close-cancel]')?.focus();
    } else if (restoreCloseFocus.current) {
      restoreCloseFocus.current = false;
      actionsRef.current?.querySelector<HTMLButtonElement>('[data-close-open]')?.focus();
    }
  }, [confirming]);

  function beginMutation() {
    if (!acquireMutation()) return false;
    setBusy(true);
    setNotice(null);
    return true;
  }

  function endMutation() {
    releaseMutation();
    setBusy(false);
  }

  function handleAccessFailure(cause: unknown) {
    if (cause instanceof ApiError && cause.code === CONVERSATION_SESSION_CHANGED) {
      onReadDenied('unauthorized');
      setNotice({
        text: '로그인 계정이 바뀌었습니다. 이 화면을 열었던 계정으로 다시 로그인해 주세요.',
      });
      return true;
    }
    const denied = accessDeniedOf(cause);
    if (!denied) return false;
    if (denied === 'forbidden') setForbidden(true);
    setNotice({ text: denied === 'forbidden' ? FORBIDDEN_INLINE : SESSION_EXPIRED_ON_SAVE });
    return true;
  }

  async function sendReply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (
      confirming ||
      forbidden ||
      replyCoolingDown ||
      detail?.conversation.id !== conversationId ||
      (attempt &&
        (attempt.conversationId !== conversationId || attempt.operatorId !== operatorId)) ||
      (!attempt && (!canWrite || !validDraft))
    )
      return;
    if (!beginMutation()) return;

    let request = attempt;
    try {
      request ??= { conversationId, operatorId, content: draft, key: createIdempotencyKey() };
      const reply = await apiFetch<ConversationMessage>(`${path}/messages`, {
        method: 'POST',
        headers: { [CONVERSATION_OPERATOR_HEADER]: operatorId },
        json: { content: request.content },
        idempotencyKey: request.key,
      });
      if (
        !Number.isSafeInteger(reply?.seq) ||
        reply.seq < 1 ||
        reply.authorType?.code !== 'AGENT' ||
        typeof reply.authorType.name !== 'string' ||
        typeof reply.content !== 'string'
      ) {
        throw new ApiError('invalidResponse', 200, null, null);
      }
      setDraft('');
      setAttempt(null);
      setNotice({ text: '답장을 보냈습니다.', status: true });
      onReconcile({ reply });
    } catch (cause: unknown) {
      if (handleAccessFailure(cause)) return;
      if (request && canRetryReply(cause)) {
        setAttempt(request);
        if (cause instanceof ApiError && cause.kind === 'rateLimited') {
          coolDownReply(cause.retryAfterSec);
          setNotice(RATE_LIMITED);
        } else {
          setNotice({
            text: '답장 결과를 확인하지 못했습니다. 같은 답장을 다시 보내 결과를 확인할 수 있습니다.',
          });
        }
        onReconcile();
        return;
      }

      setAttempt(null);
      const code = cause instanceof ApiError ? cause.code : null;
      if (code === 'SUPPORT_023') setNotice(STATE_CHANGED);
      else if (code === 'SUPPORT_014') {
        setNotice({ text: '이 답장 요청이 기존 전송과 충돌했습니다. 대화 이력을 확인해 주세요.' });
      } else if (code === 'SUPPORT_113') {
        setNotice({ text: '답장 내용을 확인해 주세요. 답장은 1~2,000자까지 보낼 수 있습니다.' });
      } else setNotice({ text: SAVE_FAILED });
      if (request) onReconcile();
    } finally {
      endMutation();
    }
  }

  function cancelClose() {
    restoreCloseFocus.current = true;
    setConfirming(false);
  }

  async function closeConversation() {
    if (!confirming || !canWrite || attempt || closeCoolingDown || !beginMutation()) return;
    setConfirming(false);
    setNotice({ text: '상담을 종료하는 중입니다.', status: true });
    let submitted = false;

    try {
      const fresh = await apiFetch<ConversationDetail>(path, {
        cache: 'no-store',
        headers: { [CONVERSATION_OPERATOR_HEADER]: operatorId },
      });
      if (
        fresh?.conversation.id === conversationId &&
        fresh.conversation.status.code === 'CLOSED'
      ) {
        setNotice(CLOSED);
        onReconcile({ closed: fresh });
        return;
      }
      if (!ownsActiveConversation(fresh, conversationId, operatorId)) {
        setNotice(STATE_CHANGED);
        onReconcile();
        return;
      }

      submitted = true;
      const closed = await apiFetch<ConversationDetail>(`${path}/status`, {
        method: 'PATCH',
        headers: { [CONVERSATION_OPERATOR_HEADER]: operatorId },
        json: { status: 'CLOSED' },
      });
      if (
        closed?.conversation.id !== conversationId ||
        closed.conversation.status.code !== 'CLOSED'
      ) {
        throw new ApiError('invalidResponse', 200, null, null);
      }
      setNotice(CLOSED);
      onReconcile({ closed });
    } catch (cause: unknown) {
      const denied = accessDeniedOf(cause);
      if (!submitted && denied) onReadDenied(denied);
      if (handleAccessFailure(cause)) return;
      if (cause instanceof ApiError && cause.kind === 'rateLimited') {
        coolDownClose(cause.retryAfterSec);
        setNotice({ ...RATE_LIMITED, checkClosed: submitted });
      } else {
        setNotice(
          cause instanceof ApiError && cause.code === 'SUPPORT_020'
            ? { ...STATE_CHANGED, checkClosed: true }
            : submitted
              ? CLOSE_UNCERTAIN
              : { text: '최신 상담 상태를 확인하지 못해 종료 요청을 보내지 않았습니다.' },
        );
      }
      onReconcile();
    } finally {
      endMutation();
    }
  }

  if (!canWrite && !attempt && !draft && !displayNotice && !busy) return null;

  return (
    <section
      ref={actionsRef}
      aria-labelledby={labelId}
      className="rounded-md border border-border p-4"
    >
      <h2 id={labelId} className="font-semibold">
        상담 처리
      </h2>
      {displayNotice && (
        <p
          ref={noticeRef}
          tabIndex={-1}
          role={displayNotice.status ? 'status' : 'alert'}
          className="mt-3 rounded-md bg-muted px-4 py-3 text-sm"
        >
          {displayNotice.text}
        </p>
      )}
      {(canWrite || attempt || draft) && (
        <form onSubmit={(event) => void sendReply(event)} className="mt-4 space-y-3">
          <label htmlFor={`${labelId}-reply`} className="block text-sm font-medium">
            답장 내용
          </label>
          <textarea
            id={`${labelId}-reply`}
            className="block w-full rounded-md border border-border bg-bg p-3 text-sm"
            value={attempt?.content ?? draft}
            rows={4}
            maxLength={MAX_REPLY_LENGTH}
            readOnly={busy || !!attempt || confirming || !canWrite}
            onChange={(event) => setDraft(event.target.value)}
          />
          {attempt ? (
            <Button type="submit" disabled={busy || forbidden || !detail || replyCoolingDown}>
              같은 답장 다시 보내기
            </Button>
          ) : (
            canWrite && (
              <Button
                type="submit"
                disabled={busy || confirming || !validDraft || replyCoolingDown}
              >
                답장 보내기
              </Button>
            )
          )}
        </form>
      )}
      {canWrite && !attempt && !confirming && (
        <Button
          className="mt-4"
          variant="secondary"
          disabled={busy || closeCoolingDown}
          data-close-open
          onClick={() => {
            if (!isMutationLocked()) setConfirming(true);
          }}
        >
          상담 종료
        </Button>
      )}
      {confirming && canWrite && (
        <section
          ref={panelRef}
          aria-labelledby={confirmationId}
          className="mt-4 rounded-md bg-muted p-4 text-sm"
          onKeyDown={(event) => {
            if (event.key === 'Escape') {
              event.preventDefault();
              cancelClose();
            }
          }}
        >
          <p id={confirmationId}>
            이 상담을 종료하시겠습니까? 종료한 상담에는 새 답장을 보낼 수 없습니다.
          </p>
          <div className="mt-3 flex gap-2">
            <Button variant="secondary" data-close-cancel onClick={cancelClose}>
              취소
            </Button>
            <Button onClick={() => void closeConversation()}>종료 확인</Button>
          </div>
        </section>
      )}
    </section>
  );
}

function useActionCooldown() {
  const [deadline, setDeadline] = useState<number | null>(null);

  useEffect(() => {
    if (deadline === null) return;
    const timer = setTimeout(() => setDeadline(null), Math.max(0, deadline - Date.now()));
    return () => clearTimeout(timer);
  }, [deadline]);

  return [
    deadline !== null,
    (seconds: number | null) => {
      const wait = Math.min(3600, Math.max(1, seconds ?? 3));
      setDeadline(Date.now() + wait * 1000);
    },
  ] as const;
}

function ownsActiveConversation(
  detail: ConversationDetail | null,
  conversationId: string,
  operatorId: string,
) {
  return (
    detail?.conversation.id === conversationId &&
    detail.conversation.status.code === 'HUMAN_ACTIVE' &&
    detail.conversation.assigneeMemberId === operatorId
  );
}

function canRetryReply(cause: unknown) {
  if (!(cause instanceof ApiError)) return true;
  return (
    cause.code === 'SUPPORT_012' ||
    cause.kind === 'network' ||
    cause.kind === 'invalidResponse' ||
    cause.kind === 'unknownOutcome' ||
    cause.status === 408 ||
    cause.status === 429 ||
    (cause.status !== null && cause.status >= 500)
  );
}
