// @vitest-environment jsdom
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_TITLE, LOAD_FAILED } from '@/lib/api-errors';
import { PERIOD_REJECTED_TEXT, type Period } from '@/lib/analytics/period';
import { driveSteps, tourSelector } from '@/lib/tour/steps';
import { VisitAnalytics } from './VisitAnalytics';
import { VISIT_GUIDE_STEPS, VISIT_GUIDE_TARGETS } from './VisitAnalyticsGuide';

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
const COUNTRY = '국가별 유입';
const COUNTRY_EMPTY = '이 기간에 집계된 국가별 유입이 없습니다.';
const COUNTRY_UNAVAILABLE = '국가별 유입 집계를 사용할 수 없습니다.';
const COUNTRY_BAR_NOTE =
  '막대는 미분류를 포함한 국가별 유입 합계 대비 각 항목의 비중을 나타냅니다.';
const BASE = '/api/v1/admin/analytics';
const endpoints = ['summary', 'referrers', 'utm', 'countries'];
const emptyCountries = { totalVisits: 0, rows: [] };
const emptyByEndpoint: Record<string, unknown> = {
  summary: emptySummary,
  referrers: [],
  utm: [],
  countries: emptyCountries,
};

let container: HTMLDivElement;
let root: Root;
const fetchMock = vi.fn<typeof fetch>();
const render = (period = A) =>
  act(async () => root.render(<VisitAnalytics period={period} today={A.to} adjusted={false} />));
const text = () => container.textContent ?? '';
const countrySection = () =>
  [...container.querySelectorAll('section')].find(
    (element) => element.querySelector('h2')?.textContent === COUNTRY,
  )!;
const countryRetry = () =>
  countrySection().querySelector<HTMLButtonElement>(
    'button[aria-label="국가별 유입 다시 불러오기"]',
  );
