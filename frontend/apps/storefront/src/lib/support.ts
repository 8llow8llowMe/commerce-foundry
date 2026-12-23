import { ApiError, apiFetch } from '@cf/api-client';
import type { Locale } from '@cf/ui';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import { fill } from '@/lib/i18n/format';

const conversationsPath = '/api/v1/support/conversations';
const guestSessionsPath = '/api/v1/support/guest-sessions';
const guestSessionLock = 'cf-support-guest-session';
const busyReadDelayMs = 250;

/** 같은 비회원의 다른 요청이 아직 처리 중이라는 409 */
export function isGuestSessionBusy(error: unknown) {
  return error instanceof ApiError && error.code === 'GUEST_SESSION_004';
}

/**
 * 비회원 상담 자격을 준비한다. 자격은 BFF 가 httpOnly 쿠키로 심으므로 여기서는 볼 수 없다.
 * 여러 탭이 함께 발급하면 마지막 쿠키만 남아 앞 탭의 대화를 잃는다 — 잠금이 있으면 한 탭씩 발급한다.
 */
export async function ensureSupportGuestSession(signal: AbortSignal): Promise<void> {
  const ensure = () => apiFetch<null>(guestSessionsPath, { method: 'POST', signal });
  // 보안 컨텍스트가 아니거나 오래된 브라우저에는 locks 가 없다.
  if (navigator.locks) await navigator.locks.request(guestSessionLock, { signal }, ensure);
  else await ensure();
}

/** 이 브라우저의 비회원 상담 자격만 지운다. 서버의 상담 기록은 그대로다 */
export async function clearSupportGuestSession(signal: AbortSignal): Promise<void> {
  await apiFetch<null>(guestSessionsPath, { method: 'DELETE', signal });
}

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

/** 상담원 대기 안내. 시각은 UTC ISO-8601 이고, 값이 없는 칸은 키가 없다. */
export type SupportHandoffNotice = {
  code: { code: string };
  nextOpenAt?: string;
  closesAt?: string;
  expectedResponseMinutes?: number;
};
export type SupportConversation = {
  id: string;
  status: string;
  handoffNotice?: SupportHandoffNotice;
};
export type SupportMessage = { id?: string; seq: number; authorType: string; content: string };
/** 자동 답변은 이 응답으로만 온다. 이력 조회와 실시간 알림에는 없다. */
export type SentSupportMessage = SupportMessage & {
  faqAnswer?: { id: string; seq: number; content: string };
  faqNotice?: string;
};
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
  return readSupport<SupportConversation>(conversationPath(id), signal);
}

/** 비회원 요청이 겹쳐 거절된 읽기는 잠시 뒤 한 번만 다시 읽는다. 쓰기는 자동으로 다시 보내지 않는다. */
async function readSupport<T>(path: string, signal: AbortSignal): Promise<T> {
  const read = () => apiFetch<T>(path, { cache: 'no-store', signal });
  try {
    return await read();
  } catch (cause) {
    if (!isGuestSessionBusy(cause)) throw cause;
    await new Promise((resolve) => setTimeout(resolve, busyReadDelayMs));
    signal.throwIfAborted();
    return read();
  }
}

export async function getSupportMessages(id: string, afterSeq: number, signal: AbortSignal) {
  const messages: SupportMessage[] = [];
  let cursor = afterSeq;
  let lastSeq: number | undefined;

  while (true) {
    const page = await readSupport<MessagePage>(
      `${conversationPath(id)}/messages?cursor=${cursor}`,
      signal,
    );
    // 첫 페이지에서 관측한 상한까지만 추가 페이지를 요청하되, 이미 받은 페이지는 통째로 반영한다.
    const throughSeq = (lastSeq ??= page.lastSeq);
    if (page.nextCursor < cursor || (page.hasNext && page.nextCursor === cursor)) {
      throw new ApiError('invalidResponse', null, null, null);
    }
    messages.push(...page.messages);
    cursor = page.nextCursor;
    if (!page.hasNext || cursor >= throughSeq) return { messages, cursor };
  }
}

export function sendSupportMessage(
  id: string,
  content: string,
  idempotencyKey: string,
  signal: AbortSignal,
) {
  return apiFetch<SentSupportMessage>(`${conversationPath(id)}/messages`, {
    method: 'POST',
    json: { content, includeFaqAnswer: true },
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

export function resolveSupportConversation(
  id: string,
  answerMessageId: string,
  signal: AbortSignal,
) {
  return apiFetch<SupportConversation>(`${conversationPath(id)}/resolve`, {
    method: 'POST',
    json: { answerMessageId },
    signal,
  });
}

/** 상담 시간 안내. 안내가 없거나 모르는 코드 · 읽을 수 없는 시각이면 null — 기본 대기 문구만 보인다. */
export function supportHoursNotice(
  notice: SupportHandoffNotice | undefined,
  labels: Dictionary['support']['hours'],
  locale: Locale,
  timeZone?: string,
): string | null {
  const code = notice?.code?.code;
  const outside = code === 'RECEIVED_OUTSIDE_HOURS';
  if (!notice || (!outside && code !== 'RECEIVED_WITHIN_HOURS')) return null;
  const iso = outside ? notice.nextOpenAt : notice.closesAt;
  if (iso && Number.isNaN(Date.parse(iso))) return null;
  // 매장과 고객의 시간대가 다를 수 있어 고객 시간대로 보이고 그 이름을 붙인다.
  const time =
    iso &&
    new Intl.DateTimeFormat(locale === 'ko' ? 'ko-KR' : 'en-US', {
      month: 'long',
      day: 'numeric',
      weekday: 'short',
      hour: 'numeric',
      minute: '2-digit',
      timeZoneName: 'short',
      timeZone,
    }).format(new Date(iso));
  const minutes = notice.expectedResponseMinutes;
  const sentences = outside
    ? [labels.outside, time && fill(labels.nextOpen, { time })]
    : [
        time && fill(labels.openUntil, { time }),
        minutes && fill(labels.expectedResponse, { minutes }),
      ];
  return sentences.filter(Boolean).join(' ') || null;
}

export function mergeSupportMessages(
  previous: readonly SupportMessage[],
  received: readonly SupportMessage[],
): SupportMessage[] {
  const messages = new Map(previous.map((message) => [message.seq, message]));
  for (const message of received) messages.set(message.seq, message);
  return [...messages.values()].sort((left, right) => left.seq - right.seq);
}
