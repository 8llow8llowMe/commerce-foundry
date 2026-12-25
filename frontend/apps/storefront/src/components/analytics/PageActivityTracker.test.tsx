// @vitest-environment jsdom
import { createAnalyticsEventHandler } from '@cf/api-client/server';
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  chooseConsent,
  CONSENT_COOKIE,
  consentCookie,
  resetConsentStateForTest,
} from '@/lib/analytics/consent';
import type { AttributionCatalogue } from '@/lib/analytics/attribution';
import { visitPageFor } from '@/lib/analytics/page-activity';
import { ANALYTICS_EVENTS_URL } from '@/lib/analytics/product-view';
import { PageActivityTracker } from './PageActivityTracker';

const usePathname = vi.hoisted(() => vi.fn<() => string>());
vi.mock('next/navigation', () => ({ usePathname }));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let container: HTMLDivElement;
let root: Root;
const idle = new Map<number, () => void>();
let nextHandle: number;
let time: number;
let visible: DocumentVisibilityState;
let online: boolean;
const fetchSpy = vi.fn<typeof fetch>();
const beaconSpy = vi.fn();

class TestBroadcastChannel extends EventTarget {
  static active: TestBroadcastChannel | null = null;
  postMessage = vi.fn<(choice: unknown) => void>();
  close = vi.fn();

  constructor() {
    super();
    TestBroadcastChannel.active = this;
  }

  receive(choice: unknown) {
    act(() => this.dispatchEvent(new MessageEvent('message', { data: choice })));
  }
}

function nav(pathname: string, catalogue?: AttributionCatalogue) {
  usePathname.mockReturnValue(pathname);
  act(() =>
    root.render(
      <StrictMode>
        <PageActivityTracker catalogue={catalogue} />
      </StrictMode>,
    ),
  );
}

function runIdle() {
  act(() => {
    const pending = [...idle.values()];
    idle.clear();
    for (const run of pending) run();
  });
}

function visibility(state: DocumentVisibilityState) {
  visible = state;
  act(() => document.dispatchEvent(new Event('visibilitychange')));
}

function windowEvent(type: string) {
  act(() => window.dispatchEvent(new Event(type)));
}

const events = () => fetchSpy.mock.calls.map(([, options]) => JSON.parse(String(options?.body)));

beforeEach(() => {
  resetConsentStateForTest();
  document.cookie = `${CONSENT_COOKIE}=; Max-Age=0; Path=/`;
  window.sessionStorage.clear();
  idle.clear();
  nextHandle = 1;
  time = 0;
  visible = 'visible';
  online = true;
  usePathname.mockReset();
  fetchSpy.mockReset().mockImplementation(async () => new Response(null, { status: 204 }));
  beaconSpy.mockReset();
  vi.stubGlobal('fetch', fetchSpy);
  TestBroadcastChannel.active = null;
  vi.stubGlobal('BroadcastChannel', TestBroadcastChannel);
  const beacon = typeof navigator.sendBeacon === 'function' ? navigator.sendBeacon : undefined;
  Object.defineProperty(navigator, 'sendBeacon', { value: beaconSpy, configurable: true });
  vi.stubGlobal('requestIdleCallback', (run: () => void) => {
    const handle = nextHandle++;
    idle.set(handle, run);
    return handle;
  });
  vi.stubGlobal('cancelIdleCallback', (handle: number) => idle.delete(handle));
  vi.spyOn(performance, 'now').mockImplementation(() => time);
  vi.spyOn(document, 'visibilityState', 'get').mockImplementation(() => visible);
  vi.spyOn(navigator, 'onLine', 'get').mockImplementation(() => online);
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
  // jsdom에는 보통 Beacon이 없으므로 설정 전 모양까지 복원한다.
  restoreBeacon = () => {
    if (beacon === undefined) Reflect.deleteProperty(navigator, 'sendBeacon');
    else Object.defineProperty(navigator, 'sendBeacon', { value: beacon, configurable: true });
  };
});
let restoreBeacon: () => void;

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  restoreBeacon();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  resetConsentStateForTest();
});

