import { ApiError, apiFetch } from '@cf/api-client';

const conversationsPath = '/api/v1/support/conversations';

export async function withSupportRequest<T>(
  parent: AbortSignal,
  request: (signal: AbortSignal) => Promise<T>,
  timeoutMs?: number,
): Promise<T> {
  parent.throwIfAborted();
  const controller = new AbortController();
  const cancel = () => controller.abort(parent.reason);
  parent.addEventListener('abort', cancel, { once: true });
  const timer =
    timeoutMs === undefined
      ? undefined
      : setTimeout(
          () => controller.abort(new DOMException('Request timed out', 'TimeoutError')),
          timeoutMs,
        );
  try {
    const result = await request(controller.signal);
    controller.signal.throwIfAborted();
    return result;
  } finally {
    clearTimeout(timer);
    parent.removeEventListener('abort', cancel);
    controller.abort();
  }
}

export type SupportConversation = { id: string; status: string };
export type SupportMessage = { seq: number; authorType: string; content: string };
type MessagePage = {
  messages: SupportMessage[];
  hasNext: boolean;
  nextCursor: number;
  lastSeq: number;
};

export type SupportStreamTicket = { ticket: string; path: string; expiresInSeconds: number };

export function getSupportStreamTicket(id: string, signal: AbortSignal) {
  return apiFetch<SupportStreamTicket>(`${conversationPath(id)}/stream-tickets`, {
    method: 'POST',
    cache: 'no-store',
    signal,
  });
}

function conversationPath(id: string) {
  return `${conversationsPath}/${encodeURIComponent(id)}`;
}

export function openSupportConversation(locale: 'ko' | 'en', signal: AbortSignal) {
  return apiFetch<SupportConversation>(conversationsPath, {
    method: 'POST',
    json: { locale: locale === 'ko' ? 'KO' : 'EN' },
    signal,
  });
}

export function getSupportConversation(id: string, signal: AbortSignal) {
  return apiFetch<SupportConversation>(conversationPath(id), { cache: 'no-store', signal });
}

export async function getSupportMessages(id: string, afterSeq: number, signal: AbortSignal) {
  const messages: SupportMessage[] = [];
  let cursor = afterSeq;
  let lastSeq: number | undefined;

  while (true) {
    const page = await apiFetch<MessagePage>(`${conversationPath(id)}/messages?cursor=${cursor}`, {
      cache: 'no-store',
      signal,
    });
    // 한 번의 조회는 첫 페이지에서 본 순번까지만 따라간다. 새로 도착한 메시지는 다음 조회에서 받는다.
    const throughSeq = (lastSeq ??= page.lastSeq);
    if (page.nextCursor < cursor || (page.hasNext && page.nextCursor === cursor)) {
      throw new ApiError('invalidResponse', null, null, null);
    }
    messages.push(...page.messages.filter((message) => message.seq <= throughSeq));
    cursor = Math.min(page.nextCursor, throughSeq);
    if (!page.hasNext || cursor === throughSeq) return { messages, cursor };
  }
}

export function sendSupportMessage(
  id: string,
  content: string,
  idempotencyKey: string,
  signal: AbortSignal,
) {
  return apiFetch<SupportMessage>(`${conversationPath(id)}/messages`, {
    method: 'POST',
    json: { content },
    idempotencyKey,
    signal,
  });
}

export function changeSupportHandoff(id: string, cancel: boolean, signal: AbortSignal) {
  const path = `${conversationPath(id)}/handoff`;
  return apiFetch<SupportConversation>(cancel ? `${path}/cancel` : path, {
    method: 'POST',
    signal,
  });
}

export function mergeSupportMessages(
  previous: readonly SupportMessage[],
  received: readonly SupportMessage[],
): SupportMessage[] {
  const messages = new Map(previous.map((message) => [message.seq, message]));
  for (const message of received) messages.set(message.seq, message);
  return [...messages.values()].sort((left, right) => left.seq - right.seq);
}
