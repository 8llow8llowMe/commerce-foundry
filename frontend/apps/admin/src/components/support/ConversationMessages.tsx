'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { Button, cx } from '@cf/ui';
import { useEffect, useRef, useState } from 'react';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import {
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
  conversationMessagesPath,
  type ConversationMessage,
  type MessagePage,
} from '@/lib/support/conversations';

type ReadRequest = { cursor: number };
type ReadResult =
  | { kind: 'ready'; cursor: number; hasNext: boolean }
  | { kind: 'rateLimited'; retryAt: number }
  | { kind: 'failed' };

const MESSAGE_POLL_INTERVAL = 10_000;
const MESSAGE_CATCH_UP_INTERVAL = 1_000;

export function ConversationMessages({
  conversationId,
  operatorId,
  refresh,
  sentReplies,
  onReadDenied,
  onReadMissing,
}: {
  conversationId: string;
  operatorId: string | null;
  refresh: number;
  sentReplies: ConversationMessage[];
  onReadDenied: (denied: AccessDenied, sessionChanged?: boolean) => void;
  onReadMissing: () => void;
}) {
  const [request, setRequest] = useState<ReadRequest>({ cursor: 0 });
  const [messages, setMessages] = useState<ConversationMessage[]>([]);
  const [response, setResponse] = useState<{
    request: ReadRequest;
    refresh: number;
    result: ReadResult;
  } | null>(null);
  const lastReadCursor = useRef(0);
  const followingTail = useRef(false);
  const limitedRequest = useRef<ReadRequest>(null);
  const [retryReadyAt, setRetryReadyAt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout> | undefined;
    let reading = false;

    const canPoll = () =>
      operatorId &&
      followingTail.current &&
      limitedRequest.current !== request &&
      !document.hidden &&
      navigator.onLine;

    function schedule(delay: number) {
      clearTimeout(timer);
      if (canPoll()) {
        timer = setTimeout(() => {
          if (canPoll()) void read();
        }, delay);
      }
    }

    async function read() {
      reading = true;
      const readCursor = Math.max(request.cursor, lastReadCursor.current);
      try {
        const page = await apiFetch<MessagePage>(
          conversationMessagesPath(conversationId, readCursor),
          {
            signal: controller.signal,
            cache: 'no-store',
            headers: operatorId ? { [CONVERSATION_OPERATOR_HEADER]: operatorId } : undefined,
          },
        );
        if (controller.signal.aborted) return;
        const cursor = Math.max(page.nextCursor, readCursor);
        lastReadCursor.current = cursor;
        if (page.messages.length) setMessages((previous) => mergeMessages(previous, page.messages));
        setResponse({ request, refresh, result: { kind: 'ready', cursor, hasNext: page.hasNext } });
        followingTail.current ||= !page.hasNext;
        schedule(
          page.hasNext && cursor > readCursor ? MESSAGE_CATCH_UP_INTERVAL : MESSAGE_POLL_INTERVAL,
        );
      } catch (cause: unknown) {
        if (controller.signal.aborted) return;
        const denied = accessDeniedOf(cause);
        if (denied) {
          followingTail.current = false;
          onReadDenied(
            denied,
            cause instanceof ApiError && cause.code === CONVERSATION_SESSION_CHANGED,
          );
          return;
        }
        if (cause instanceof ApiError && cause.kind === 'notFound') {
          followingTail.current = false;
          onReadMissing();
          return;
        }
        if (cause instanceof ApiError && cause.kind === 'rateLimited') {
          limitedRequest.current = request;
          const wait = Math.min(3_600, Math.max(1, cause.retryAfterSec ?? 3));
          const retryAt = Date.now() + wait * 1_000;
          setResponse({ request, refresh, result: { kind: 'rateLimited', retryAt } });
          return;
        }
        setResponse({
          request,
          refresh,
          result: { kind: 'failed' },
        });
        schedule(MESSAGE_POLL_INTERVAL);
      } finally {
        reading = false;
      }
    }

    function resume() {
      if (!reading) schedule(0);
    }

    function pause() {
      clearTimeout(timer);
    }

    document.addEventListener('visibilitychange', resume);
    window.addEventListener('online', resume);
    window.addEventListener('offline', pause);
    if (limitedRequest.current !== request) void read();
    return () => {
      controller.abort();
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', resume);
      window.removeEventListener('online', resume);
      window.removeEventListener('offline', pause);
    };
  }, [conversationId, operatorId, request, refresh, onReadDenied, onReadMissing]);

  const previous = response?.result;
  const current =
    response?.request === request &&
    (response.refresh === refresh || previous?.kind === 'rateLimited')
      ? previous
      : null;
  const retryAt = current?.kind === 'rateLimited' ? current.retryAt : 0;
  const coolingDown = retryAt > retryReadyAt;
  useEffect(() => {
    if (!retryAt) return;
    const timer = setTimeout(() => setRetryReadyAt(retryAt), Math.max(0, retryAt - Date.now()));
    return () => clearTimeout(timer);
  }, [retryAt]);
  // The POST response can be beyond the page cursor. Only GET advances the read cursor.
  const history = sentReplies.length ? mergeMessages(sentReplies, messages) : messages;

  return (
    <section
      aria-labelledby="conversation-messages"
      className="rounded-md border border-border p-4"
    >
      <h2 id="conversation-messages" className="font-semibold">
        대화 이력
      </h2>

      {history.length > 0 && (
        <ol className="mt-4 space-y-3">
          {history.map((message) => (
            <li
              key={message.seq}
              className={cx(
                'w-fit max-w-[90%] rounded-md border px-4 py-3 text-sm',
                message.authorType.code === 'AGENT'
                  ? 'ml-auto border-primary'
                  : 'border-border bg-muted',
              )}
            >
              <p className="font-medium">{message.authorType.name}</p>
              <p className="mt-1 wrap-anywhere whitespace-pre-wrap">{message.content}</p>
            </li>
          ))}
        </ol>
      )}
      {!current && (
        <p role="status" className="mt-3 text-sm text-muted-fg">
          메시지를 불러오는 중…
        </p>
      )}
      {current?.kind === 'ready' && history.length === 0 && (
        <p className="mt-3 text-sm text-muted-fg">아직 메시지가 없습니다.</p>
      )}
      {current?.kind === 'failed' && (
        <p role="alert" className="mt-3 text-sm text-danger">
          {LOAD_FAILED}
        </p>
      )}
      {current?.kind === 'rateLimited' && (
        <p role="alert" className="mt-3 text-sm text-danger">
          요청이 많습니다. 잠시 후 다시 시도해 주세요.
        </p>
      )}
      {previous && (
        <Button
          className="mt-4"
          variant="secondary"
          aria-disabled={!current}
          disabled={coolingDown}
          onClick={() => {
            if (!current || coolingDown) return;
            setRequest({ cursor: current.kind === 'ready' ? current.cursor : request.cursor });
          }}
        >
          {previous.kind !== 'ready'
            ? '다시 불러오기'
            : previous.hasNext
              ? '다음 메시지 보기'
              : '새 메시지 확인'}
        </Button>
      )}
    </section>
  );
}

function mergeMessages(previous: ConversationMessage[], incoming: ConversationMessage[]) {
  const bySequence = new Map(previous.map((message) => [message.seq, message]));
  for (const message of incoming) bySequence.set(message.seq, message);
  return [...bySequence.values()].sort((a, b) => a.seq - b.seq);
}