const countryTracks = () => [...countrySection().querySelectorAll('td > [aria-hidden="true"]')];
const countryBarWidths = () =>
  countryTracks().map((track) => track.querySelector('span')?.style.width);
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
  it('조회 가이드는 동의·기간·표본 해석을 안내하고 기존 driver 단계 대상을 모두 찾는다', async () => {
    await render();
    const guide = container.querySelector('details')!;
    expect(guide.querySelector('summary')?.textContent).toBe('방문 분석 조회 가이드');
    expect(guide.textContent).toContain('최근 400일');
    expect(guide.textContent).toContain('최대 31일');
    expect(guide.textContent).toContain('동의한 고객의 활동');
    expect(guide.textContent).toContain('별도 선택 동의');
    expect(guide.textContent).toContain('—는 표본이 없다는 뜻');
    expect(guide.textContent).toContain('미분류');

    const exists = (target: string) => container.querySelector(tourSelector(target)) !== null;
    const tour = { id: 'fixture-v1', steps: VISIT_GUIDE_STEPS };
    expect(driveSteps(tour, exists)).toHaveLength(5);
    expect(
      driveSteps(tour, (target) => target !== VISIT_GUIDE_TARGETS.ranking && exists(target)),
    ).toHaveLength(4);
    expect(fetchMock).toHaveBeenCalledTimes(4);
  });

  it('요약이 실패하면 투어를 시작하지 않고, 국가 조회가 불가하면 해당 단계만 생략한다', async () => {
    const exists = (target: string) => container.querySelector(tourSelector(target)) !== null;
    const tour = { id: 'fixture-v1', steps: VISIT_GUIDE_STEPS };
    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      if (endpoint === 'summary') return respond(null, 503);
      if (endpoint === 'countries') return respond(null, 404, 'COMMON_001');
      return respond(emptyByEndpoint[endpoint]);
    });
    await render(A);
    expect(driveSteps(tour, exists)).toBeNull();
    expect(container.querySelector('.driver-popover')).toBeNull();

    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      return endpoint === 'countries'
        ? respond(null, 404, 'COMMON_001')
        : respond(emptyByEndpoint[endpoint]);
    });
    await render(B);
    expect(driveSteps(tour, exists)).toHaveLength(4);
    expect(exists(VISIT_GUIDE_TARGETS.countries)).toBe(false);
  });

  it('같은 기간의 GET 네 경로로 실제 봉투를 읽고 허용된 종류와 안전한 집계만 표시한다', async () => {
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
      countries: {
        totalVisits: 70,
        rows: [
          { countryCode: 'KR', visits: 41 },
          { countryCode: 'US', visits: 17 },
          { countryCode: null, visits: 12 },
        ],
      },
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
      endpoints.map((endpoint) => `${BASE}/${endpoint}?from=${A.from}&to=${A.to}`),
    );
    for (const [, init] of fetchMock.mock.calls) {
      expect(init).toMatchObject({ method: 'GET', cache: 'no-store', credentials: 'same-origin' });
      expect(init?.body).toBeUndefined();
      expect(init?.signal).toBeInstanceOf(AbortSignal);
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
    expect(countrySection().querySelector('dd')?.textContent).toBe('70');
    expect(table('국가별 유입 집계').querySelector('tbody')?.textContent).toBe('KR41US17미분류12');
    expect(countrySection().textContent).toContain(COUNTRY_BAR_NOTE);
    const widths = countryBarWidths();
    expect(widths).toHaveLength(3);
    for (const [index, visits] of [41, 17, 12].entries()) {
      expect(widths[index]).toMatch(/%$/);
      expect(Number.parseFloat(widths[index]!)).toBeCloseTo((visits * 100) / 70);
    }
    for (const track of countryTracks()) {
      expect(track.matches('[tabindex]')).toBe(false);
      expect(track.querySelector('[tabindex], a, button, input')).toBeNull();
    }
    expect(table('유입 경로 집계').querySelector('a')).toBeNull();
    expect(table('UTM 유입 집계').querySelector('a')).toBeNull();
    expect(text()).not.toMatch(
      /@example\.test|192\.0\.2\.1|010-0000-0000|\/account|fake-category|x<script>/,
    );
  });

  it('국문 표시와 영문 호스트·UTM을 현재 기간의 안전한 표 값에서만 검색한다', async () => {
    const data: Record<string, unknown> = {
      summary: { ...emptySummary, pageViews: 3, averageDwellSeconds: 0 },
      countries: emptyCountries,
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
    expect(fetchMock).toHaveBeenCalledTimes(endpoints.length);

    await enter(referrers, '');
    expect(table('유입 경로 집계').querySelectorAll('tbody tr')).toHaveLength(3);
    await render(B);
    expect(search('유입 경로 검색').value).toBe('');
    expect(search('UTM 유입 검색').value).toBe('');
    expect(table('UTM 유입 집계').querySelectorAll('tbody tr')).toHaveLength(2);
    expect(fetchMock.mock.calls.slice(endpoints.length).map(([url]) => url)).toEqual(
      endpoints.map((endpoint) => `${BASE}/${endpoint}?from=${B.from}&to=${B.to}`),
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
      return respond(emptyByEndpoint[endpoint]);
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
    expect(fetchMock.mock.calls.slice(endpoints.length).map(([url]) => endpointOf(url))).toEqual([
      'referrers',
    ]);
    expect(table('유입 경로 집계').textContent).toContain('search.example12');
    expect(text()).not.toContain(LOAD_FAILED);
  });

  it.each([
    ['referrers', '유입 경로', [{ host: 'search.example', visits: 3 }], 'search.example3'],
    ['countries', COUNTRY, { totalVisits: 3, rows: [{ countryCode: 'KR', visits: 3 }] }, 'KR3'],
  ] as const)(
    '%s 429 응답은 Retry-After 동안 해당 절의 재조회를 막고 자동 요청하지 않는다',
    async (limitedEndpoint, title, data, row) => {
      vi.useFakeTimers();
      try {
        const limited = respond(null, 429, 'GATEWAY_006');
        limited.headers.set('Retry-After', '5');
        const load = vi
          .fn()
          .mockResolvedValueOnce(limited)
          .mockImplementation(async () => respond(data));
        fetchMock.mockImplementation(async (url) => {
          const endpoint = endpointOf(url);
          return endpoint === limitedEndpoint ? load() : respond(emptyByEndpoint[endpoint]);
        });
        await render();
        const retry = container.querySelector<HTMLButtonElement>(
          `button[aria-label="${title} 다시 불러오기"]`,
        )!;
        expect(text()).toContain('조회 요청이 제한되었습니다.');
        expect(retry.disabled).toBe(true);
        expect(text()).toContain('상품 조회수 순위');
        await act(async () => vi.advanceTimersByTimeAsync(4_999));
        expect(retry.disabled).toBe(true);
        await act(async () => vi.advanceTimersByTimeAsync(1));
        expect(retry.disabled).toBe(false);
        expect(load).toHaveBeenCalledTimes(1);
        await act(async () => retry.click());
        expect(load).toHaveBeenCalledTimes(2);
        expect(table(`${title} 집계`).querySelector('tbody')?.textContent).toBe(row);
        expect(text()).not.toContain('raw-failure@example.test');
      } finally {
        vi.useRealTimers();
      }
    },
  );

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

  it.each([
    ['utm', 401],
    ['utm', 403],
    ['countries', 401],
    ['countries', 403],
  ] as const)(
    '%s 조회의 %i 응답은 기존 권한 안내로 전환하고 다른 집계 값을 숨긴다',
    async (deniedEndpoint, status) => {
      const late = deferredResponse();
      fetchMock.mockImplementation(async (url) => {
        const endpoint = endpointOf(url);
        if (endpoint === deniedEndpoint) return late.promise;
        if (endpoint === 'referrers') return respond([{ host: 'visible.example', visits: 8 }]);
        return respond(emptyByEndpoint[endpoint]);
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
    expect(text()).not.toContain('방문 분석 조회 가이드');
    expect(
      driveSteps(
        { id: 'fixture-v1', steps: VISIT_GUIDE_STEPS },
        (target) => container.querySelector(tourSelector(target)) !== null,
      ),
    ).toBeNull();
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
    const previousCountries = deferredResponse();
    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      const old = String(url).includes(`from=${A.from}`);
      if (endpoint === 'summary') return old ? previous.promise : current.promise;
      if (endpoint === 'referrers')
        return respond([{ host: old ? 'prior.example' : 'current.example', visits: 1 }]);
      if (endpoint === 'countries')
        return old
          ? previousCountries.promise
          : respond({
              totalVisits: 12,
              rows: [
                { countryCode: 'KR', visits: 9 },
                { countryCode: null, visits: 3 },
              ],
            });
      return respond(emptyByEndpoint[endpoint]);
    });
    await render(A);
    expect(text()).toContain('prior.example');
    const oldSignals = ['summary', 'countries'].map(
      (endpoint) => fetchMock.mock.calls.find(([url]) => endpointOf(url) === endpoint)?.[1]?.signal,
    );
    expect(oldSignals.map((signal) => signal?.aborted)).toEqual([false, false]);
    await render(B);
    expect(oldSignals.map((signal) => signal?.aborted)).toEqual([true, true]);
    expect(text()).not.toContain('prior.example');
    expect(text()).toContain('current.example');
    expect(table('국가별 유입 집계').querySelector('tbody')?.textContent).toBe('KR9미분류3');
    expect(countryBarWidths()).toEqual(['75%', '25%']);
    await act(async () => current.resolve(respond({ ...emptySummary, pageViews: 88 })));
    await act(async () => {
      previous.resolve(respond({ ...emptySummary, pageViews: 999 }));
      previousCountries.resolve(
        respond({ totalVisits: 9, rows: [{ countryCode: 'JP', visits: 9 }] }),
      );
    });
    expect(text()).toContain('88');
    expect(text()).not.toContain('999');
    expect(table('국가별 유입 집계').querySelector('tbody')?.textContent).toBe('KR9미분류3');
    expect(countryBarWidths()).toEqual(['75%', '25%']);
  });
});

