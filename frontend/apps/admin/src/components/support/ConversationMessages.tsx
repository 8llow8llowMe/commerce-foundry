'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { Button, cx } from '@cf/ui';
import { useEffect, useEffectEvent, useRef, useState, type Ref } from 'react';
import { accessDeniedOf, type AccessDenied } from '@/lib/api-errors';
import { FEEDBACK_DISABLED, interleaveAiAnswers } from '@/lib/support/ai-feedback';
import {
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
  conversationMessagesPath,
  type ConversationMessage,
  type MessagePage,
} from '@/lib/support/conversations';
import { AiAnswerItem, useAiAnswers } from './AiAnswerFeedback';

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
  onPageRead,
  onNewMessages,
  aiAnswers = null,
}: {
  ref?: Ref<HTMLElement>;
  conversationId: string;
  operatorId: string | null;
  refresh: number;
  sentReplies: ConversationMessage[];
  onReadDenied: (denied: AccessDenied, sessionChanged?: boolean) => void;
  onReadMissing: () => void;
  /** 읽은 페이지마다(순번 오름차순, 표시하지 않는 작성자 포함). 개요의 고객 마지막 문의를 계산한다 */
  onPageRead?: (messages: ConversationMessage[], hasNext: boolean) => void;
  /**
   * 마지막 페이지를 따라가는 중 새 메시지를 받아 끝까지 읽었을 때 한 번. 상세 상태를 다시 읽는다.
   * 새 메시지가 모두 이 화면에서 보낸 답장(`sentReplies`)이면 알리지 않는다
   */
  onNewMessages?: () => void;
  /** AI 답변 · 피드백(#472)을 보일 때만 준다. null 이면 AI 답변을 읽지 않는다 */
  aiAnswers?: { canFeedback: boolean } | null;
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
  /** 따라가는 중 새 메시지를 봤고 아직 끝 페이지까지 읽지 않았다 — 끝에서 한 번만 알린다 */
  const unannouncedMessages = useRef(false);
  const pageRead = useEffectEvent((messages: ConversationMessage[], hasNext: boolean) =>
    onPageRead?.(messages, hasNext),
  );
  const newMessages = useEffectEvent(() => onNewMessages?.());
  // 이 화면에서 보낸 답장은 새 소식이 아니다 — 답장 뒤에는 화면이 이미 상세를 다시 읽는다
  const othersWrote = useEffectEvent((incoming: ConversationMessage[]) =>
    incoming.some((message) => !sentReplies.some((reply) => reply.seq === message.seq)),
  );
  const [retryReadyAt, setRetryReadyAt] = useState(0);
  const previous = response?.result;
  const paused =
    previous?.kind === 'rateLimited' || (previous?.kind === 'failed' && previous.paused);
  const readRefresh = paused && response ? response.refresh : refresh;

  useEffect(() => {
    let timer: ReturnType<typeof setTimeout> | undefined;
    let activeRead: { controller: AbortController; automatic: boolean } | undefined;
    let pendingManualRead = false;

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
      if (!navigator.onLine) {
        if (!automatic) pendingManualRead = true;
        setRefreshing(false);
        return;
      }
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
        pageRead(page.messages, page.hasNext);
        if (followingTail.current && othersWrote(page.messages)) unannouncedMessages.current = true;
        if (unannouncedMessages.current && !page.hasNext) {
          unannouncedMessages.current = false;
          newMessages();
        }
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
        // 네트워크 오류가 offline 이벤트보다 먼저 도착해도 수동 페이지 조회를 이어간다.
        if (
          !automatic &&
          !paused &&
          !navigator.onLine &&
          cause instanceof ApiError &&
          cause.kind === 'network'
        ) {
          pendingManualRead = true;
        }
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
      if (pendingManualRead) {
        pendingManualRead = false;
        setRefreshing(true);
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
        pendingManualRead = !activeRead.automatic;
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
  // 수동 확인은 새 메시지가 없어도 AI 답변을 이어 읽게 한다
  const [manualChecks, setManualChecks] = useState(0);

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
      {aiAnswers ? (
        <HistoryWithAiAnswers
          conversationId={conversationId}
          operatorId={operatorId}
          history={history}
          trigger={`${history.length}:${manualChecks}`}
          canFeedback={aiAnswers.canFeedback}
          onReadDenied={onReadDenied}
          onReadMissing={onReadMissing}
        />
      ) : (
        history.length > 0 && (
          <ol className="mt-4 space-y-3">
            {history.map((message) => (
              <MessageItem key={message.seq} message={message} />
            ))}
          </ol>
        )
      )}
      {previous && (
        <Button
          className="mt-4 aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
          variant="secondary"
          aria-disabled={!current || coolingDown}
          onClick={() => {
            if (!current || coolingDown) return;
            setManualChecks((value) => value + 1);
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

function MessageItem({ message }: { message: ConversationMessage }) {
  return (
    <li
      className={cx(
        'w-fit max-w-[90%] rounded-md border px-4 py-3 text-sm',
        message.authorType.code === 'AGENT' ? 'ml-auto border-primary' : 'border-border bg-muted',
      )}
    >
      <p className="font-medium">{message.authorType.name}</p>
      <p className="mt-1 wrap-anywhere whitespace-pre-wrap">{message.content}</p>
    </li>
  );
}

/**
 * AI 답변을 원천 고객 메시지 바로 뒤에 끼워 보인다(#472). 기능이 꺼져 있으면(404) 기존 이력만 보인다.
 * 실패는 이력을 가리지 않고 이 영역의 짧은 안내와 다시 불러오기만 둔다.
 */
function HistoryWithAiAnswers({
  conversationId,
  operatorId,
  history,
  trigger,
  canFeedback,
  onReadDenied,
  onReadMissing,
}: {
  conversationId: string;
  operatorId: string | null;
  history: ConversationMessage[];
  trigger: string;
  canFeedback: boolean;
  onReadDenied: (denied: AccessDenied, sessionChanged?: boolean) => void;
  onReadMissing: () => void;
}) {
  const ai = useAiAnswers({
    conversationId,
    operatorId,
    trigger,
    enabled: history.length > 0,
    onReadDenied,
    onReadMissing,
  });
  const [forbidden, setForbidden] = useState(false);
  const timeline = interleaveAiAnswers(history, ai.status === 'disabled' ? [] : ai.answers);

  return (
    <>
      {timeline.length > 0 && (
        <ol className="mt-4 space-y-3">
          {timeline.map((entry) =>
            entry.kind === 'message' ? (
              <MessageItem key={entry.message.seq} message={entry.message} />
            ) : (
              <AiAnswerItem
                key={`ai-${entry.answer.messageId}`}
                conversationId={conversationId}
                operatorId={operatorId}
                answer={entry.answer}
                canFeedback={canFeedback}
                forbidden={forbidden}
                onForbidden={() => setForbidden(true)}
                onDisabled={ai.disable}
                onSaved={ai.saveFeedback}
                onReload={ai.reload}
                onReadDenied={onReadDenied}
              />
            ),
          )}
        </ol>
      )}
      {ai.turnedOff && <p className="mt-3 text-sm text-muted-fg">{FEEDBACK_DISABLED}</p>}
      {forbidden && (
        <p className="mt-3 text-sm text-muted-fg">
          AI 답변 피드백을 남길 권한이 없습니다. 답변 내용만 확인할 수 있습니다.
        </p>
      )}
      {ai.status === 'failed' && (
        <div className="mt-3 flex flex-wrap items-center gap-3">
          <p className="text-sm text-muted-fg">AI 답변을 불러오지 못했습니다.</p>
          <Button variant="secondary" onClick={ai.reload}>
            AI 답변 다시 불러오기
          </Button>
        </div>
      )}
      {ai.status === 'ready' && ai.hasMore && (
        <Button className="mt-3" variant="secondary" onClick={ai.readMore}>
          AI 답변 더 불러오기
        </Button>
      )}
    </>
  );
}

function mergeMessages(previous: ConversationMessage[], incoming: ConversationMessage[]) {
  const bySequence = new Map(previous.map((message) => [message.seq, message]));
  for (const message of incoming) bySequence.set(message.seq, message);
  return [...bySequence.values()].sort((a, b) => a.seq - b.seq);
}
