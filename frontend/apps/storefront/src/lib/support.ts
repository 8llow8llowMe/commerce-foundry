import { ApiError, apiFetch } from '@cf/api-client';
import type { Locale } from '@cf/ui';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import { fill } from '@/lib/i18n/format';

const conversationsPath = '/api/v1/support/conversations';
const guestSessionsPath = '/api/v1/support/guest-sessions';
const guestSessionLock = 'cf-support-guest-session';
const busyRetryDelayMs = 250;
/** 상담 조회 하나를 기다리는 시간. 비회원의 발급 · 삭제와 차례 기다림도 이 시간을 넘기지 않는다 */
export const supportRequestTimeoutMs = 15_000;

/** 같은 비회원의 다른 요청이 아직 처리 중이라는 409 */
export function isGuestSessionBusy(error: unknown) {
  return error instanceof ApiError && error.code === 'GUEST_SESSION_004';
}

/** 지우는 중인 자격. 늦게 끝난 삭제가 새로 받은 자격까지 지우지 않도록 발급이 기다린다 */
let clearing: Promise<unknown> = Promise.resolve();

/**
 * 비회원 상담 자격을 준비한다. 자격은 BFF 가 httpOnly 쿠키로 심으므로 여기서는 볼 수 없다.
 * 여러 탭이 함께 발급하면 마지막 쿠키만 남아 앞 탭의 대화를 잃는다 — 잠금이 있으면 한 탭씩 발급한다.
 */
export async function ensureSupportGuestSession(signal: AbortSignal): Promise<void> {
  await settled(clearing, signal);
  const ensure = () =>
    withSupportRequest(
      signal,
      (limited) => apiFetch<null>(guestSessionsPath, { method: 'POST', signal: limited }),
      supportRequestTimeoutMs,
    );
  // 보안 컨텍스트가 아니거나 오래된 브라우저에는 locks 가 없다.
  if (!navigator.locks) {
    await ensure();
    return;
  }
  // 앞 탭이 잠금을 놓지 않아도 끝없이 기다리지 않는다. 이 신호는 잠금을 얻은 뒤의 발급은 끊지 않는다.
  const waiting = new AbortController();
  const cancel = () => waiting.abort(signal.reason);
  signal.addEventListener('abort', cancel, { once: true });
  const timer = setTimeout(() => waiting.abort(timedOut()), supportRequestTimeoutMs);
  try {
    await navigator.locks.request(guestSessionLock, { signal: waiting.signal }, ensure);
  } finally {
    clearTimeout(timer);
    signal.removeEventListener('abort', cancel);
  }
}

/**
 * 이 브라우저의 비회원 상담 자격만 지운다. 서버의 상담 기록은 그대로다.
 * 창을 닫거나 화면을 떠나도 끝까지 지우도록 취소 신호를 받지 않는다.
 */
export async function clearSupportGuestSession(): Promise<void> {
  const request = withSupportRequest(
    new AbortController().signal,
    (limited) =>
      apiFetch<null>(guestSessionsPath, { method: 'DELETE', keepalive: true, signal: limited }),
    supportRequestTimeoutMs,
  );
  clearing = request;
  await request;
}

/**
 * 비회원의 상담 요청을 한 번에 하나씩 보낸다. 서버는 같은 비회원의 요청이 겹치면 기다리지 않고 거절하고,
 * 메시지를 저장한 뒤 자동 답변을 만들 때도 같은 잠금을 다시 잡아 그사이 겹친 조회가 답변을 잃게 한다.
 * BFF 는 취소를 상류로 전하지 않아 끊어도 서버의 잠금은 남으므로 쓰기는 끊지 않고 응답까지 기다린다.
 * 끊긴 조회는 바로 차례를 놓는다 — 그 뒤의 조회가 겹쳐 거절되면 `retryWhenBusy` 가 한 번 다시 보낸다.
 */
export function createGuestTurns() {
  let last: Promise<unknown> = Promise.resolve();
  let writes = new AbortController();
  return {
    /** 앞 요청이 끝나면 차례를 준다. 돌려받은 함수로 차례를 놓는다 */
    async take(signal: AbortSignal): Promise<() => void> {
      const previous = last;
      let release!: () => void;
      const held = new Promise<void>((resolve) => {
        release = resolve;
      });
      const turn = settled(previous, signal);
      // 기다리다 그만두면 다음 차례가 앞 요청을 이어서 기다린다.
      last = turn.then(
        () => held,
        () => previous,
      );
      await turn;
      return release;
    },
    /** 쓰기에 쓰는 신호. 창을 떠나도 서버는 계속 처리하므로 요청은 두고 결과만 버린다 */
    writeSignal: () => writes.signal,
    cancelWrites() {
      writes.abort();
      writes = new AbortController();
    },
  };
}

/** 앞 요청이 끝나길 기다린다. 결과는 묻지 않고, 시간이 넘으면 그냥 지나가며, 취소되면 멈춘다 */
async function settled(pending: Promise<unknown>, signal: AbortSignal): Promise<void> {
  try {
    await withSupportRequest(
      signal,
      (limited) =>
        Promise.race([
          pending,
          new Promise((_, reject) => {
            limited.addEventListener('abort', () => reject(limited.reason), { once: true });
          }),
        ]),
      supportRequestTimeoutMs,
    );
  } catch {
    signal.throwIfAborted();
  }
}

function timedOut() {
  return new DOMException('Request timed out', 'TimeoutError');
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
    timeoutMs === undefined ? undefined : setTimeout(() => controller.abort(timedOut()), timeoutMs);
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
/** 자동 답변은 이 응답에 먼저 오고, 같은 순번으로 이력 조회에도 있다. 고정 안내는 이 응답에만 있다. */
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

function readSupport<T>(path: string, signal: AbortSignal): Promise<T> {
  return retryWhenBusy(() => apiFetch<T>(path, { cache: 'no-store', signal }), signal);
}

/**
 * 비회원 요청이 겹쳐 거절되면 잠시 뒤 한 번만 다시 보낸다.
 * 읽기나 상담 열기처럼 두 번 보내도 결과가 같은 요청에만 쓴다 — 메시지는 자동으로 다시 보내지 않는다.
 */
export async function retryWhenBusy<T>(request: () => Promise<T>, signal: AbortSignal): Promise<T> {
  try {
    return await request();
  } catch (cause) {
    if (!isGuestSessionBusy(cause)) throw cause;
    await new Promise((resolve) => setTimeout(resolve, busyRetryDelayMs));
    signal.throwIfAborted();
    return request();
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
