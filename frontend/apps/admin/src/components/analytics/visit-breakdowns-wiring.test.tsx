// @vitest-environment jsdom
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_TITLE, LOAD_FAILED } from '@/lib/api-errors';
import { PERIOD_REJECTED_TEXT, type Period } from '@/lib/analytics/period';
import { VisitAnalytics } from './VisitAnalytics';

const replace = vi.hoisted(() => vi.fn());
vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn(), replace }) }));
vi.mock('next/link', () => ({
  default: ({ href, children, ...rest }: { href: string; children: ReactNode }) => (
    <a href={href} {...rest}>
      {children}
    </a>
  ),
}));
vi.mock('@/lib/analytics/load', () => ({
  loadTopProducts: async () => ({ kind: 'ok', rows: [{ productId: '42', views: 4 }] }),
  loadDailyViews: async () => ({ kind: 'ok', rows: [] }),
}));
vi.mock('@/lib/analytics/product-names', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/analytics/product-names')>()),
  loadProductNames: async () => undefined,
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const A: Period = { from: '2026-11-01', to: '2026-11-29' };
const B: Period = { from: '2026-11-23', to: '2026-11-29' };
const emptySummary = { pageViews: 0, visits: 0, averageDwellSeconds: null, pages: [] };
const SUMMARY = '방문 요약과 체류 시간';
const BASE = '/api/v1/admin/analytics';
const emptyByEndpoint: Record<string, unknown> = { summary: emptySummary, referrers: [], utm: [] };

let container: HTMLDivElement;
let root: Root;
const fetchMock = vi.fn<typeof fetch>();
const render = (period = A) =>
  act(async () => root.render(<VisitAnalytics period={period} today={A.to} adjusted={false} />));
const text = () => container.textContent ?? '';
const table = (label: string) =>
  [...container.querySelectorAll('table')].find(
    (elem) => elem.querySelector('caption')?.textContent === label,
  )!;
const respond = (body: unknown, status = 200, code: string | null = null) =>
  Response.json(
    {
      dataHeader: {
        success: status === 200,
        resultCode: code,
        resultMessage: 'raw-failure@example.test',
        fieldErrors: null,
      },
      dataBody: body,
    },
    { status },
  );
const endpointOf = (path: RequestInfo | URL) =>
  String(path)
    .split('?')[0]!
    .slice(BASE.length + 1);

function deferredResponse() {
  let resolve!: (value: Response) => void;
  const promise = new Promise<Response>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

beforeEach(() => {
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
  replace.mockReset();
  fetchMock
    .mockReset()
    .mockImplementation(async (url) => respond(emptyByEndpoint[endpointOf(url)]));
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.unstubAllGlobals();
});

describe('방문 분석 요약과 유입 연결', () => {
  it('같은 기간의 GET 세 경로로 실제 봉투를 읽고 허용된 종류와 안전한 집계만 표시한다', async () => {
    const values: Record<string, unknown> = {
      summary: {
        pageViews: 1200,
        visits: 87,
        averageDwellSeconds: 37,
        pages: [
          {
            page: { code: 'PRODUCT_DETAIL', name: 'raw-page@example.test' },
            views: 650,
            visits: 61,
            averageDwellSeconds: null,
          },
          {
            page: { code: 'HOME', name: 'fake-category' },
            views: 30,
            visits: 26,
            averageDwellSeconds: 0,
          },
        ],
      },
      referrers: [
        { host: 'search.example', visits: 20 },
        { host: null, visits: 10 },
        { host: '*', visits: 6 },
        { host: 'a@example.test', visits: 5 },
        { host: '192.0.2.1', visits: 4 },
        { host: 'https://example.test/account', visits: 3 },
        { host: 'abc\n.example', visits: 2 },
      ],
      utm: [
        { source: 'newsletter', medium: null, campaign: 'winter-sale', visits: 8 },
        { source: '*', medium: '*', campaign: '*', visits: 3 },
        { source: '010-0000-0000', medium: 'a@example.test', campaign: 'x<script>', visits: 2 },
        { source: '192.0.2.1', medium: null, campaign: null, visits: 1 },
      ],
    };
    fetchMock.mockImplementation(async (url) => respond(values[endpointOf(url)]));
    await render();

    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual(
      ['summary', 'referrers', 'utm'].map(
        (endpoint) => `${BASE}/${endpoint}?from=${A.from}&to=${A.to}`,
      ),
    );
    for (const [, init] of fetchMock.mock.calls) {
      expect(init).toMatchObject({ method: 'GET', cache: 'no-store', credentials: 'same-origin' });
      expect(init?.body).toBeUndefined();
    }
    expect(text()).toContain('상품 조회수 순위');
    expect(text()).toContain('일별 조회수');
    expect(text()).toContain('1,200');
    expect(text()).toContain('37초');
    expect(table('페이지별 방문 분석').textContent).toMatch(/상품 상세65061—.*메인30260초/);
    expect(table('유입 경로 집계').textContent).toMatch(
      /search\.example20직접 유입10기타6가려진 값5가려진 값4가려진 값3가려진 값2/,
    );
    expect(table('UTM 유입 집계').textContent).toMatch(
      /newsletter—winter-sale8기타기타기타3가려진 값가려진 값가려진 값2/,
    );
    expect(table('유입 경로 집계').querySelector('a')).toBeNull();
    expect(table('UTM 유입 집계').querySelector('a')).toBeNull();
    expect(text()).not.toMatch(
      /@example\.test|192\.0\.2\.1|010-0000-0000|\/account|fake-category|x<script>/,
    );
  });

  it('국문 표시와 영문 호스트·UTM을 현재 기간의 안전한 표 값에서만 검색한다', async () => {
    const data: Record<string, unknown> = {
      summary: { ...emptySummary, pageViews: 3, averageDwellSeconds: 0 },
      referrers: [
        { host: 'search.example', visits: 3 },
        { host: null, visits: 2 },
        { host: 'hidden@example.test', visits: 1 },
      ],
      utm: [
        { source: 'newsletter', medium: 'email', campaign: 'winter-sale', visits: 2 },
        { source: 'paid', medium: 'social', campaign: 'summer-sale', visits: 1 },
      ],
    };
    fetchMock.mockImplementation(async (url) => respond(data[endpointOf(url)]));
    await render();
    const search = (label: string) =>
      [...container.querySelectorAll('label')].find((node) => node.textContent === label)!
        .control as HTMLInputElement;
    const enter = (input: HTMLInputElement, value: string) =>
      act(async () => {
        Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(
          input,
          value,
        );
        input.dispatchEvent(new Event('input', { bubbles: true }));
      });
    const referrers = search('유입 경로 검색');
    const utm = search('UTM 유입 검색');
    expect(referrers.type).toBe('search');
    expect(
      document.getElementById(referrers.getAttribute('aria-describedby')!)?.textContent,
    ).toContain('최대 20개');
    referrers.focus();
    await enter(referrers, ' SEARCH.EXAMPLE ');
    expect(document.activeElement).toBe(referrers);
    expect(table('유입 경로 집계').querySelector('tbody')?.textContent).toBe('search.example3');
    await enter(referrers, '직접 유입');
    expect(table('유입 경로 집계').querySelector('tbody')?.textContent).toBe('직접 유입2');
    await enter(utm, 'WINTER');
    expect(table('UTM 유입 집계').querySelector('tbody')?.textContent).toBe(
      'newsletteremailwinter-sale2',
    );
    expect(text()).toContain('1개 항목이 일치합니다.');

    await enter(referrers, 'hidden');
    expect(
      [...container.querySelectorAll('[role="status"]')].some(
        (node) => node.textContent === '검색어와 일치하는 항목이 없습니다.',
      ),
    ).toBe(true);
    expect(table('유입 경로 집계')).toBeUndefined();
    expect(text()).not.toContain('이 기간에 집계된 유입 경로가 없습니다.');
    expect(text()).not.toContain('hidden@example.test');
    expect(text()).toContain('0초');
    expect(text()).toContain('상품 조회수 순위');
    expect(fetchMock).toHaveBeenCalledTimes(3);

    await enter(referrers, '');
    expect(table('유입 경로 집계').querySelectorAll('tbody tr')).toHaveLength(3);
    await render(B);
    expect(search('유입 경로 검색').value).toBe('');
    expect(search('UTM 유입 검색').value).toBe('');
    expect(table('UTM 유입 집계').querySelectorAll('tbody tr')).toHaveLength(2);
    expect(fetchMock.mock.calls.slice(3).map(([url]) => url)).toEqual(
      ['summary', 'referrers', 'utm'].map(
        (endpoint) => `${BASE}/${endpoint}?from=${B.from}&to=${B.to}`,
      ),
    );
  });

  it('요약 기간 오류와 경로 실패를 독립 처리하고 UTM 빈 상태와 상품 보기를 유지한다', async () => {
    const retry = vi.fn().mockResolvedValue(respond([{ host: 'search.example', visits: 12 }]));
    const referrers = vi
      .fn()
      .mockRejectedValueOnce(new TypeError('raw-error@example.test'))
      .mockImplementation(retry);
    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      if (endpoint === 'summary') return respond(null, 400, 'VISIT_ANALYTICS_101');
      if (endpoint === 'referrers') return referrers();
      return respond([]);
    });
    await render();
    expect(text()).toContain(PERIOD_REJECTED_TEXT);
    expect(text()).toContain(LOAD_FAILED);
    expect(text()).toContain('이 기간에 집계된 UTM 유입이 없습니다.');
    expect(text()).toContain('상품 조회수 순위');
    expect(text()).not.toContain('raw-failure@example.test');
    expect(text()).not.toContain('raw-error@example.test');
    expect(container.querySelector('input[type="search"]')).toBeNull();

    await act(async () =>
      container
        .querySelector<HTMLButtonElement>('button[aria-label="유입 경로 다시 불러오기"]')
        ?.click(),
    );
    expect(fetchMock.mock.calls.slice(3).map(([url]) => endpointOf(url))).toEqual(['referrers']);
    expect(table('유입 경로 집계').textContent).toContain('search.example12');
    expect(text()).not.toContain(LOAD_FAILED);
  });

  it('429 응답은 Retry-After 동안 해당 절의 재조회를 막고 자동으로 다시 요청하지 않는다', async () => {
    vi.useFakeTimers();
    try {
      const limited = respond(null, 429, 'GATEWAY_006');
      limited.headers.set('Retry-After', '5');
      const referrers = vi
        .fn()
        .mockResolvedValueOnce(limited)
        .mockImplementation(async () => respond([{ host: 'search.example', visits: 3 }]));
      fetchMock.mockImplementation(async (url) => {
        const endpoint = endpointOf(url);
        return endpoint === 'referrers' ? referrers() : respond(emptyByEndpoint[endpoint]);
      });
      await render();
      const retry = container.querySelector<HTMLButtonElement>(
        'button[aria-label="유입 경로 다시 불러오기"]',
      )!;
      expect(text()).toContain('조회 요청이 제한되었습니다.');
      expect(retry.disabled).toBe(true);
      expect(text()).toContain('상품 조회수 순위');
      await act(async () => vi.advanceTimersByTimeAsync(4_999));
      expect(retry.disabled).toBe(true);
      await act(async () => vi.advanceTimersByTimeAsync(1));
      expect(retry.disabled).toBe(false);
      expect(referrers).toHaveBeenCalledTimes(1);
      await act(async () => retry.click());
      expect(referrers).toHaveBeenCalledTimes(2);
      expect(table('유입 경로 집계').textContent).toContain('search.example3');
      expect(text()).not.toContain('raw-failure@example.test');
    } finally {
      vi.useRealTimers();
    }
  });

  it('잘못된 요약을 빈 데이터로 바꾸지 않고 유입 경로와 UTM은 각각 빈 상태를 표시한다', async () => {
    fetchMock.mockImplementation(async (url) =>
      respond(
        endpointOf(url) === 'summary'
          ? {
              ...emptySummary,
              pages: [
                { page: { code: 'UNVERIFIED' }, views: 1, visits: 0, averageDwellSeconds: null },
              ],
            }
          : [],
      ),
    );
    await render();
    expect(text()).toContain(LOAD_FAILED);
    expect(text()).toContain('이 기간에 집계된 유입 경로가 없습니다.');
    expect(text()).toContain('이 기간에 집계된 UTM 유입이 없습니다.');
    expect(text()).not.toContain('UNVERIFIED');
    expect(
      container.querySelector('button[aria-label="방문 요약과 체류 시간 다시 불러오기"]'),
    ).not.toBeNull();
  });

  it.each([401, 403])(
    '%i 조회 응답은 기존 권한 안내로 전환하고 다른 집계 값을 숨긴다',
    async (status) => {
      const late = deferredResponse();
      fetchMock.mockImplementation(async (url) => {
        const endpoint = endpointOf(url);
        if (endpoint === 'utm') return late.promise;
        if (endpoint === 'referrers') return respond([{ host: 'visible.example', visits: 8 }]);
        return respond(emptySummary);
      });
      await render();
      expect(text()).toContain('visible.example');
      await act(async () => late.resolve(respond(null, status, 'SECURITY_001')));
      expect(text()).toContain(status === 401 ? '로그인이 만료되었습니다.' : FORBIDDEN_TITLE);
      expect(text()).not.toContain('visible.example');
      expect(text()).not.toContain(SUMMARY);
      expect(text()).not.toContain('상품 조회수 순위');
      expect(replace).toHaveBeenCalledTimes(status === 401 ? 1 : 0);
    },
  );

  it('권한 오류가 난 기간으로 돌아오면 새 조회의 권한을 확인한다', async () => {
    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      return endpoint === 'summary'
        ? respond(null, 403, 'SECURITY_005')
        : respond(emptyByEndpoint[endpoint]);
    });
    await render(A);
    expect(text()).toContain(FORBIDDEN_TITLE);
    fetchMock.mockImplementation(async (url) => respond(emptyByEndpoint[endpointOf(url)]));
    await render(B);
    expect(text()).toContain(SUMMARY);
    await render(A);
    expect(text()).toContain(SUMMARY);
    expect(text()).not.toContain(FORBIDDEN_TITLE);
    expect(
      fetchMock.mock.calls
        .map(([url]) => String(url))
        .filter((url) => url.includes(`/summary?from=${A.from}`)),
    ).toHaveLength(2);
  });

  it('기간을 바꾸면 이전 값을 즉시 감추고 늦게 도착하는 이전 기간 응답을 버린다', async () => {
    const previous = deferredResponse();
    const current = deferredResponse();
    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      const old = String(url).includes(`from=${A.from}`);
      if (endpoint === 'summary') return old ? previous.promise : current.promise;
      if (endpoint === 'referrers')
        return respond([{ host: old ? 'prior.example' : 'current.example', visits: 1 }]);
      return respond([]);
    });
    await render(A);
    expect(text()).toContain('prior.example');
    const oldSignal = fetchMock.mock.calls[0]?.[1]?.signal;
    await render(B);
    expect(oldSignal?.aborted).toBe(true);
    expect(text()).not.toContain('prior.example');
    expect(text()).toContain('current.example');
    await act(async () => current.resolve(respond({ ...emptySummary, pageViews: 88 })));
    await act(async () => previous.resolve(respond({ ...emptySummary, pageViews: 999 })));
    expect(text()).toContain('88');
    expect(text()).not.toContain('999');
  });
});
