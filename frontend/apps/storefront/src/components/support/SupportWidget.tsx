'use client';

import { ApiError, createIdempotencyKey } from '@cf/api-client';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { useSignedIn } from '@/components/auth/SessionProvider';
import { Link } from '@/components/i18n/Link';
import { useDictionary, useLocale } from '@/components/i18n/LocaleProvider';
import {
  changeSupportHandoff,
  getSupportConversation,
  getSupportMessages,
  mergeSupportMessages,
  openSupportConversation,
  sendSupportMessage,
  type SupportConversation,
  type SupportMessage,
} from '@/lib/support';
import { useRetryCooldown } from '@/lib/use-retry-cooldown';
import { SupportMessages, SupportStatus } from './SupportMessages';

type Thread = {
  conversation: SupportConversation;
  messages: SupportMessage[];
  cursor: number;
};

type SendAttempt = { id: string; content: string; key: string };
type ErrorLabel = 'signInAgain' | 'noAccess' | 'tryAgain' | 'rateLimited';

const actionClass = 'min-h-11 px-2 text-sm underline underline-offset-4 disabled:opacity-50';
const primaryClass = 'min-h-11 bg-primary px-4 py-2 text-sm text-primary-fg disabled:opacity-50';

export function SupportWidget() {
  return useSignedIn() ? <MemberSupportWidget /> : null;
}

