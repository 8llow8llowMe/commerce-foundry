import { ApiError } from '@cf/api-client';
import { getSupportStreamTicket, withSupportRequest, type SupportStreamTicket } from './support';

const streamPath = '/ws/v1/support';
const handshakeTimeout = 15_000;
const heartbeatInterval = 25_000;
const readCoalesceMs = 100;
const maxRetryMs = 30_000;
const maxFailures = 5;

type Options = {
  conversationId: string;
  cursor: () => number;
  sync: (signal: AbortSignal) => Promise<void>;
  onAccessLost: (error: ApiError) => void;
  onSuspended: (suspended: boolean) => void;
  onConnection: (state: 'connecting' | 'live' | 'fallback') => void;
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

function notificationType(data: unknown): string | undefined {
  if (typeof data !== 'string') return;
  try {
    const frame: unknown = JSON.parse(data);
    if (frame && typeof frame === 'object' && 'type' in frame && typeof frame.type === 'string') {
      return frame.type;
    }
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
  let manualSync: (() => void) | undefined;

  function suspend() {
    end?.();
    end = undefined;
    manualSync = undefined;
    recoverOnOnline = undefined;
    options.onSuspended(true);
  }

  function activate(recheck: boolean) {
    if (end || accessLost) return;
    const controller = new AbortController();
    const { signal } = controller;
    let socket: WebSocket | undefined;
    let retryTimer: ReturnType<typeof setTimeout> | undefined;
    let socketTimer: ReturnType<typeof setTimeout> | undefined;
    let readTimer: ReturnType<typeof setTimeout> | undefined;
    let subscribed = false;
    let failures = 0;
    let policyFailures = 0;
    let readFailures = 0;
    let retryExhausted = false;
    let reading = false;
    let dirty = false;

    function closeSocket() {
      clearTimeout(socketTimer);
      const previous = socket;
      socket = undefined;
      subscribed = false;
      previous?.close();
    }

    end = () => {
      controller.abort();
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
      dirty = false;
      let delay = readCoalesceMs;
      reading = true;
      try {
        await withSupportRequest(signal, options.sync, handshakeTimeout);
        signal.throwIfAborted();
        readFailures = 0;
        readNotBefore = 0;
        if (subscribed) options.onConnection('live');
        if (recheck) {
          recheck = false;
          options.onSuspended(false);
          void connect();
        } else if (retryExhausted) {
          retryExhausted = false;
          failures = 0;
          void connect();
        }
      } catch (error) {
        if (signal.aborted) return;
        if (isSupportAccessError(error)) {
          reportAccessLost(error);
          return;
        }
        options.onConnection('fallback');
        readFailures += 1;
        delay = Math.max(readRetryDelay(error), 1000 * 2 ** readFailures);
        readNotBefore = Date.now() + delay;
        dirty = readFailures < maxFailures;
      } finally {
        reading = false;
        if (dirty) queueRead(delay);
      }
    }

    function retry(delay = 0) {
      if (signal.aborted) return;
      if (++failures >= maxFailures || policyFailures >= 2) {
        retryExhausted = policyFailures < 2;
        options.onConnection('fallback');
        return;
      }
      options.onConnection('connecting');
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

    async function connect() {
      if (signal.aborted) return;
      options.onConnection('connecting');
      const remaining = ticketNotBefore - Date.now();
      if (remaining > 0) {
        retryTimer = setTimeout(() => void connect(), remaining);
        return;
      }
      try {
        const ticket = await withSupportRequest(
          signal,
          (requestSignal) => getSupportStreamTicket(options.conversationId, requestSignal),
          handshakeTimeout,
        );
        signal.throwIfAborted();
        const connection = new WebSocket(supportStreamUrl(window.location.origin, ticket));
        socket = connection;
        monitor(connection, handshakeTimeout, connectionFailed);
        connection.onopen = () => {
          if (signal.aborted || socket !== connection) return;
          connection.send(JSON.stringify({ type: 'subscribe', afterSeq: options.cursor() }));
        };
        connection.onmessage = ({ data }) => {
          if (signal.aborted || socket !== connection) return;
          const type = notificationType(data);
          if (type === 'snapshot' && !subscribed) {
            subscribed = true;
            failures = 0;
            options.onConnection('live');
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
          }
        };
        connection.onclose = ({ code }) => {
          if (signal.aborted || socket !== connection) return;
          socket = undefined;
          subscribed = false;
          clearTimeout(socketTimer);
          policyFailures = code === 1008 ? policyFailures + 1 : 0;
          retry();
        };
      } catch (error) {
        if (signal.aborted) return;
        if (isSupportAccessError(error)) reportAccessLost(error);
        else if (error instanceof ApiError && error.kind === 'invalidResponse')
          options.onConnection('fallback');
        else {
          const delay = readRetryDelay(error);
          if (delay) ticketNotBefore = Date.now() + delay;
          retry(delay);
        }
      }
    }

    manualSync = () => {
      if (readFailures >= maxFailures) readFailures = 0;
      queueRead(0);
    };
    recoverOnOnline = () => {
      if (retryExhausted || readFailures >= maxFailures) manualSync?.();
    };
    if (recheck) {
      options.onConnection('connecting');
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
    sync: () => manualSync?.(),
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