describe('선택 유입 수집', () => {
  const approvedCampaign = { utmSource: 'mail', utmMedium: 'email', utmCampaign: 'season' };
  const catalogue = {
    hosts: ['search.example.com'],
    campaigns: [approvedCampaign],
    internalHosts: [],
  };

  it('동의 전이나 기본 범위·유입 거절에 출처를 읽지 않는다', () => {
    const referrer = vi
      .spyOn(document, 'referrer', 'get')
      .mockReturnValue('https://search.example.com/');
    nav('/', catalogue);
    runIdle();
    expect(referrer).not.toHaveBeenCalled();
    expect(events()).toEqual([]);

    act(() => chooseConsent('granted'));
    runIdle();
    expect(events()).toEqual([
      {
        type: 'PAGE_VIEW',
        page: 'HOME',
        eventId: expect.any(String),
        consent: true,
        landing: true,
      },
    ]);
    expect(referrer).not.toHaveBeenCalled();

    act(() => chooseConsent('granted', undefined, true));
    nav('/cart', catalogue);
    runIdle();
    expect(events()).toHaveLength(2);
    expect(events()[1]).not.toHaveProperty('referrerHost');
    expect(referrer).not.toHaveBeenCalled();
  });

  it('저장한 유입 동의는 첫 페이지에 승인 필드만 넣고 체류나 다음 페이지에는 넣지 않는다', () => {
    const referrer = vi
      .spyOn(document, 'referrer', 'get')
      .mockReturnValue('https://search.example.com/private/path?email=synthetic%40example.com');
    const previous = window.location.pathname + window.location.search;
    window.history.replaceState(
      null,
      '',
      '/?utm_source=MAIL&utm_medium=email&utm_campaign=season&unknown=id_001',
    );
    try {
      act(() => chooseConsent('granted', undefined, true));
      nav('/', catalogue);
      runIdle();
      expect(events()[0]).toEqual({
        type: 'PAGE_VIEW',
        page: 'HOME',
        eventId: expect.any(String),
        consent: true,
        landing: true,
        referrerHost: 'search.example.com',
        ...approvedCampaign,
      });
      time = 3000;
      nav('/cart', catalogue);
      runIdle();
      expect(events().slice(1)).toEqual([
        { type: 'DWELL', page: 'HOME', eventId: expect.any(String), consent: true, seconds: 3 },
        {
          type: 'PAGE_VIEW',
          page: 'CART',
          eventId: expect.any(String),
          consent: true,
          landing: false,
        },
      ]);
      expect(referrer).toHaveBeenCalledTimes(1);
    } finally {
      window.history.replaceState(null, '', previous);
    }
  });

  it('첫 idle 전 기본 범위로 돌아가면 페이지 조회만 보낸다', () => {
    const referrer = vi
      .spyOn(document, 'referrer', 'get')
      .mockReturnValue('https://search.example.com/');
    act(() => chooseConsent('granted', undefined, true));
    nav('/', catalogue);
    act(() => chooseConsent('granted'));
    runIdle();
    expect(events()).toEqual([
      {
        type: 'PAGE_VIEW',
        page: 'HOME',
        eventId: expect.any(String),
        consent: true,
        landing: true,
      },
    ]);
    expect(referrer).not.toHaveBeenCalled();
  });

  it('설정이나 첫 idle 전 철회 시 출처를 읽지 않는다', () => {
    const referrer = vi
      .spyOn(document, 'referrer', 'get')
      .mockReturnValue('https://search.example.com/');
    act(() => chooseConsent('granted', undefined, true));
    nav('/');
    runIdle();
    expect(events()[0]).not.toHaveProperty('referrerHost');
    expect(referrer).not.toHaveBeenCalled();

    window.sessionStorage.clear();
    nav('/cart', catalogue);
    act(() => chooseConsent('denied'));
    runIdle();
    expect(events()).toHaveLength(1);
    expect(referrer).not.toHaveBeenCalled();
  });
});

describe('페이지 종류', () => {
  it.each([
    ['/', 'HOME'],
    ['/en/', 'HOME'],
    ['/ko/shop', 'PRODUCT_LIST'],
    ['/en/products/912345678901234567', 'PRODUCT_DETAIL'],
    ['/products/9223372036854775808', 'OTHER'],
    ['/cart', 'CART'],
    ['/checkout/payment', 'CHECKOUT'],
    ['/checkout/payment/fail', 'CHECKOUT'],
    ['/checkout/payment/success', 'ORDER'],
    ['/mypage/orders/123456789', 'ORDER'],
    ['/mypage/profile', 'MYPAGE'],
    ['/en/customer-care', 'CONTENT'],
    ['/en/preview/main', null],
    ['/login/oauth/example', null],
    // 새 비밀번호 화면(#1880)만 보내지 않는다. 이메일 요청 화면은 그대로 OTHER 다
    ['/password-reset', null],
    ['/en/password-reset/', null],
    ['/ko/password-reset', null],
    ['/password-reset/request', 'OTHER'],
    ['/en/password-reset/request', 'OTHER'],
    ['/unknown/example', 'OTHER'],
  ])('%s → %s', (path, expected) => {
    expect(visitPageFor(path!)).toBe(expected);
  });
});

