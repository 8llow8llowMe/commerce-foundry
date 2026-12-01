'use client';

import { apiFetch } from '@cf/api-client';
import { Button, cx } from '@cf/ui';
import { useEffect, useRef, useState } from 'react';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import {
  conversationMessagesPath,
  type ConversationMessage,
  type MessagePage,
} from '@/lib/support/conversations';

type ReadRequest = { cursor: number };
type ReadResult = { kind: 'ready'; cursor: number; hasNext: boolean } | { kind: 'failed' };

export function ConversationMessages({
  conversationId,
  refresh,
  sentReplies,
  onReadDenied,
}: {
  conversationId: string;
  refresh: number;
  sentReplies: ConversationMessage[];
  onReadDenied: (denied: AccessDenied) => void;
}) {
  const [request, setRequest] = useState<ReadRequest>({ cursor: 0 });
  const [messages, setMessages] = useState<ConversationMessage[]>([]);
  const [response, setResponse] = useState<{
    request: ReadRequest;
    refresh: number;
    result: ReadResult;
  } | null>(null);
  const lastReadCursor = useRef(0);

  useEffect(() => {
    const controller = new AbortController();
    const readCursor = Math.max(request.cursor, lastReadCursor.current);
    void apiFetch<MessagePage>(conversationMessagesPath(conversationId, readCursor), {
      signal: controller.signal,
      cache: 'no-store',
    }).then(
      (page) => {
        if (controller.signal.aborted) return;
        const cursor = Math.max(page.nextCursor, readCursor);
        lastReadCursor.current = cursor;
        setMessages((previous) => mergeMessages(previous, page.messages));
        setResponse({ request, refresh, result: { kind: 'ready', cursor, hasNext: page.hasNext } });
      },
      (cause: unknown) => {
        if (controller.signal.aborted) return;
        const denied = accessDeniedOf(cause);
        if (denied) {
          onReadDenied(denied);
          return;
        }
        setResponse({
          request,
          refresh,
          result: { kind: 'failed' },
        });
      },
    );
    return () => controller.abort();
  }, [conversationId, request, refresh, onReadDenied]);

  const previous = response?.result;
  const current = response?.request === request && response.refresh === refresh ? previous : null;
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
      {previous && (
        <Button
          className="mt-4"
          variant="secondary"
          aria-disabled={!current}
          onClick={() => {
            if (!current) return;
            setRequest({ cursor: current.kind === 'ready' ? current.cursor : request.cursor });
          }}
        >
          {previous.kind === 'failed'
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
