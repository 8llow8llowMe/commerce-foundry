import { ApiError } from '@cf/api-client';
import {
  getSupportStreamTicket,
  isGuestSessionBusy,
  withSupportRequest,
  type SupportStreamTicket,
} from './support';
import { readSupportAnswerFrame, type SupportAnswerFrame } from './support-answer';

const streamPath = '/ws/v1/support';
const handshakeTimeout = 15_000;
const heartbeatInterval = 25_000;
const readCoalesceMs = 100;
const pollingInterval = 5000;
const maxRetryMs = 30_000;
const maxFailures = 5;

export type SupportResumeState = 'paused' | 'checking' | 'failed' | 'restored';
export type SupportConnectionState = 'connecting' | 'live' | 'polling' | 'fallback';

type Options = {
  conversationId: string;
  cursor: () => number;
  sync: (signal: AbortSignal) => Promise<void>;
  onAccessLost: (error: ApiError) => void;
  onResume: (state: SupportResumeState) => void;
  onConnection: (state: SupportConnectionState) => void;
  /** 작성 중인 자동 답변의 조각. 구독이 끊기면 null — 놓친 조각은 다시 오지 않는다 */
  onAnswer: (frame: SupportAnswerFrame | null) => void;
  /** 비회원만 — 서버에서 겹치면 안 되는 요청을 보내기 전에 차례를 얻는다(`createGuestTurns`) */
  takeTurn?: ((signal: AbortSignal) => Promise<() => void>) | undefined;
};

export function supportStreamUrl(origin: string, response: SupportStreamTicket): string {
  const url = new URL(streamPath, origin);
  if (
    !response ||
    response.path !== streamPath ||
    typeof response.ticket !== 'string' ||
    !/^[A-Za-z0-9_-]{43}$/.test(response.ticket) ||
    !Number.isSafeInteger(response.expiresInSeconds) ||
    response.expiresInSeconds <= 0
  ) {
    throw new ApiError('invalidResponse', null, null, null);
  }
  if (url.protocol === 'https:') url.protocol = 'wss:';
  else if (url.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname))
    url.protocol = 'ws:';
  else throw new ApiError('invalidResponse', null, null, null);

  url.searchParams.set('ticket', response.ticket);
  return url.href;
}

export function isSupportAccessError(error: unknown): error is ApiError {
  return (
    error instanceof ApiError &&
    (error.kind === 'unauthorized' || error.kind === 'forbidden' || error.kind === 'notFound')
  );
}

function readRetryDelay(error: unknown) {
  if (!(error instanceof ApiError) || error.kind !== 'rateLimited') return 0;
  return Math.min(Math.max(error.retryAfterSec ?? 3, 1) * 1000, 2_147_483_647);
}

function isTransientTicketFailure(error: unknown) {
  if (error instanceof ApiError) {
    return (
      error.kind === 'network' ||
      error.kind === 'rateLimited' ||
      isGuestSessionBusy(error) ||
      (error.status !== null && error.status >= 500)
    );
  }
  return error instanceof DOMException && error.name === 'TimeoutError';
}

function readFrame(data: unknown): Record<string, unknown> | undefined {
  if (typeof data !== 'string') return;
  try {
    const frame: unknown = JSON.parse(data);
    if (frame && typeof frame === 'object') return { ...frame };
  } catch {
    // 원시 프레임과 연결 주소는 로그에 남기지 않는다.
  }
}