describe('PageActivityTracker', () => {
  it.each([null, 'granted', 'denied'])(
    '현재 범위의 허용이 없으면 경로와 세션 저장소를 읽거나 UUID·예약을 만들지 않는다 (%s)',
    (stored) => {
      if (stored !== null) document.cookie = `${CONSENT_COOKIE}=${stored}; Path=/`;
      const makeId = vi.spyOn(crypto, 'randomUUID');
      const storage = vi.spyOn(window, 'sessionStorage', 'get');

      nav('/en/shop');
      visibility('hidden');
      windowEvent('pagehide');
      runIdle();

      expect(usePathname).not.toHaveBeenCalled();
      expect(storage).not.toHaveBeenCalled();
      expect(makeId).not.toHaveBeenCalled();
      expect(idle.size).toBe(0);
      expect(fetchSpy).not.toHaveBeenCalled();
      expect(beaconSpy).not.toHaveBeenCalled();
    },
  );

  it('상품 조회만 허용한 쿠키는 무시하고 새로 허용한 시점의 경로에서 시작한다', () => {
    document.cookie = `${CONSENT_COOKIE}=granted; Path=/`;
    nav('/shop');
    nav('/en/products/912345678901234567');
    runIdle();
    expect(fetchSpy).not.toHaveBeenCalled();

    time = 100_000;
    act(() => chooseConsent('granted'));
    expect(idle.size).toBe(1);
    runIdle();
    time = 102_400;
    visibility('hidden');

    const [page, dwell] = events();
    expect(page).toEqual({
      type: 'PAGE_VIEW',
      page: 'PRODUCT_DETAIL',
      landing: true,
      eventId: expect.any(String),
      consent: true,
    });
    expect(dwell).toEqual({
      type: 'DWELL',
      page: 'PRODUCT_DETAIL',
      seconds: 2,
      eventId: expect.any(String),
      consent: true,
    });
    const v4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
    expect(page.eventId).toMatch(v4);
    expect(dwell.eventId).toMatch(v4);
    expect(dwell.eventId).not.toBe(page.eventId);
    expect(fetchSpy.mock.calls[0]?.[0]).toBe(window.location.origin + ANALYTICS_EVENTS_URL);
    expect(fetchSpy.mock.calls[0]?.[1]).toMatchObject({
      method: 'POST',
      keepalive: true,
      mode: 'same-origin',
      redirect: 'error',
      credentials: 'same-origin',
      referrerPolicy: 'origin',
    });
    expect(fetchSpy.mock.calls.map(([, init]) => init?.body).join('')).not.toContain(
      '912345678901234567',
    );
    expect(beaconSpy).not.toHaveBeenCalled();
  });

  it('요청에서 원본 주소를 제외하고 같은 경로의 쿼리·해시 변경을 다시 세지 않는다', () => {
    const referrer = vi.spyOn(document, 'referrer', 'get');
    act(() => chooseConsent('granted'));
    window.history.replaceState({}, '', '/mypage/orders/123456789?secret=sample#fragment');
    nav('/mypage/orders/123456789');
    runIdle();
    window.history.replaceState({}, '', '/mypage/orders/123456789?secret=other#new');
    nav('/mypage/orders/123456789');
    runIdle();

    expect(referrer).not.toHaveBeenCalled();
    expect(events()).toEqual([
      {
        type: 'PAGE_VIEW',
        page: 'ORDER',
        landing: true,
        eventId: expect.any(String),
        consent: true,
      },
    ]);
    expect(fetchSpy.mock.calls.map(([, init]) => init?.body).join('')).not.toMatch(
      /secret|fragment|123456789/,
    );
  });

  it('SPA 전환은 이전 화면의 체류를 마치고, 숨김과 pagehide는 한 건만 보낸다', () => {
    document.cookie = consentCookie('granted', false);
    nav('/shop');
    runIdle();
    time = 2300;
    nav('/cart');
    runIdle();
    time = 3800;
    visibility('hidden');
    windowEvent('pagehide');
    visibility('visible');
    windowEvent('pageshow');
    runIdle();

    expect(events()).toEqual([
      {
        type: 'PAGE_VIEW',
        page: 'PRODUCT_LIST',
        landing: true,
        consent: true,
        eventId: expect.any(String),
      },
      {
        type: 'DWELL',
        page: 'PRODUCT_LIST',
        seconds: 2,
        consent: true,
        eventId: expect.any(String),
      },
      {
        type: 'PAGE_VIEW',
        page: 'CART',
        landing: false,
        consent: true,
        eventId: expect.any(String),
      },
      { type: 'DWELL', page: 'CART', seconds: 1, consent: true, eventId: expect.any(String) },
    ]);
    expect(new Set(events().map(({ eventId }) => eventId)).size).toBe(4);
  });

  it('새 이벤트의 최소 JSON을 같은 출처 BFF가 그대로 중계한다', async () => {
    const gatewayUrl = 'https://gateway.example.test';
    const gateway = vi
      .fn<typeof fetch>()
      .mockImplementation(async () => new Response(null, { status: 204 }));
    const handler = createAnalyticsEventHandler({
      enabled: true,
      gatewayUrl,
      fetch: gateway,
      clientIpHeader: null,
      cookies: {
        accessName: 'cf_at',
        refreshName: null,
        accessMaxAgeSec: 1800,
        secure: false,
      },
    });
    act(() => chooseConsent('granted'));
    nav('/mypage/orders/123456789');
    runIdle();
    time = 2000;
    windowEvent('pagehide');

    for (const [url, init] of fetchSpy.mock.calls) {
      expect(url).toBe(window.location.origin + ANALYTICS_EVENTS_URL);
      const headers = new Headers(init?.headers);
      // Sec-Fetch-Site가 없는 경우에도 정상 Origin으로 검사한다.
      headers.set('Origin', window.location.origin);
      headers.set('Referer', window.location.origin + '/');
      const response = await handler(new Request(url, { ...init, headers }));
      expect(response.status).toBe(204);
    }
    expect(gateway).toHaveBeenCalledTimes(2);
    expect(gateway.mock.calls.map(([url]) => url)).toEqual([
      gatewayUrl + ANALYTICS_EVENTS_URL,
      gatewayUrl + ANALYTICS_EVENTS_URL,
    ]);
    expect(
      gateway.mock.calls.map(([, init]) => new TextDecoder().decode(init?.body as ArrayBuffer)),
    ).toEqual(fetchSpy.mock.calls.map(([, init]) => init?.body));
    expect(gateway.mock.calls.map(([, init]) => new Headers(init?.headers).get('referer'))).toEqual(
      [null, null],
    );
  });

  it('미리보기·인증 콜백에는 조회가 없고, 이전 정상 페이지의 이탈만 처리한다', () => {
    document.cookie = consentCookie('granted', false);
    nav('/shop');
    runIdle();
    time = 1250;
    nav('/en/preview/main');
    runIdle();
    nav('/en/login/oauth/example');
    windowEvent('pagehide');

    expect(events().map(({ type, page }) => [type, page])).toEqual([
      ['PAGE_VIEW', 'PRODUCT_LIST'],
      ['DWELL', 'PRODUCT_LIST'],
    ]);
  });

  it('철회는 예약을 취소하고 즉시 재허용해도 철회 전 시간을 버린다', () => {
    act(() => chooseConsent('granted'));
    nav('/shop');
    const staleIdle = [...idle.values()][0]!;
    act(() => chooseConsent('denied'));
    expect(idle.size).toBe(0);
    act(staleIdle);
    expect(fetchSpy).not.toHaveBeenCalled();

    act(() => chooseConsent('granted'));
    runIdle();
    time = 30_000;
    act(() => {
      chooseConsent('denied');
      chooseConsent('granted');
    });
    runIdle();
    time = 31_999;
    visibility('hidden');
    expect(events().map(({ type, seconds }) => [type, seconds])).toEqual([
      ['PAGE_VIEW', undefined],
      ['PAGE_VIEW', undefined],
      ['DWELL', 1],
    ]);
  });

  it('늦은 탭 간 철회 알림은 쿠키가 이미 재허용이어도 이전 체류를 버린다', () => {
    act(() => chooseConsent('granted'));
    nav('/shop');
    const channel = TestBroadcastChannel.active!;
    runIdle();

    time = 30_000;
    document.cookie = consentCookie('denied', false);
    document.cookie = consentCookie('granted', false);
    channel.receive('denied');
    runIdle();
    time = 31_999;
    visibility('hidden');

    expect(events().map(({ type, landing, seconds }) => [type, landing, seconds])).toEqual([
      ['PAGE_VIEW', true, undefined],
      ['PAGE_VIEW', false, undefined],
      ['DWELL', undefined, 1],
    ]);
  });

  it('탭에는 저장된 선택만 알리고, 수신된 허용은 현재 쿠키와 현지 철회를 확인한다', () => {
    nav('/shop');
    const channel = TestBroadcastChannel.active!;
    const blocked = {
      get cookie(): string {
        throw new Error('cookie disabled');
      },
      set cookie(_value: string) {
        throw new Error('cookie disabled');
      },
    };

    channel.receive('granted');
    expect(idle.size).toBe(0);
    act(() => chooseConsent('granted', blocked));
    expect(channel.postMessage).not.toHaveBeenCalled();

    act(() => chooseConsent('granted'));
    expect(channel.postMessage).toHaveBeenCalledExactlyOnceWith('granted');
    expect(idle.size).toBe(1);

    act(() => chooseConsent('denied', blocked));
    channel.receive('granted');
    runIdle();
    expect(events()).toHaveLength(0);
    expect(channel.postMessage).toHaveBeenCalledTimes(1);

    act(() => chooseConsent('denied'));
    expect(channel.postMessage.mock.calls).toEqual([['granted'], ['denied']]);
    act(() => root.render(null));
    expect(channel.close).toHaveBeenCalledOnce();
  });

  it('렌더에 남은 허용 상태로는 외부에서 철회한 쿠키를 우회하지 못한다', () => {
    document.cookie = consentCookie('granted', false);
    nav('/shop');
    const makeId = vi.spyOn(crypto, 'randomUUID');
    document.cookie = consentCookie('denied', false);
    runIdle();
    windowEvent('pagehide');

    expect(makeId).not.toHaveBeenCalled();
    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('오프라인 이전 예약을 버리고 복귀 때 현재 미전송 페이지 한 건만 처리한다', () => {
    act(() => chooseConsent('granted'));
    nav('/shop');
    online = false;
    windowEvent('offline');
    nav('/cart');
    runIdle();
    expect(fetchSpy).not.toHaveBeenCalled();

    online = true;
    windowEvent('online');
    windowEvent('online');
    runIdle();
    expect(events().map(({ type, page }) => [type, page])).toEqual([['PAGE_VIEW', 'CART']]);
    time = 30_000;
    online = false;
    windowEvent('offline');
    online = true;
    windowEvent('online');
    windowEvent('pagehide');
    runIdle();
    expect(events()).toHaveLength(1);
  });

  it('1초 미만은 건너뛰고 체류 상한을 1800초로 제한한다', () => {
    act(() => chooseConsent('granted'));
    nav('/');
    runIdle();
    time = 999;
    nav('/shop');
    runIdle();
    time = 2_000_000;
    windowEvent('pagehide');

    expect(events().map(({ type, seconds }) => [type, seconds])).toEqual([
      ['PAGE_VIEW', undefined],
      ['PAGE_VIEW', undefined],
      ['DWELL', 1800],
    ]);
  });

  it('저장소를 쓸 수 없으면 첫 유입을 추정하지 않고 실패한 전송도 반복하지 않는다', async () => {
    vi.spyOn(window, 'sessionStorage', 'get').mockImplementation(() => {
      throw new Error('storage disabled');
    });
    fetchSpy.mockRejectedValue(new Error('network unavailable'));
    act(() => chooseConsent('granted'));
    nav('/shop');
    await act(async () => runIdle());
    windowEvent('online');
    windowEvent('pageshow');
    runIdle();

    expect(events()).toEqual([
      {
        type: 'PAGE_VIEW',
        page: 'PRODUCT_LIST',
        landing: false,
        eventId: expect.any(String),
        consent: true,
      },
    ]);
    expect(beaconSpy).not.toHaveBeenCalled();
  });
});
