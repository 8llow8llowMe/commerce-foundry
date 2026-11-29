import { describe, expect, it, vi } from 'vitest';
import {
  ANALYTICS_EVENTS_URL,
  flushProductView,
  isProductId,
  newEventId,
  productViewBody,
  scheduleIdle,
  sendAnalyticsEvent,
  slotFor,
} from './product-view';

const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

describe('isProductId', () => {
  it.each([
    ['42', true],
    ['9223372036854775807', true],
    ['9223372036854775808', false],
    ['0', false],
    ['042', false],
    ['-1', false],
    ['1.5', false],
    ['abc', false],
    ['', false],
  ])('%s → %s', (value, expected) => {
    expect(isProductId(value)).toBe(expected);
  });
});

describe('productViewBody', () => {
  it('BE 계약 모양 한 건이다', () => {
    expect(JSON.parse(productViewBody('42', 'id-1'))).toEqual({
      type: 'PRODUCT_VIEW',
      eventId: 'id-1',
      productId: '42',
      consent: true,
    });
  });
});

describe('newEventId', () => {
  it('randomUUID 가 있으면 그것을 쓴다', () => {
    expect(newEventId(crypto)).toMatch(UUID_V4);
  });

  it('보안 컨텍스트가 아니어서 randomUUID 가 없으면 getRandomValues 로 v4 를 만든다', () => {
    const id = newEventId({ getRandomValues: crypto.getRandomValues.bind(crypto) });
    expect(id).toMatch(UUID_V4);
  });
});

describe('sendAnalyticsEvent', () => {
  const body = productViewBody('42', 'id-1');

  it('beacon 이 있으면 text/plain UTF-8 Blob 으로 BFF 에 보낸다', async () => {
    const sendBeacon = vi.fn<(url: string, data: Blob) => boolean>().mockReturnValue(true);
    const fetchImpl = vi.fn<typeof fetch>();

    expect(sendAnalyticsEvent(body, { sendBeacon, fetch: fetchImpl })).toBe('beacon');

    const [url, blob] = sendBeacon.mock.calls[0]!;
    expect(url).toBe(ANALYTICS_EVENTS_URL);
    expect(blob.type).toBe('text/plain;charset=utf-8');
    expect(await blob.text()).toBe(body);
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it('beacon 이 없거나 큐에 넣지 못하면 fetch keepalive 로 대신한다', () => {
    const fetchImpl = vi.fn<typeof fetch>().mockResolvedValue(new Response(null, { status: 204 }));

    expect(sendAnalyticsEvent(body, { fetch: fetchImpl })).toBe('fetch');
    expect(sendAnalyticsEvent(body, { sendBeacon: () => false, fetch: fetchImpl })).toBe('fetch');

    const [url, init] = fetchImpl.mock.calls[0]!;
    expect(url).toBe(ANALYTICS_EVENTS_URL);
    expect(init).toMatchObject({ method: 'POST', body, keepalive: true });
    expect(new Headers(init!.headers).get('content-type')).toBe('application/json');
  });

  it('실패는 조용히 무시한다', async () => {
    const fetchImpl = vi.fn<typeof fetch>().mockRejectedValue(new TypeError('offline'));
    const sendBeacon = () => {
      throw new TypeError('blocked');
    };

    expect(sendAnalyticsEvent(body, { sendBeacon, fetch: fetchImpl })).toBe('fetch');
    await Promise.resolve();
    expect(sendAnalyticsEvent(body, {})).toBe('none');
  });
});

describe('한 조회에 이벤트 하나', () => {
  it('같은 상품이면 같은 칸(UUID)을, 다른 상품이면 새 칸을 쓴다', () => {
    const createId = vi.fn<() => string>().mockReturnValueOnce('a').mockReturnValueOnce('b');

    const first = slotFor(null, '42', createId);
    const rerender = slotFor(first, '42', createId);
    const next = slotFor(rerender, '43', createId);

    expect(rerender).toBe(first);
    expect(first.eventId).toBe('a');
    expect(next.eventId).toBe('b');
    expect(createId).toHaveBeenCalledTimes(2);
  });

  it('동의 상태면 한 번만 보낸다 — effect 가 두 번 돌아도', () => {
    const send = vi.fn();
    const slot = slotFor(null, '42', () => 'id-1');

    expect(flushProductView(slot, () => true, send)).toBe(true);
    expect(flushProductView(slotFor(slot, '42'), () => true, send)).toBe(false);

    expect(send).toHaveBeenCalledTimes(1);
    expect(JSON.parse(send.mock.calls[0]![0] as string)).toMatchObject({ eventId: 'id-1' });
  });

  it('고르지 않았거나 철회했으면 보내지 않고, 나중에 동의하면 같은 UUID 로 보낸다', () => {
    const send = vi.fn();
    const slot = slotFor(null, '42', () => 'id-1');

    expect(flushProductView(slot, () => false, send)).toBe(false);
    expect(send).not.toHaveBeenCalled();

    expect(flushProductView(slot, () => true, send)).toBe(true);
    expect(JSON.parse(send.mock.calls[0]![0] as string)).toMatchObject({ eventId: 'id-1' });
  });
});

describe('scheduleIdle', () => {
  it('requestIdleCallback 이 있으면 한가할 때(늦어도 2초) 부르고, 취소할 수 있다', () => {
    const requestIdleCallback = vi.fn().mockReturnValue(7);
    const cancelIdleCallback = vi.fn();
    const run = vi.fn();

    const cancel = scheduleIdle(run, {
      requestIdleCallback,
      cancelIdleCallback,
      setTimeout: vi.fn(),
      clearTimeout: vi.fn(),
    });
    cancel();

    expect(requestIdleCallback).toHaveBeenCalledWith(run, { timeout: 2000 });
    expect(cancelIdleCallback).toHaveBeenCalledWith(7);
  });

  it('없으면 짧은 타이머로 대신한다', () => {
    const setTimeout = vi.fn().mockReturnValue(3);
    const clearTimeout = vi.fn();
    const run = vi.fn();

    scheduleIdle(run, { setTimeout, clearTimeout })();

    expect(setTimeout).toHaveBeenCalledWith(run, 300);
    expect(clearTimeout).toHaveBeenCalledWith(3);
  });
});