function MemberSupportWidget() {
  const locale = useLocale();
  const labels = useDictionary().support;
  const dialogId = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  const messageScroll = useRef<HTMLDivElement>(null);
  const operation = useRef<AbortController | null>(null);
  const cooldown = useRetryCooldown();
  const attempt = useRef<SendAttempt | null>(null);
  const [thread, setThread] = useState<Thread | null>(null);
  const [draft, setDraft] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<ErrorLabel | null>(null);

  useEffect(() => () => operation.current?.abort(), []);

  const messageCount = thread?.messages.length ?? 0;
  useEffect(() => {
    const scroll = messageScroll.current;
    if (messageCount > 0 && scroll) scroll.scrollTop = scroll.scrollHeight;
  }, [messageCount]);

  function clearThread() {
    setThread(null);
    setDraft('');
    attempt.current = null;
  }

  async function run(work: (signal: AbortSignal) => Promise<void>) {
    if (operation.current) return;
    const controller = new AbortController();
    operation.current = controller;
    setBusy(true);
    setError(null);
    try {
      await work(controller.signal);
    } catch (cause) {
      if (controller.signal.aborted) return;
      if (
        cause instanceof ApiError &&
        (cause.kind === 'unauthorized' || cause.kind === 'forbidden' || cause.kind === 'notFound')
      ) {
        clearThread();
        setError(cause.kind === 'unauthorized' ? 'signInAgain' : 'noAccess');
      } else {
        setError(cooldown.startFrom(cause) ? 'rateLimited' : 'tryAgain');
      }
    } finally {
      if (operation.current === controller) {
        operation.current = null;
        if (!controller.signal.aborted) setBusy(false);
        controller.abort();
      }
    }
  }

  function open() {
    if (cooldown.coolingDown) {
      setError('rateLimited');
      return;
    }
    void run(async (signal) => {
      const conversation = await openSupportConversation(locale, signal);
      const history = await getSupportMessages(conversation.id, 0, signal);
      signal.throwIfAborted();
      if (attempt.current && attempt.current.id !== conversation.id) {
        attempt.current = null;
        setDraft('');
      }
      setDraft(attempt.current?.content ?? '');
      setThread({
        conversation,
        messages: mergeSupportMessages([], history.messages),
        cursor: history.cursor,
      });
    });
  }

  function show() {
    dialog.current?.showModal();
    // 보관된 상세를 먼저 그리지 않고 현재 세션으로 소유 검사를 다시 거친다.
    setThread(null);
    open();
  }

  function onClose() {
    if (dialog.current?.open) return;
    operation.current?.abort();
    operation.current = null;
    setThread(null);
    setDraft('');
    setBusy(false);
    setError(null);
  }

  function refresh() {
    if (!thread) return;
    const { conversation, cursor, messages } = thread;
    void run(async (signal) => {
      const [latest, history] = await Promise.all([
        getSupportConversation(conversation.id, signal),
        getSupportMessages(conversation.id, cursor, signal),
      ]);
      signal.throwIfAborted();
      setThread({
        conversation: latest,
        messages: mergeSupportMessages(messages, history.messages),
        cursor: history.cursor,
      });
    });
  }

  function send(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const content = draft.trim();
    if (!thread || !content || writesDisabled || !canSend(thread.conversation.status)) return;
    void run(async (signal) => {
      const id = thread.conversation.id;
      const previous = attempt.current;
      const current =
        previous?.id === id && previous.content === content
          ? previous
          : { id, content, key: createIdempotencyKey() };
      attempt.current = current;
      const message = await sendSupportMessage(id, content, current.key, signal);
      signal.throwIfAborted();
      // 송신 순번 사이에 들어온 상담원 답변을 건너뛰지 않도록 조회 커서는 그대로 유지한다.
      setThread({ ...thread, messages: mergeSupportMessages(thread.messages, [message]) });
      setDraft('');
      attempt.current = null;
    });
  }

  function handoff(cancel: boolean) {
    if (!thread || writesDisabled) return;
    void run(async (signal) => {
      const conversation = await changeSupportHandoff(thread.conversation.id, cancel, signal);
      signal.throwIfAborted();
      setThread({ ...thread, conversation });
    });
  }

  const status = thread?.conversation.status;
  const writesDisabled = busy || cooldown.coolingDown;
  return (
    <>
      <button
        type="button"
        className={`fixed right-4 bottom-[calc(6rem+env(safe-area-inset-bottom))] z-20 lg:right-6 lg:bottom-6 ${primaryClass}`}
        aria-controls={dialogId}
        aria-haspopup="dialog"
        onClick={show}
      >
        {labels.title}
      </button>
      <dialog
        ref={dialog}
        id={dialogId}
        onClose={onClose}
        aria-labelledby={`${dialogId}-title`}
        className="m-auto max-h-[calc(100dvh-2rem)] w-[min(28rem,calc(100%-2rem))] border border-border bg-bg text-fg backdrop:bg-fg/40"
      >
        <div className="flex max-h-[calc(100dvh-2rem)] flex-col">
          <header className="flex items-center justify-between gap-2 border-b border-border px-4 py-1">
            <h2 id={`${dialogId}-title`} className="font-medium">
              {labels.title}
            </h2>
            <button type="button" className={actionClass} onClick={() => dialog.current?.close()}>
              {labels.close}
            </button>
          </header>
          {status && <SupportStatus status={status} labels={labels} />}
          <div ref={messageScroll} className="min-h-0 overflow-y-auto">
            {thread && <SupportMessages messages={thread.messages} labels={labels} />}
            {busy && (
              <p role="status" className="px-4 py-3 text-sm text-muted-fg">
                {labels.loading}
              </p>
            )}
            {error && (
              <p role="alert" className="px-4 py-3 text-sm">
                {labels[error]}
              </p>
            )}
            {error === 'signInAgain' && (
              <Link className="mx-4 mb-4 inline-block underline" href="/login">
                {labels.signIn}
              </Link>
            )}
            {!busy && !thread && (error === 'tryAgain' || error === 'rateLimited') && (
              <button
                type="button"
                className={`mx-4 mb-4 ${actionClass}`}
                disabled={writesDisabled}
                onClick={open}
              >
                {labels.retry}
              </button>
            )}
          </div>
          {thread && (
            <div className="border-t border-border px-4 py-3">
              <div className="flex flex-wrap items-center gap-x-2">
                <button type="button" className={actionClass} disabled={busy} onClick={refresh}>
                  {labels.refresh}
                </button>
                {status === 'AI_ACTIVE' && (
                  <button
                    type="button"
                    className={actionClass}
                    disabled={writesDisabled}
                    onClick={() => handoff(false)}
                  >
                    {labels.requestAgent}
                  </button>
                )}
                {status === 'WAITING_AGENT' && (
                  <button
                    type="button"
                    className={actionClass}
                    disabled={writesDisabled}
                    onClick={() => handoff(true)}
                  >
                    {labels.cancelRequest}
                  </button>
                )}
              </div>
              {status && canSend(status) && (
                <form onSubmit={send} className="mt-2 flex items-end gap-2">
                  <label className="min-w-0 flex-1 text-sm">
                    {labels.message}
                    <textarea
                      className="mt-1 block w-full resize-none border border-border bg-bg p-2 text-base"
                      maxLength={2000}
                      rows={2}
                      value={draft}
                      onChange={(event) => setDraft(event.target.value)}
                      disabled={busy}
                    />
                  </label>
                  <button
                    type="submit"
                    className={primaryClass}
                    disabled={writesDisabled || !draft.trim()}
                  >
                    {labels.send}
                  </button>
                </form>
              )}
            </div>
          )}
        </div>
      </dialog>
    </>
  );
}

function canSend(status: string) {
  return status === 'AI_ACTIVE' || status === 'WAITING_AGENT' || status === 'HUMAN_ACTIVE';
}
