/**
 * 상품 상세 조회 이벤트(#227, BE 계약 `backend/docs/visit-analytics.md` "#227 소비 계약").
 * 상세 화면 한 번 들어온 것을 이벤트 한 건으로, 같은 출처 BFF(`/api/v1/analytics/events`)에 보낸다.
 *
 * 보내지 않는 것: 페이지 조회 · 체류 시간 · referrer · UTM · 방문자 식별자 · 회원 id — BE 계약이 아직 없거나(후속 범위) 이 기능이 모으지 않는 값이다.
 * 회원 여부는 BFF 가 httpOnly 쿠키로 정한다(JS 는 토큰을 모른다).
 */
export const ANALYTICS_EVENTS_URL = '/api/v1/analytics/events';

const PRODUCT_ID = /^[1-9]\d{0,18}$/;
const MAX_PRODUCT_ID = BigInt('9223372036854775807');

/** 양의 64비트 정수 문자열만 받는다(BE 계약). 아니면 보내지 않는다 */
export function isProductId(value: string): boolean {
  return PRODUCT_ID.test(value) && BigInt(value) <= MAX_PRODUCT_ID;
}

/** `consent: true` 는 동의한 뒤에만 이 본문을 만든다는 뜻이다 — 동의 확인은 부르는 쪽(`flushProductView`)이 먼저 한다 */
export function productViewBody(productId: string, eventId: string): string {
  return JSON.stringify({ type: 'PRODUCT_VIEW', eventId, productId, consent: true });
}

type RandomSource = Pick<Crypto, 'getRandomValues'> & { randomUUID?: () => string };

/**
 * 무작위 UUID v4. `crypto.randomUUID` 는 보안 컨텍스트(https · localhost)에서만 있어, 없으면 `getRandomValues` 로 같은 모양을 만든다.
 * 조회 한 번에 하나를 만들고, 그 조회를 다시 보낼 때는 같은 값을 쓴다(BE 가 중복을 지운다).
 */
export function newEventId(source: RandomSource = crypto): string {
  if (typeof source.randomUUID === 'function') return source.randomUUID();
  const bytes = source.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6]! & 0x0f) | 0x40;
  bytes[8] = (bytes[8]! & 0x3f) | 0x80;
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

export type SendDeps = {
  sendBeacon?: ((url: string, data: Blob) => boolean) | undefined;
  fetch?: typeof fetch | undefined;
};

/**
 * 한 번 보낸다 — `sendBeacon`(Blob `text/plain;charset=UTF-8`, 화면을 떠나도 브라우저가 보낸다)을 먼저 쓰고,
 * 없거나 큐에 넣지 못하면 `fetch(..., { keepalive: true })` 다. 응답 · 실패는 보지 않는다(조용히 무시, 재시도하지 않는다).
 */
export function sendAnalyticsEvent(body: string, deps: SendDeps): 'beacon' | 'fetch' | 'none' {
  if (deps.sendBeacon) {
    try {
      if (
        deps.sendBeacon(
          ANALYTICS_EVENTS_URL,
          new Blob([body], { type: 'text/plain;charset=UTF-8' }),
        )
      ) {
        return 'beacon';
      }
    } catch {
      // fetch 로 넘어간다
    }
  }
  if (deps.fetch) {
    try {
      void deps
        .fetch(ANALYTICS_EVENTS_URL, {
          method: 'POST',
          body,
          headers: { 'content-type': 'application/json' },
          keepalive: true,
          credentials: 'same-origin',
        })
        .catch(() => undefined);
      return 'fetch';
    } catch {
      return 'none';
    }
  }
  return 'none';
}

/** 브라우저의 전송 수단. `sendBeacon` 은 navigator 에 묶어 부른다(떼어 부르면 Illegal invocation) */
export function browserSendDeps(): SendDeps {
  const nav = typeof navigator === 'undefined' ? undefined : navigator;
  return {
    sendBeacon: nav && typeof nav.sendBeacon === 'function' ? nav.sendBeacon.bind(nav) : undefined,
    fetch: typeof fetch === 'function' ? fetch : undefined,
  };
}

/** 상세 화면 한 번의 조회. 같은 화면이 다시 렌더되거나 StrictMode 로 effect 가 두 번 돌아도 같은 칸을 쓴다 */
export type ViewSlot = { productId: string; eventId: string; sent: boolean };

/** 같은 상품이면 지금 칸을 그대로(같은 UUID), 다른 상품이면 새 칸(새 UUID) */
export function slotFor(
  current: ViewSlot | null,
  productId: string,
  createId: () => string = newEventId,
): ViewSlot {
  if (current && current.productId === productId) return current;
  return { productId, eventId: createId(), sent: false };
}

/**
 * 보낼 때가 되면 부른다. 이미 보냈거나 지금 동의 상태가 아니면 보내지 않는다(철회는 다음 전송부터 바로 막힌다).
 * 보내기 전에 `sent` 를 세워 한 칸이 두 번 나가지 않게 한다 — 재시도하지 않으므로 실패해도 다시 보내지 않는다.
 */
export function flushProductView(
  slot: ViewSlot,
  granted: () => boolean,
  send: (body: string) => unknown,
): boolean {
  if (slot.sent || !granted()) return false;
  slot.sent = true;
  send(productViewBody(slot.productId, slot.eventId));
  return true;
}

type IdleHost = {
  requestIdleCallback?: (run: () => void, options?: { timeout: number }) => number;
  cancelIdleCallback?: (handle: number) => void;
  setTimeout: (run: () => void, ms: number) => unknown;
  clearTimeout: (handle: never) => void;
};

/**
 * 화면이 그려진 뒤 한가할 때 한 번 부른다(늦어도 2초). `requestIdleCallback` 이 없는 브라우저(Safari)는 짧은 타이머다.
 * 돌려준 함수로 취소한다 — 화면을 떠나면 보내지 않는다.
 */
export function scheduleIdle(
  run: () => void,
  host: IdleHost = globalThis as unknown as IdleHost,
): () => void {
  if (typeof host.requestIdleCallback === 'function') {
    const handle = host.requestIdleCallback(run, { timeout: 2000 });
    return () => host.cancelIdleCallback?.(handle);
  }
  const handle = host.setTimeout(run, 300);
  return () => host.clearTimeout(handle as never);
}
