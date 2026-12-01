'use client';

import { apiFetch } from '@cf/api-client';
import { Button, cx } from '@cf/ui';
import { useEffect, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import {
  conversationMessagesPath,
  type ConversationMessage,
  type MessagePage,
} from '@/lib/support/conversations';

type ReadRequest = { cursor: number };
type ReadResult =
  | { kind: 'ready'; cursor: number; hasNext: boolean }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'failed' };

export function ConversationMessages({ conversationId }: { conversationId: string }) {
  const [request, setRequest] = useState<ReadRequest>({ cursor: 0 });
  const [messages, setMessages] = useState<ConversationMessage[]>([]);
  const [response, setResponse] = useState<{ request: ReadRequest; result: ReadResult } | null>(
    null,
  );

  useEffect(() => {
    const controller = new AbortController();
    void apiFetch<MessagePage>(conversationMessagesPath(conversationId, request.cursor), {
      signal: controller.signal,
    }).then(
      (page) => {
        if (controller.signal.aborted) return;
        const cursor = Math.max(page.nextCursor, request.cursor);
        setMessages((previous) => mergeMessages(previous, page.messages));
        setResponse({ request, result: { kind: 'ready', cursor, hasNext: page.hasNext } });
      },
      (cause: unknown) => {
        if (controller.signal.aborted) return;
        const denied = accessDeniedOf(cause);
        setResponse({ request, result: denied ? { kind: 'denied', denied } : { kind: 'failed' } });
      },
    );
    return () => controller.abort();
  }, [conversationId, request]);

  const previous = response?.result;
  const current = response?.request === request ? previous : null;

  return (
    <section
      aria-labelledby="conversation-messages"
      className="rounded-md border border-border p-4"
    >
      <h2 id="conversation-messages" className="font-semibold">
        대화 이력
      </h2>
      {current?.kind === 'denied' ? (
        <div className="mt-3">
          <AccessNotice denied={current.denied} />
        </div>
      ) : (
        <>
          {messages.length > 0 && (
            <ol className="mt-4 space-y-3">
              {messages.map((message) => (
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
          {current?.kind === 'ready' && messages.length === 0 && (
            <p className="mt-3 text-sm text-muted-fg">아직 메시지가 없습니다.</p>
          )}
          {current?.kind === 'failed' && (
            <p role="alert" className="mt-3 text-sm text-danger">
              {LOAD_FAILED}
            </p>
          )}
          {previous && previous.kind !== 'denied' && (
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
        </>
      )}
    </section>
  );
}

function mergeMessages(previous: ConversationMessage[], incoming: ConversationMessage[]) {
  const bySequence = new Map(previous.map((message) => [message.seq, message]));
  for (const message of incoming) bySequence.set(message.seq, message);
  return [...bySequence.values()].sort((a, b) => a.seq - b.seq);
}