export function startSupportRealtime(options: Options) {
  let end: (() => void) | undefined;
  let ticketNotBefore = 0;
  let readNotBefore = 0;
  let recoverOnOnline: (() => void) | undefined;
  let accessLost = false;
  let requestSync: ((queueFollowUp: boolean) => void) | undefined;

  function suspend() {
    end?.();
    end = undefined;
    requestSync = undefined;
    recoverOnOnline = undefined;
    options.onResume('paused');
  }

  function activate(recheck: boolean) {
    if (end || accessLost) return;
    const controller = new AbortController();
    const { signal } = controller;
    let socket: WebSocket | undefined;
    let retryTimer: ReturnType<typeof setTimeout> | undefined;
    let socketTimer: ReturnType<typeof setTimeout> | undefined;
    let readTimer: ReturnType<typeof setTimeout> | undefined;
    let pollTimer: ReturnType<typeof setInterval> | undefined;
    let subscribed = false;
    let endSubscribing: (() => void) | undefined;
    let failures = 0;
    let policyFailures = 0;
    let readFailures = 0;
    let readFailed = false;
    let retryExhausted = false;
    let restartRequested = false;
    let reading = false;
    let dirty = false;

    function dropSocket() {
      clearTimeout(socketTimer);
      socket = undefined;
      if (subscribed) options.onAnswer(null);
      subscribed = false;
      endSubscribing?.();
    }

    function closeSocket() {
      const previous = socket;
      dropSocket();
      previous?.close();
    }

    function stopPolling() {
      clearInterval(pollTimer);
      pollTimer = undefined;
    }

    function startPolling() {
      pollTimer ??= setInterval(() => {
        if (!reading && readTimer === undefined) queueRead(0);
      }, pollingInterval);
      if (!readFailed) options.onConnection('polling');
    }

    end = () => {
      controller.abort();
      stopPolling();
      clearTimeout(readTimer);
      clearTimeout(retryTimer);
      closeSocket();
    };

    function reportAccessLost(error: ApiError) {
      accessLost = true;
      suspend();
      options.onAccessLost(error);
    }

    function queueRead(delay = readCoalesceMs) {
      if (signal.aborted || readFailures >= maxFailures) return;
      dirty = true;
      if (reading || readTimer !== undefined) return;
      readTimer = setTimeout(
        () => {
          readTimer = undefined;
          void reread();
        },
        Math.max(delay, readNotBefore - Date.now()),
      );
    }

    async function reread() {
      if (!dirty || signal.aborted) return;
      let delay = readCoalesceMs;
      let endTurn: (() => void) | undefined;
      reading = true;
      if (recheck) options.onResume('checking');
      try {
        // 기다리는 동안 쌓인 알림은 이 조회 한 번으로 확인한다.
        if (options.takeTurn) endTurn = await options.takeTurn(signal);
        dirty = false;
        const subscription = subscribed ? socket : undefined;
        await withSupportRequest(signal, options.sync, handshakeTimeout);
        signal.throwIfAborted();
        readFailures = 0;
        readFailed = false;
        readNotBefore = 0;
        if (recheck) {
          recheck = false;
          options.onResume('restored');
          void connect();
        } else if (retryExhausted && (pollTimer === undefined || restartRequested)) {
          retryExhausted = false;
          restartRequested = false;
          failures = 0;
          void connect();
        } else if (subscription && socket === subscription) {
          // 교체된 소켓의 스냅숏은 해당 구독에서 시작한 REST 읽기로 확인한다.
          stopPolling();
          options.onConnection('live');
        } else if (pollTimer !== undefined) {
          options.onConnection('polling');
        }
      } catch (error) {
        if (signal.aborted) return;
        if (isSupportAccessError(error)) {
          reportAccessLost(error);
          return;
        }
        if (recheck) options.onResume('failed');
        else options.onConnection('fallback');
        readFailures += 1;
        readFailed = true;
        delay = Math.max(readRetryDelay(error), 1000 * 2 ** readFailures);
        readNotBefore = Date.now() + delay;
        dirty = readFailures < maxFailures;
      } finally {
        endTurn?.();
        reading = false;
        if (dirty) queueRead(delay);
      }
    }

    function retry(delay = 0) {
      if (signal.aborted) return;
      if (++failures >= maxFailures || policyFailures >= 2) {
        retryExhausted = policyFailures < 2;
        if (readFailed || pollTimer === undefined) options.onConnection('fallback');
        return;
      }
      if (!readFailed && pollTimer === undefined) options.onConnection('connecting');
      const backoff = Math.min(maxRetryMs, 1000 * 2 ** (failures - 1) * (1 + Math.random() / 2));
      retryTimer = setTimeout(() => void connect(), Math.max(delay, backoff));
    }

    function monitor(connection: WebSocket, wait: number, action: () => void) {
      clearTimeout(socketTimer);
      socketTimer = setTimeout(() => {
        if (!signal.aborted && socket === connection) action();
      }, wait);
    }

    function connectionFailed() {
      closeSocket();
      retry();
    }

    function ping(connection: WebSocket) {
      monitor(connection, heartbeatInterval, () => {
        connection.send(JSON.stringify({ type: 'ping' }));
        monitor(connection, handshakeTimeout, connectionFailed);
      });
    }

    async function subscribe(connection: WebSocket) {
      if (options.takeTurn) {
        // 서버는 구독의 첫 스냅숏을 읽을 때도 비회원 자격을 잠근다. 스냅숏이 오거나 연결이 끝나면 차례를 놓는다.
        const endTurn = await options.takeTurn(signal).catch(() => undefined);
        if (signal.aborted || socket !== connection) {
          endTurn?.();
          return;
        }
        endSubscribing = endTurn;
      }
      if (signal.aborted || socket !== connection) return;
      connection.send(JSON.stringify({ type: 'subscribe', afterSeq: options.cursor() }));
    }

    async function connect() {
      if (signal.aborted) return;
      if (!readFailed && pollTimer === undefined) options.onConnection('connecting');
      const remaining = ticketNotBefore - Date.now();
      if (remaining > 0) {
        retryTimer = setTimeout(() => void connect(), remaining);
        return;
      }
      let endTurn: (() => void) | undefined;
      try {
        if (options.takeTurn) endTurn = await options.takeTurn(signal);
        const ticket = await withSupportRequest(
          signal,
          (requestSignal) => getSupportStreamTicket(options.conversationId, requestSignal),
          handshakeTimeout,
        );
        signal.throwIfAborted();
        const connection = new WebSocket(supportStreamUrl(window.location.origin, ticket));
        socket = connection;
        monitor(connection, handshakeTimeout, connectionFailed);
        connection.onopen = () => void subscribe(connection);
        connection.onmessage = ({ data }) => {
          if (signal.aborted || socket !== connection) return;
          const frame = readFrame(data);
          const type = frame?.type;
          if (type === 'snapshot' && !subscribed) {
            subscribed = true;
            failures = 0;
            endSubscribing?.();
            ping(connection);
          }
          if (!subscribed) return;
          if (type === 'pong') ping(connection);
          if (
            type === 'snapshot' ||
            type === 'message.created' ||
            type === 'conversation.status.changed'
          ) {
            // 스냅숏 절단이나 순번 누락을 포함해 현재 세션의 REST 소유 확인을 거쳐서만 표시한다.
            queueRead();
          } else if (frame && (type === 'answer.delta' || type === 'answer.discarded')) {
            // 조각은 이력에 없으므로 다시 읽지 않는다.
            const answer = readSupportAnswerFrame(frame, options.conversationId);
            if (answer) options.onAnswer(answer);
          }
        };
        connection.onclose = ({ code }) => {
          if (signal.aborted || socket !== connection) return;
          dropSocket();
          policyFailures = code === 1008 ? policyFailures + 1 : 0;
          if (code === 1008) stopPolling();
          retry();
        };
      } catch (error) {
        if (signal.aborted) return;
        if (isSupportAccessError(error)) {
          reportAccessLost(error);
          return;
        }
        const transient = isTransientTicketFailure(error);
        if (transient) startPolling();
        else stopPolling();
        if (!transient && error instanceof ApiError && error.kind === 'invalidResponse') {
          options.onConnection('fallback');
          return;
        }
        const delay = readRetryDelay(error);
        if (delay) ticketNotBefore = Date.now() + delay;
        retry(delay);
      } finally {
        endTurn?.();
      }
    }

    requestSync = (queueFollowUp) => {
      if (!queueFollowUp && (!recheck || reading)) return;
      if (readFailures >= maxFailures) readFailures = 0;
      restartRequested ||= retryExhausted;
      queueRead(0);
    };
    recoverOnOnline = () => {
      if (retryExhausted || readFailures >= maxFailures) requestSync?.(true);
    };
    if (recheck) {
      options.onResume('checking');
      queueRead(0);
    } else void connect();
  }

  let blurred = false;
  function onVisibility() {
    if (document.visibilityState === 'hidden' || blurred || !document.hasFocus()) suspend();
    else activate(true);
  }
  function onBlur() {
    blurred = true;
    suspend();
  }
  function onFocus() {
    blurred = false;
    onVisibility();
  }

  const onOnline = () => recoverOnOnline?.();
  document.addEventListener('visibilitychange', onVisibility);
  window.addEventListener('blur', onBlur);
  window.addEventListener('focus', onFocus);
  window.addEventListener('online', onOnline);
  window.addEventListener('pagehide', suspend);
  window.addEventListener('pageshow', onVisibility);
  if (document.visibilityState === 'hidden' || !document.hasFocus()) suspend();
  else activate(false);

  return {
    retryResume: () => requestSync?.(false),
    sync: () => requestSync?.(true),
    stop() {
      end?.();
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener('blur', onBlur);
      window.removeEventListener('focus', onFocus);
      window.removeEventListener('online', onOnline);
      window.removeEventListener('pagehide', suspend);
      window.removeEventListener('pageshow', onVisibility);
    },
  };
}