describe('국가별 유입 연결', () => {
  const countryCodes = 'AR AU BR CA CH CN DE ES FR GB HK ID IN IT JP KR MX NL NZ SG US'.split(' ');

  it.each([
    { name: '미분류 행만 있는 결과', codes: [null], labels: ['미분류'] },
    { name: '국가 코드가 20개를 넘는 결과', codes: countryCodes, labels: countryCodes },
  ])('$name의 전체 행, 합계와 비중 막대를 표시한다', async ({ codes, labels }) => {
    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      return respond(
        endpoint === 'countries'
          ? {
              totalVisits: codes.length,
              rows: codes.map((countryCode) => ({ countryCode, visits: 1 })),
            }
          : emptyByEndpoint[endpoint],
      );
    });
    await render();

    expect(countrySection().querySelector('dd')?.textContent).toBe(String(codes.length));
    expect(
      [...table('국가별 유입 집계').querySelectorAll('tbody th')].map((cell) => cell.textContent),
    ).toEqual(labels);
    expect(countryBarWidths()).toHaveLength(labels.length);
    for (const width of countryBarWidths()) {
      expect(Number.parseFloat(width!)).toBeCloseTo(100 / labels.length);
    }
  });

  it('지도는 ISO 경계를 비중 구간에 연결하고 미분류와 경계 누락을 따로 표시한다', async () => {
    const countries = {
      totalVisits: 100,
      rows: [
        { countryCode: 'KR', visits: 25 },
        { countryCode: 'AU', visits: 10 },
        { countryCode: 'TW', visits: 9 },
        { countryCode: 'VA', visits: 6 },
        { countryCode: 'FR', visits: 5 },
        { countryCode: null, visits: 45 },
      ],
    };
    fetchMock.mockImplementation(async (url) =>
      respond(endpointOf(url) === 'countries' ? countries : emptyByEndpoint[endpointOf(url)]),
    );

    await render();
    const map = countrySection().querySelector('figure')!;
    const svg = map.querySelector('svg')!;
    expect(svg.getAttribute('aria-hidden')).toBe('true');
    const path = (code: string) => svg.querySelector(`[data-country-code="${code}"]`);
    expect(path('KR')?.getAttribute('data-band')).toBe('high');
    expect(path('AU')?.getAttribute('data-band')).toBe('middle');
    expect(path('TW')?.getAttribute('data-band')).toBe('low');
    expect(path('FR')?.getAttribute('data-band')).toBe('low');
    expect(path('US')?.getAttribute('data-band')).toBe('none');
    expect(path('VA')).toBeNull();
    expect(map.textContent).toContain('미분류 45건은 국가 경계에 표시할 수 없습니다.');
    expect(map.textContent).toContain('지도에 경계가 없는 국가 코드 VA · 6건');
    expect(table('국가별 유입 집계').querySelector('tbody')?.textContent).toBe(
      'KR25AU10TW9VA6FR5미분류45',
    );
    expect(countryBarWidths()).toHaveLength(6);
    expect(countrySection().querySelector('dd')?.textContent).toBe('100');
  });

  it('지도에 해당하는 경계가 없는 성공 응답도 표와 범주별 안내를 유지한다', async () => {
    fetchMock.mockImplementation(async (url) =>
      respond(
        endpointOf(url) === 'countries'
          ? {
              totalVisits: 9,
              rows: [
                { countryCode: 'VA', visits: 7 },
                { countryCode: null, visits: 2 },
              ],
            }
          : emptyByEndpoint[endpointOf(url)],
      ),
    );

    await render();
    const map = countrySection().querySelector('figure')!;
    expect(map.querySelector('svg')).toBeNull();
    expect(map.textContent).toContain('이 기간에 지도에 표시할 수 있는 국가 경계가 없습니다.');
    expect(map.textContent).toContain('미분류 2건은 국가 경계에 표시할 수 없습니다.');
    expect(map.textContent).toContain('지도에 경계가 없는 국가 코드 VA · 7건');
    expect(table('국가별 유입 집계').querySelector('tbody')?.textContent).toBe('VA7미분류2');
  });

  it('로딩, 기본 미제공, 실제 빈 집계를 구분하며 기존 유입 수를 유지한다', async () => {
    const countryResponse = deferredResponse();
    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      if (endpoint === 'countries')
        return String(url).includes(`from=${A.from}`)
          ? countryResponse.promise
          : respond(emptyCountries);
      if (endpoint === 'summary') return respond({ ...emptySummary, visits: 87 });
      if (endpoint === 'referrers' && String(url).includes(`from=${A.from}`))
        return respond([{ host: 'search.example.kr', visits: 87 }]);
      return respond(emptyByEndpoint[endpoint]);
    });
    await render();

    expect(countrySection().querySelector('[role="status"]')?.textContent).toBe('불러오는 중…');
    expect(countrySection().querySelector('table, dd')).toBeNull();
    expect(countrySection().textContent).not.toContain(COUNTRY_BAR_NOTE);
    await act(async () => countryResponse.resolve(respond(null, 404, 'COMMON_001')));
    expect(countrySection().querySelector('[role="status"]')?.textContent).toBe(
      COUNTRY_UNAVAILABLE,
    );
    expect(countrySection().querySelector('table, dd')).toBeNull();
    expect(countrySection().textContent).not.toContain(COUNTRY_BAR_NOTE);
    expect(countryRetry()).toBeNull();
    expect(text()).toContain('유입 수87');
    expect(table('유입 경로 집계').textContent).toContain('search.example.kr87');

    await render(B);
    expect(countrySection().querySelector('[role="status"]')?.textContent).toBe(COUNTRY_EMPTY);
    expect(countrySection().querySelector('table, dd')).toBeNull();
    expect(countrySection().textContent).not.toContain(COUNTRY_BAR_NOTE);
    expect(countryRetry()).toBeNull();
    expect(text()).toContain('유입 수87');
  });

  it.each([
    ['누락된 전체 건수', { rows: [] }],
    ['전체 건수의 범위 초과', { totalVisits: Number.MAX_SAFE_INTEGER + 1, rows: [] }],
    ['음수 전체 건수', { totalVisits: -1, rows: [] }],
    ['누락된 행 목록', { totalVisits: 0 }],
    ['누락된 국가 코드', { totalVisits: 1, rows: [{ visits: 1 }] }],
    ['소문자 국가 코드', { totalVisits: 1, rows: [{ countryCode: 'kr', visits: 1 }] }],
    ['개행이 있는 국가 코드', { totalVisits: 1, rows: [{ countryCode: 'KR\n', visits: 1 }] }],
    ['0건 행', { totalVisits: 0, rows: [{ countryCode: 'KR', visits: 0 }] }],
    ['소수 건수', { totalVisits: 1, rows: [{ countryCode: 'KR', visits: 0.5 }] }],
    [
      '행의 범위 초과',
      { totalVisits: 1, rows: [{ countryCode: 'KR', visits: Number.MAX_SAFE_INTEGER + 1 }] },
    ],
    [
      '중복 코드',
      {
        totalVisits: 2,
        rows: [
          { countryCode: 'KR', visits: 1 },
          { countryCode: 'KR', visits: 1 },
        ],
      },
    ],
    [
      '중복 미분류',
      {
        totalVisits: 2,
        rows: [
          { countryCode: null, visits: 1 },
          { countryCode: null, visits: 1 },
        ],
      },
    ],
    ['행의 합보다 큰 전체 건수', { totalVisits: 2, rows: [{ countryCode: 'KR', visits: 1 }] }],
    ['행의 합보다 작은 전체 건수', { totalVisits: 1, rows: [{ countryCode: 'KR', visits: 2 }] }],
  ])('%s 응답은 해당 절에서 재시도를 표시한다', async (_label, body) => {
    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      return respond(endpoint === 'countries' ? body : emptyByEndpoint[endpoint]);
    });
    await render();

    expect(countrySection().querySelector('[role="alert"]')?.textContent).toContain(LOAD_FAILED);
    expect(countryRetry()?.disabled).toBe(false);
    expect(countrySection().querySelector('table, dd')).toBeNull();
    expect(countrySection().textContent).not.toContain(COUNTRY_BAR_NOTE);
    expect(text()).toContain('이 기간에 집계된 페이지 조회가 없습니다.');
  });

  it.each([
    [404, null],
    [404, 'GATEWAY_001'],
    [404, 'VISIT_ANALYTICS_101'],
    [503, 'COMMON_001'],
    [503, 'VISIT_ANALYTICS_004'],
  ])('%i %s 응답은 기본 미제공과 구분해서 재시도를 표시한다', async (status, code) => {
    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      return endpoint === 'countries'
        ? respond(null, status, code)
        : respond(emptyByEndpoint[endpoint]);
    });
    await render();
    expect(countrySection().querySelector('[role="alert"]')?.textContent).toContain(LOAD_FAILED);
    expect(countryRetry()?.disabled).toBe(false);
    expect(countrySection().textContent).not.toContain(COUNTRY_UNAVAILABLE);
  });

  it('국가 조회의 503 이후 재시도가 성공하면 비중 막대를 표시한다', async () => {
    const recovery = deferredResponse();
    const load = vi
      .fn()
      .mockResolvedValueOnce(respond(null, 503, 'VISIT_ANALYTICS_004'))
      .mockReturnValueOnce(recovery.promise);
    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      return endpoint === 'countries' ? load() : respond(emptyByEndpoint[endpoint]);
    });

    await render();
    expect(countrySection().querySelector('[role="alert"]')?.textContent).toContain(LOAD_FAILED);
    expect(countryBarWidths()).toEqual([]);
    expect(countrySection().textContent).not.toContain(COUNTRY_BAR_NOTE);

    await act(async () => countryRetry()?.click());
    expect(countrySection().querySelector('[role="status"]')?.textContent).toBe('불러오는 중…');
    expect(countryBarWidths()).toEqual([]);

    await act(async () =>
      recovery.resolve(
        respond({
          totalVisits: 40,
          rows: [
            { countryCode: 'US', visits: 30 },
            { countryCode: null, visits: 10 },
          ],
        }),
      ),
    );
    expect(countrySection().querySelector('[role="alert"]')).toBeNull();
    expect(table('국가별 유입 집계').querySelector('tbody')?.textContent).toBe('US30미분류10');
    expect(countryBarWidths()).toEqual(['75%', '25%']);
    expect(fetchMock.mock.calls.slice(endpoints.length).map(([url]) => endpointOf(url))).toEqual([
      'countries',
    ]);
  });

  it('다른 조회의 같은 404는 기존 재시도를 표시한다', async () => {
    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      return endpoint === 'countries' || endpoint === 'referrers'
        ? respond(null, 404, 'COMMON_001')
        : respond(emptyByEndpoint[endpoint]);
    });
    await render();

    expect(container.querySelector('button[aria-label="유입 경로 다시 불러오기"]')).not.toBeNull();
    expect(countrySection().querySelector('[role="status"]')?.textContent).toBe(
      COUNTRY_UNAVAILABLE,
    );
  });

  it('국가 조회 기간 오류는 기존 기간 안내를 표시한다', async () => {
    fetchMock.mockImplementation(async (url) => {
      const endpoint = endpointOf(url);
      return endpoint === 'countries'
        ? respond(null, 400, 'VISIT_ANALYTICS_101')
        : respond(emptyByEndpoint[endpoint]);
    });
    await render();

    expect(countrySection().querySelector('[role="alert"]')?.textContent).toBe(
      PERIOD_REJECTED_TEXT,
    );
    expect(countryRetry()).toBeNull();
  });
});
