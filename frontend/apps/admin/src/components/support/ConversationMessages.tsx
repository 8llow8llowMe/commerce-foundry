'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { Button, cx } from '@cf/ui';
import { useEffect, useRef, useState, type Ref } from 'react';
import { accessDeniedOf, type AccessDenied } from '@/lib/api-errors';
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
  | { kind: 'failed'; paused: boolean };

const MESSAGE_POLL_INTERVAL = 10_000;
const MESSAGE_CATCH_UP_INTERVAL = 1_000;

export function ConversationMessages({
  ref,
  conversationId,
  operatorId,
  refresh,
  sentReplies,
  onReadDenied,
  onReadMissing,
}: {
  ref?: Ref<HTMLElement>;
  conversationId: string;
  operatorId: string | null;
  refresh: number;
  sentReplies: ConversationMessage[];
  onReadDenied: (denied: AccessDenied, sessionChanged?: boolean) => void;
  onReadMissing: () => void;
}) {
  const [request, setRequest] = useState<ReadRequest>({ cursor: 0 });
  const [messages, setMessages] = useState<ConversationMessage[]>([]);
  const [hasReadPage, setHasReadPage] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [response, setResponse] = useState<{
    request: ReadRequest;
    refresh: number;
    result: ReadResult;
  } | null>(null);
  const lastReadCursor = useRef(0);
  const followingTail = useRef(false);
  const limitedRequest = useRef<ReadRequest>(null);
  const [retryReadyAt, setRetryReadyAt] = useState(0);
  const previous = response?.result;
  const paused =
    previous?.kind === 'rateLimited' || (previous?.kind === 'failed' && previous.paused);
  const readRefresh = paused && response ? response.refresh : refresh;

  useEffect(() => {
    let timer: ReturnType<typeof setTimeout> | undefined;
    let activeRead: { controller: AbortController; automatic: boolean } | undefined;
    let interruptedManualRead = false;

    const canPoll = () =>
      operatorId &&
      followingTail.current &&
      limitedRequest.current === null &&
      !document.hidden &&
      navigator.onLine;

    function schedule(delay: number) {
      clearTimeout(timer);
      if (canPoll()) {
        timer = setTimeout(() => {
          if (!canPoll()) return;
          setRefreshing(true);
          void read(true);
        }, delay);
      }
    }

    async function read(automatic = false) {
      const controller = new AbortController();
      activeRead = { controller, automatic };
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
        const visibleMessages = page.messages.filter(
          ({ authorType }) => authorType.code === 'CUSTOMER' || authorType.code === 'AGENT',
        );
        if (visibleMessages.length)
          setMessages((previous) => mergeMessages(previous, visibleMessages));
        setHasReadPage(true);
        setResponse({
          request,
          refresh: readRefresh,
          result: { kind: 'ready', cursor, hasNext: page.hasNext },
        });
        limitedRequest.current = null;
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
          setResponse({ request, refresh: readRefresh, result: { kind: 'rateLimited', retryAt } });
          return;
        }
        const paused = limitedRequest.current !== null;
        if (paused) limitedRequest.current = request;
        setResponse({ request, refresh: readRefresh, result: { kind: 'failed', paused } });
        schedule(MESSAGE_POLL_INTERVAL);
      } finally {
        if (activeRead?.controller === controller) {
          activeRead = undefined;
          setRefreshing(false);
        }
      }
    }

    function resume() {
      if (activeRead || document.hidden || !navigator.onLine) return;
      if (interruptedManualRead) {
        interruptedManualRead = false;
        void read();
      } else {
        schedule(0);
      }
    }

    function cancelRead() {
      activeRead?.controller.abort();
      activeRead = undefined;
    }

    function pause() {
      clearTimeout(timer);
      if (activeRead) {
        // 수동 페이지 조회도 취소하되 자동 갱신 여부와 관계없이 재연결에서 이어간다.
        interruptedManualRead = !activeRead.automatic;
        cancelRead();
        setRefreshing(false);
      }
    }

    document.addEventListener('visibilitychange', resume);
    window.addEventListener('online', resume);
    window.addEventListener('offline', pause);
    if (limitedRequest.current !== request) void read();
    return () => {
      cancelRead();
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', resume);
      window.removeEventListener('online', resume);
      window.removeEventListener('offline', pause);
    };
  }, [conversationId, operatorId, request, readRefresh, onReadDenied, onReadMissing]);

  const current =
    response?.request === request && response.refresh === readRefresh ? previous : null;
  const loading = !current || refreshing;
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
      ref={ref}
      aria-labelledby="conversation-messages"
      className="rounded-md border border-border p-4"
    >
      <h2 id="conversation-messages" className="font-semibold">
        대화 이력
      </h2>

      {loading && (
        <p role="status" className="mt-3 text-sm text-muted-fg">
          {hasReadPage ? '메시지를 갱신하는 중…' : '메시지를 불러오는 중…'}
        </p>
      )}
      {!loading && current.kind === 'ready' && history.length === 0 && (
        <p className="mt-3 text-sm text-muted-fg">조회된 고객·상담원 메시지가 없습니다.</p>
      )}
      {!loading && current.kind === 'failed' && (
        <p role="alert" className="mt-3 text-sm text-danger">
          {current.paused
            ? '메시지를 불러오지 못했습니다. 자동 갱신이 일시 중지된 상태입니다.'
            : '메시지를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.'}
        </p>
      )}
      {!loading && current.kind === 'rateLimited' && (
        <p role="alert" className="mt-3 text-sm text-danger">
          요청이 많아 메시지 자동 갱신을 일시 중지했습니다. 잠시 후 다시 시작해 주세요.
        </p>
      )}
      {(loading || current?.kind !== 'ready') && history.length > 0 && (
        <p className="mt-3 text-sm text-muted-fg">이전에 확인한 메시지입니다.</p>
      )}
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
      {previous && (
        <Button
          className="mt-4 aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
          variant="secondary"
          aria-disabled={!current || coolingDown}
          onClick={() => {
            if (!current || coolingDown) return;
            setRequest({ cursor: current.kind === 'ready' ? current.cursor : request.cursor });
          }}
        >
          {paused
            ? '메시지 자동 갱신 다시 시작'
            : previous.kind === 'failed'
              ? '메시지를 다시 불러오기'
              : previous.kind === 'ready' && previous.hasNext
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
