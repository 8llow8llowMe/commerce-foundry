// @vitest-environment jsdom
// 컴포넌트 연결부(#227) — 동의 상태 · idle 예약 · beacon · 포커스가 실제 렌더에서 맞물리는지 본다.
// requestIdleCallback · sendBeacon 은 가짜로 두고, document.cookie 는 jsdom 의 실제 쿠키 저장소를 쓴다.
import { createAnalyticsEventHandler } from '@cf/api-client/server';
import { act, StrictMode, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  chooseConsent,
  consentCookie,
  CONSENT_COOKIE,
  resetConsentStateForTest,
} from '@/lib/analytics/consent';
import { ANALYTICS_EVENTS_URL } from '@/lib/analytics/product-view';
import { AnalyticsConsent } from './AnalyticsConsent';
import { AnalyticsSettingsButton } from './AnalyticsSettingsButton';
import { ProductViewTracker } from './ProductViewTracker';

const segment = vi.hoisted(() => vi.fn<() => string | null>());
vi.mock('next/navigation', () => ({ useSelectedLayoutSegment: segment }));
// next/link 는 앱 라우터 없이 그릴 수 없다 — 링크 모양만 본다
vi.mock('@/components/i18n/Link', () => ({
  Link: ({ href, children, ...rest }: { href: string; children: ReactNode }) => (
    <a href={href} {...rest}>
      {children}
    </a>
  ),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 예약된 idle 콜백. 취소하면 빠진다 */
const idle = new Map<number, () => void>();
let nextHandle = 1;
const sendBeacon = vi.fn<(url: string, data: Blob) => boolean>();
const fallbackFetch = vi.fn<typeof fetch>();

let container: HTMLDivElement;
let root: Root;

const render = (node: ReactNode) => act(() => root.render(node));
const runIdle = () =>
  act(() => {
    const pending = [...idle.values()];
    idle.clear();
    for (const run of pending) run();
  });
const setCookie = (value: 'granted' | 'denied' | null) => {
  document.cookie =
    value === null ? `${CONSENT_COOKIE}=; Max-Age=0; Path=/` : consentCookie(value, false);
};
const sentBodies = () =>
  Promise.all(sendBeacon.mock.calls.map(async ([, blob]) => JSON.parse(await blob.text())));

beforeEach(() => {
  segment.mockReturnValue(null);
  setCookie(null);
  resetConsentStateForTest();
  idle.clear();
  sendBeacon.mockReset().mockReturnValue(true);
  fallbackFetch.mockReset().mockResolvedValue(new Response(null, { status: 204 }));
  vi.stubGlobal('fetch', fallbackFetch);
  Object.assign(globalThis, {
    requestIdleCallback: (run: () => void) => {
      const handle = nextHandle++;
      idle.set(handle, run);
      return handle;
    },
    cancelIdleCallback: (handle: number) => idle.delete(handle),
  });
  Object.defineProperty(navigator, 'sendBeacon', { value: sendBeacon, configurable: true });
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.unstubAllGlobals();
});

describe('ProductViewTracker', () => {
  it('고르지 않았으면 예약도 전송도 하지 않는다', async () => {
    await render(<ProductViewTracker productId="42" />);
    expect(idle.size).toBe(0);
    await runIdle();

    expect(sendBeacon).not.toHaveBeenCalled();
    expect(fallbackFetch).not.toHaveBeenCalled();
    expect(document.cookie).not.toContain(CONSENT_COOKIE);
  });

  it('화면에서 동의하면 그 조회를 한 번만 보내고, 다시 렌더돼도 다시 보내지 않는다', async () => {
    await render(<ProductViewTracker productId="42" />);
    await act(() => chooseConsent('granted'));
    // 한가해지기 전에는 보내지 않는다
    expect(sendBeacon).not.toHaveBeenCalled();
    await runIdle();
    await render(<ProductViewTracker productId="42" />);
    await runIdle();

    expect(sendBeacon).toHaveBeenCalledTimes(1);
    expect(sendBeacon.mock.calls[0]![0]).toBe(ANALYTICS_EVENTS_URL);
    expect(await sentBodies()).toEqual([
      { type: 'PRODUCT_VIEW', eventId: expect.any(String), productId: '42', consent: true },
    ]);
  });

  it('동의 후 생성한 상품 조회 beacon을 같은 출처 BFF가 그대로 중계한다', async () => {
    const gatewayUrl = 'https://gateway.example.test';
    const gateway = vi.fn<typeof fetch>().mockResolvedValue(new Response(null, { status: 204 }));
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
    await render(<ProductViewTracker productId="912345678901234567" />);
    await runIdle();
    expect(sendBeacon).not.toHaveBeenCalled();

    await act(() => chooseConsent('granted'));
    await runIdle();
    const [path, blob] = sendBeacon.mock.calls[0]!;
    const body = await blob.text();
    const response = await handler(
      new Request(new URL(path, 'https://store.example.test'), {
        method: 'POST',
        body,
        headers: { 'Content-Type': blob.type, 'Sec-Fetch-Site': 'same-origin' },
      }),
    );

    expect(response.status).toBe(204);
    expect(gateway).toHaveBeenCalledExactlyOnceWith(
      gatewayUrl + ANALYTICS_EVENTS_URL,
      expect.objectContaining({ method: 'POST' }),
    );
    expect(new TextDecoder().decode(gateway.mock.calls[0]![1]!.body as ArrayBuffer)).toBe(body);
    expect(JSON.parse(body)).toEqual({
      type: 'PRODUCT_VIEW',
      eventId: expect.any(String),
      productId: '912345678901234567',
      consent: true,
    });
  });

  it('StrictMode 의 effect 이중 실행에도 한 번만 보낸다', async () => {
    setCookie('granted');

    await render(
      <StrictMode>
        <ProductViewTracker productId="42" />
      </StrictMode>,
    );
    await runIdle();

    expect(sendBeacon).toHaveBeenCalledTimes(1);
  });

  it('다른 상품으로 가면 새 UUID 로 보낸다', async () => {
    setCookie('granted');

    await render(<ProductViewTracker productId="42" />);
    await runIdle();
    await render(<ProductViewTracker productId="43" />);
    await runIdle();

    const [first, second] = await sentBodies();
    expect(first.productId).toBe('42');
    expect(second.productId).toBe('43');
    expect(first.eventId).not.toBe(second.eventId);
  });

  it('예약한 뒤 철회하면 예약을 취소하고 보내지 않는다', async () => {
    setCookie('granted');
    await render(<ProductViewTracker productId="42" />);
    expect(idle.size).toBe(1);

    await act(() => chooseConsent('denied'));
    expect(idle.size).toBe(0);
    await runIdle();

    expect(sendBeacon).not.toHaveBeenCalled();
  });

  it('철회 쿠키를 쓰지 못해도 포커스 복귀나 다른 상품 조회로 전송을 재개하지 않는다', async () => {
    setCookie('granted');
    await render(<ProductViewTracker productId="42" />);
    expect(idle.size).toBe(1);
    const setter = vi.spyOn(Document.prototype, 'cookie', 'set').mockImplementation(() => {});
    try {
      await act(() => {
        expect(chooseConsent('denied')).toBe(false);
        window.dispatchEvent(new Event('focus'));
        document.dispatchEvent(new Event('visibilitychange'));
      });
      expect(document.cookie).toContain(`${CONSENT_COOKIE}=granted-v2`);
      await runIdle();
      await render(<ProductViewTracker productId="43" />);
      await runIdle();
      expect(sendBeacon).not.toHaveBeenCalled();
      expect(fallbackFetch).not.toHaveBeenCalled();
    } finally {
      setter.mockRestore();
    }
    await act(() => {
      expect(chooseConsent('granted')).toBe(true);
    });
    await runIdle();
    expect(await sentBodies()).toEqual([
      { type: 'PRODUCT_VIEW', eventId: expect.any(String), productId: '43', consent: true },
    ]);
  });

  it('상품 id 가 양의 정수 문자열이 아니면 보내지 않는다', async () => {
    setCookie('granted');

    await render(<ProductViewTracker productId="abc" />);
    await runIdle();

    expect(idle.size).toBe(0);
    expect(sendBeacon).not.toHaveBeenCalled();
  });
});

describe('AnalyticsConsent', () => {
  const page = (offerAttribution = false) => (
    <>
      <AnalyticsConsent offerAttribution={offerAttribution} />
      <ul>
        <AnalyticsSettingsButton label="방문 분석 설정" />
      </ul>
    </>
  );
  const region = () => container.querySelector<HTMLElement>('[role="region"]');
  const settings = () => container.querySelector<HTMLButtonElement>('#analytics-settings');
  const buttonNamed = (name: string) =>
    [...container.querySelectorAll('button')].find((button) => button.textContent === name)!;

  it('고르기 전에는 배너를 보이고, 설정 버튼은 펼친 상태다', async () => {
    await render(page());

    expect(region()).not.toBeNull();
    expect(settings()?.getAttribute('aria-expanded')).toBe('true');
    expect(settings()?.getAttribute('aria-controls')).toBe(region()?.id);
  });

  it('미리보기(/preview)에서는 배너도 설정 버튼도 숨긴다', async () => {
    segment.mockReturnValue('preview');

    await render(page());

    expect(region()).toBeNull();
    expect(settings()).toBeNull();
  });

  it('이미 골랐으면 배너를 숨긴다', async () => {
    setCookie('denied');

    await render(page());

    expect(region()).toBeNull();
    expect(settings()?.getAttribute('aria-expanded')).toBe('false');
  });

  it('설정으로 다시 열면 배너로 포커스를 옮긴다', async () => {
    setCookie('granted');
    await render(page());

    await act(() => settings()!.click());

    expect(region()).not.toBeNull();
    expect(document.activeElement).toBe(region());
    expect(region()?.textContent).toContain('지금 설정: 허용');
  });

  it('배너에서 고르면 사라지고 포커스는 푸터 설정 버튼으로 간다', async () => {
    await render(page());
    buttonNamed('허용').focus();

    await act(() => buttonNamed('허용').click());

    expect(region()).toBeNull();
    expect(document.activeElement).toBe(settings());
    expect(document.cookie).toContain(`${CONSENT_COOKIE}=granted-v2`);
  });

  it('유입은 별도 칸을 선택한 뒤 허용해야 저장하고 설정에서 철회할 수 있다', async () => {
    await render(page(true));
    const checkbox = () => region()!.querySelector<HTMLInputElement>('input[type="checkbox"]')!;
    expect(checkbox().checked).toBe(false);
    await act(() => buttonNamed('허용').click());
    expect(document.cookie).toContain(`${CONSENT_COOKIE}=granted-v2`);

    await act(() => settings()!.click());
    await act(() => checkbox().click());
    await act(() => buttonNamed('허용').click());
    expect(document.cookie).toContain(`${CONSENT_COOKIE}=granted-v3`);

    await act(() => settings()!.click());
    expect(checkbox().checked).toBe(false);
    await act(() => buttonNamed('허용').click());
    expect(document.cookie).toContain(`${CONSENT_COOKIE}=granted-v2`);
  });

  it('다른 탭이 유입을 철회해도 열린 설정의 기본 허용으로 유입이 복원되지 않는다', async () => {
    document.cookie = consentCookie('granted', false, true);
    await render(page(true));
    await act(() => settings()!.click());
    const checkbox = region()!.querySelector<HTMLInputElement>('input[type="checkbox"]')!;
    expect(checkbox.checked).toBe(false);
    await act(() => {
      document.cookie = consentCookie('granted', false);
      window.dispatchEvent(new Event('focus'));
    });
    await act(() => buttonNamed('허용').click());
    expect(document.cookie).toContain(`${CONSENT_COOKIE}=granted-v2`);
  });

  it('허용을 저장하지 못하면 배너를 닫지 않고 알리며 포커스를 지킨다', async () => {
    Object.defineProperty(document, 'cookie', {
      configurable: true,
      get: () => '',
      set: () => {
        throw new Error('SecurityError');
      },
    });
    try {
      await render(page());
      buttonNamed('허용').focus();

      await act(() => buttonNamed('허용').click());

      expect(region()).not.toBeNull();
      expect(container.querySelector('[role="alert"]')).not.toBeNull();
      expect(document.activeElement).toBe(buttonNamed('허용'));
    } finally {
      // 인스턴스 속성을 지워 Document.prototype 의 실제 쿠키로 되돌린다
      delete (document as { cookie?: string }).cookie;
    }
  });
});
