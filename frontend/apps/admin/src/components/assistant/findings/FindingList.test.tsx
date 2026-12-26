// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DEFAULT_FINDING_QUERY, type FindingQuery } from '@/lib/assistant/findings/query';
import type { FindingItem } from '@/lib/assistant/findings/types';
import { permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { FindingFilters } from './FindingFilters';
import { FindingList } from './FindingList';
import { FindingTable, formatFindingTime } from './FindingTable';

const { push, replace } = vi.hoisted(() => ({ push: vi.fn(), replace: vi.fn() }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push, replace }),
  usePathname: () => '/assistant/findings',
}));
vi.mock('next/link', () => ({
  default: ({ prefetch, ...props }: ComponentProps<'a'> & { prefetch?: boolean }) => {
    void prefetch; // a 태그에 넘기지 않는다
    return <a {...props} />;
  },
}));

const API = '/api/v1/admin/assistant/findings';
/** 가짜 아이디 — 실제 주문 · 결제와 무관하다 */
const SOURCE_ID = '900000000000000001';

const codeName = (code: string, name: string) => ({ code, name, description: `${name} 설명` });

const finding = (overrides: Partial<FindingItem> = {}): FindingItem => ({
  findingId: '700000000000000001',
  type: codeName('OVERDUE_FULFILLMENT', '출고 지연 주문'),
  status: codeName('OPEN', '확인 필요'),
  severity: codeName('WARNING', '주의'),
  sourceId: SOURCE_ID,
  linkPath: `/admin/orders/${SOURCE_ID}`,
  occurredAt: '2026-12-15T02:00:00Z',
  firstDetectedAt: '2026-12-17T03:00:00Z',
  lastSeenAt: '2026-12-17T05:00:00Z',
  resolvedAt: null,
  ...overrides,
});

const page = (contents: FindingItem[], totalElements = contents.length, totalPages = 1) => ({
  contents,
  page: 0,
  size: 20,
  totalElements,
  totalPages,
});
const ok = (dataBody: unknown) => Response.json({ dataHeader: { success: true }, dataBody });
const fail = (status: number, resultCode: string) =>
  Response.json(
    { dataHeader: { success: false, resultCode, resultMessage: '내부 오류 원문' }, dataBody: null },
    { status },
  );

describe('FindingTable', () => {
  it('종류 · 심각도는 서버 name(설명은 title)으로, 시각은 한국 시간으로 보이고 원천 아이디는 보이지 않는다', () => {
    const html = renderToStaticMarkup(
      <FindingTable
        closed={false}
        rows={[{ item: finding(), sourceHref: `/orders/${SOURCE_ID}` }]}
      />,
    );
    expect(html).toContain('출고 지연 주문');
    expect(html).toContain('title="출고 지연 주문 설명"');
    expect(html).toContain('주의');
    // 2026-12-17T03:00Z → 서울 12:00
    expect(html).toContain(formatFindingTime('2026-12-17T03:00:00Z'));
    expect(formatFindingTime('2026-12-17T03:00:00Z')).toContain('12:00');
    expect(html).toContain(`href="/orders/${SOURCE_ID}"`);
    expect(html).not.toContain('닫힌 시각');
    // 원천 링크 이름에 발생 시각을 붙여 같은 종류의 행끼리도 구분한다
    expect(html).toContain(
      `aria-label="출고 지연 주문 (발생 ${formatFindingTime('2026-12-15T02:00:00Z')}) 업무 화면 열기"`,
    );
    // 원천 아이디는 링크 주소 밖 본문에 나오지 않는다
    expect(html.replace(`href="/orders/${SOURCE_ID}"`, '')).not.toContain(SOURCE_ID);
  });

  it('닫힌 상태면 닫힌 시각 열을 두고, 링크가 없거나 모르는 코드여도 깨지지 않는다', () => {
    const html = renderToStaticMarkup(
      <FindingTable
        closed
        rows={[
          {
            item: finding({
              type: codeName('NEW_KIND', '새 종류'),
              severity: codeName('CRITICAL', '긴급'),
              status: codeName('RESOLVED', '해소'),
              resolvedAt: '2026-12-17T06:00:00Z',
              linkPath: null,
            }),
            sourceHref: null,
          },
          {
            item: finding({
              findingId: '700000000000000002',
              type: { code: 'OTHER', name: '', description: '' },
              severity: { code: 'UNKNOWN_LEVEL', name: '', description: '' },
              resolvedAt: null,
            }),
            sourceHref: null,
          },
        ]}
      />,
    );
    expect(html).toContain('닫힌 시각');
    expect(html).toContain('새 종류');
    // 이름이 비어도 코드 값을 보이지 않는다
    expect(html).toContain('기타 탐지');
    expect(html).not.toMatch(/OTHER|NEW_KIND|UNKNOWN_LEVEL/);
    expect(html).toContain('text-danger');
    expect(html).toContain(formatFindingTime('2026-12-17T06:00:00Z'));
    expect(html).not.toContain('<a ');
    expect(formatFindingTime(null)).toBe('-');
    expect(formatFindingTime('not-a-date')).toBe('-');
  });
});

describe('새 탐지 종류', () => {
  const spike = (sourceId: string, name = '결제 실패 급증') =>
    finding({
      findingId: `70000000000000001${sourceId}`,
      type: codeName('PAYMENT_FAILURE_SPIKE', name),
      sourceId,
      linkPath: '/admin/payments?status=FAILED',
    });
  const cells = (items: FindingItem[]) => {
    const node = document.createElement('div');
    node.innerHTML = renderToStaticMarkup(
      <FindingTable
        closed={false}
        rows={items.map((item) => ({ item, sourceHref: '/payments' }))}
      />,
    );
    return [...node.querySelectorAll('tbody tr')].map((row) => ({
      name: row.querySelector('th')?.textContent,
      link: row.querySelector('a')?.getAttribute('aria-label'),
      severity: row.querySelector('td')?.textContent,
      html: row.outerHTML,
    }));
  };

  it('결제 실패 급증은 고정 번호 대신 통화 이름을 붙이고, 모르는 번호는 보이지 않는다', () => {
    const rows = cells([spike('1'), spike('2'), spike('987654'), spike('1', '')]);
    expect(rows.map((row) => row.name)).toEqual([
      '결제 실패 급증 · 원화',
      '결제 실패 급증 · 달러',
      '결제 실패 급증',
      '결제 실패 급증 · 원화',
    ]);
    expect(rows[0]?.link).toContain('결제 실패 급증 · 원화');
    expect(rows[2]?.html).not.toContain('987654');
  });

  it('종류나 심각도가 비어 와도 코드 값 없이 보이고 다른 행을 깨뜨리지 않는다', () => {
    const rows = cells([
      finding({
        type: null as unknown as FindingItem['type'],
        severity: { code: 'NEW_LEVEL', name: '', description: '' },
      }),
      finding({ findingId: '700000000000000004' }),
    ]);
    expect(rows.map((row) => row.name)).toEqual(['기타 탐지', '출고 지연 주문']);
    expect(rows[0]?.severity).toBe('-');
    expect(rows[0]?.html).not.toContain('NEW_LEVEL');
  });

  it('다른 종류는 원천 번호가 1 이어도 통화 이름을 붙이지 않는다', () => {
    const rows = cells([
      finding({ type: codeName('HIGH_VALUE_ORDER', '고액 주문'), sourceId: '1' }),
      finding({
        findingId: '700000000000000005',
        type: codeName('SHARED_SHIPPING_ADDRESS', '같은 배송지 여러 계정'),
        sourceId: '2',
      }),
    ]);
    expect(rows.map((row) => row.name)).toEqual(['고액 주문', '같은 배송지 여러 계정']);
  });
});

describe('FindingFilters', () => {
  let node: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    push.mockClear();
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    node = document.createElement('div');
    document.body.append(node);
    root = createRoot(node);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    node.remove();
    vi.unstubAllGlobals();
  });

  const render = (query: FindingQuery) =>
    act(async () => root.render(<FindingFilters query={query} />));
  const select = (label: string) => {
    const id = [...node.querySelectorAll('label')]
      .find((item) => item.textContent === label)
      ?.getAttribute('for');
    const element = id ? node.querySelector<HTMLSelectElement>(`select[id="${id}"]`) : null;
    if (!element) throw new Error(`${label} select 없음`);
    return element;
  };
  const choose = (label: string, value: string) =>
    act(async () => {
      const element = select(label);
      element.value = value;
      element.dispatchEvent(new Event('change', { bubbles: true }));
    });
  const search = () =>
    act(async () =>
      [...node.querySelectorAll('button')].find((button) => button.textContent === '검색')?.click(),
    );

  it('상태 · 종류를 고르고 검색하면 첫 페이지 주소로 보낸다(page 는 주소에서 빠진다)', async () => {
    await render({ ...DEFAULT_FINDING_QUERY, page: 3 });
    // 기본 조건이면 조건 초기화를 두지 않는다
    expect(node.textContent).not.toContain('조건 초기화');

    await choose('상태', 'RESOLVED');
    await choose('종류', 'UNRESOLVED_RETURN');
    expect(push).not.toHaveBeenCalled();
    await search();

    expect(push).toHaveBeenCalledExactlyOnceWith(
      '/assistant/findings?status=RESOLVED&type=UNRESOLVED_RETURN',
    );
  });

  it.each([
    ['HIGH_VALUE_ORDER', '고액 주문'],
    ['SHARED_SHIPPING_ADDRESS', '같은 배송지 여러 계정'],
    ['PAYMENT_FAILURE_SPIKE', '결제 실패 급증'],
  ])('새 종류를 한글 이름으로 고를 수 있다 (%s)', async (code, name) => {
    await render(DEFAULT_FINDING_QUERY);
    const option = [...select('종류').options].find((item) => item.value === code);
    expect(option?.textContent).toBe(name);
    await choose('종류', code);
    await search();
    expect(push).toHaveBeenCalledExactlyOnceWith(`/assistant/findings?type=${code}`);
  });

  it('종류를 전체로 바꾸면 type 이 주소에서 빠지고, 조건 초기화는 기본 주소로 간다', async () => {
    await render({ status: 'RESOLVED', type: 'OVERDUE_FULFILLMENT', page: 2 });
    expect(select('상태').value).toBe('RESOLVED');
    expect(select('종류').value).toBe('OVERDUE_FULFILLMENT');
    const reset = [...node.querySelectorAll('a')].find((a) => a.textContent === '조건 초기화');
    expect(reset?.getAttribute('href')).toBe('/assistant/findings');

    await choose('종류', '');
    await search();

    expect(push).toHaveBeenCalledExactlyOnceWith('/assistant/findings?status=RESOLVED');
  });
});

describe('FindingList', () => {
  const fetchMock = vi.fn<typeof fetch>();
  let node: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    fetchMock.mockReset();
    push.mockClear();
    replace.mockClear();
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    node = document.createElement('div');
    document.body.append(node);
    root = createRoot(node);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    node.remove();
    vi.unstubAllGlobals();
  });

  const render = (
    query: FindingQuery = DEFAULT_FINDING_QUERY,
    role: OperatorRole | null = 'OWNER',
  ) =>
    act(async () =>
      root.render(<FindingList query={query} permissions={permissionsOf(role)} role={role} />),
    );

  it('기본 조건(확인 필요)으로 한 번 읽고 건수 · 표 · 원천 링크를 보인다. 자동으로 다시 읽지 않는다', async () => {
    fetchMock.mockResolvedValueOnce(
      ok(
        page([
          finding(),
          finding({
            findingId: '700000000000000003',
            type: codeName('PAYMENT_UNKNOWN_STUCK', '결제 결과 미확정'),
            linkPath: '/admin/payments?status=UNKNOWN',
          }),
        ]),
      ),
    );
    await render();

    expect(fetchMock).toHaveBeenCalledOnce();
    expect(fetchMock.mock.calls[0]?.[0]).toBe(`${API}?status=OPEN&page=0&size=20`);
    expect(node.querySelector('[aria-live="polite"]')?.textContent).toBe('2건');
    const links = [...node.querySelectorAll('tbody a')].map((a) => a.getAttribute('href'));
    expect(links).toEqual([`/orders/${SOURCE_ID}`, '/payments?status=UNKNOWN']);
    expect(node.textContent).toContain('처음 만들어진 순서');
    expect(node.textContent).not.toContain('닫힌 시각');
  });

  it('결제 확인 권한이 없는 역할에는 결제 목록 링크를 두지 않는다', async () => {
    fetchMock.mockResolvedValueOnce(
      ok(page([finding({ linkPath: '/admin/payments?status=UNKNOWN' })])),
    );
    await render(DEFAULT_FINDING_QUERY, 'MANAGER');
    expect(node.querySelector('tbody a')).toBeNull();
  });

  it('새 종류는 서버가 준 화면을 열고, 들어갈 수 없는 화면은 링크 없이 보인다', async () => {
    const data = page([
      finding({ type: codeName('HIGH_VALUE_ORDER', '고액 주문') }),
      finding({
        findingId: '700000000000000006',
        type: codeName('SHARED_SHIPPING_ADDRESS', '같은 배송지 여러 계정'),
      }),
      finding({
        findingId: '700000000000000007',
        type: codeName('PAYMENT_FAILURE_SPIKE', '결제 실패 급증'),
        sourceId: '1',
        linkPath: '/admin/payments?status=FAILED',
      }),
      finding({
        findingId: '700000000000000008',
        type: codeName('FUTURE_KIND', '새로 생긴 종류'),
        linkPath: '/admin/orders/8',
      }),
    ]);
    const order = `/orders/${SOURCE_ID}`;
    const hrefs = () =>
      [...node.querySelectorAll('tbody tr')].map((row) =>
        row.querySelector('a')?.getAttribute('href'),
      );
    fetchMock.mockImplementation(() => Promise.resolve(ok(data)));
    await render();
    expect(hrefs()).toEqual([order, order, '/payments?status=FAILED', '/orders/8']);
    expect(node.textContent).toContain('새로 생긴 종류');
    expect(node.querySelector('table')?.textContent).not.toMatch(/[A-Z]+_[A-Z]+/);

    await render(DEFAULT_FINDING_QUERY, 'MANAGER');
    expect(hrefs()).toEqual([order, order, undefined, '/orders/8']);
  });

  it('해소 조건이면 닫힌 시각 열을 보이고 조건을 주소 그대로 보낸다', async () => {
    fetchMock.mockResolvedValueOnce(
      ok(
        page([
          finding({ status: codeName('RESOLVED', '해소'), resolvedAt: '2026-12-17T06:00:00Z' }),
        ]),
      ),
    );
    await render({ status: 'RESOLVED', type: 'OVERDUE_FULFILLMENT', page: 0 });
    expect(fetchMock.mock.calls[0]?.[0]).toBe(
      `${API}?status=RESOLVED&type=OVERDUE_FULFILLMENT&page=0&size=20`,
    );
    expect(node.textContent).toContain('닫힌 시각');
    expect(node.textContent).toContain('조건 초기화');
  });

  it.each([
    [DEFAULT_FINDING_QUERY, page([]), '지금 확인할 탐지 결과가 없습니다.'],
    [
      { ...DEFAULT_FINDING_QUERY, type: 'REPEATED_CANCELLATION' as const },
      page([]),
      '조건에 맞는 탐지 결과가 없습니다.',
    ],
    [
      // 조회 권한이 없는 종류를 골라도 서버는 403 이 아니라 빈 페이지를 준다
      { ...DEFAULT_FINDING_QUERY, type: 'PAYMENT_FAILURE_SPIKE' as const },
      page([]),
      '조건에 맞는 탐지 결과가 없습니다.',
    ],
    [{ ...DEFAULT_FINDING_QUERY, page: 5 }, page([], 3), '이 페이지에는 탐지 결과가 없습니다.'],
  ])('빈 목록을 세 가지로 안내한다 (%#)', async (query, data, message) => {
    fetchMock.mockResolvedValueOnce(ok(data));
    await render(query);
    expect(node.textContent).toContain(message);
    expect(node.querySelector('table')).toBeNull();
  });

  it('여러 페이지면 이전 · 다음 링크를 둔다', async () => {
    fetchMock.mockResolvedValueOnce(ok(page([finding()], 45, 3)));
    await render({ ...DEFAULT_FINDING_QUERY, page: 1 });
    const nav = node.querySelector('nav[aria-label="페이지"]');
    expect(nav?.textContent).toContain('2 / 3');
    expect([...(nav?.querySelectorAll('a') ?? [])].map((a) => a.getAttribute('href'))).toEqual([
      '/assistant/findings',
      '/assistant/findings?page=2',
    ]);
  });

  it('403 은 공통 권한 안내를 쓰고 서버 문구를 보이지 않는다', async () => {
    fetchMock.mockResolvedValueOnce(fail(403, 'SECURITY_005'));
    await render();
    expect(node.textContent).toContain('권한');
    expect(node.textContent).not.toContain('내부 오류 원문');
    expect(node.querySelector('table')).toBeNull();
  });

  it('401 은 로그인 화면으로 보낸다', async () => {
    fetchMock.mockResolvedValueOnce(fail(401, 'SECURITY_001'));
    await render();
    expect(replace).toHaveBeenCalledOnce();
  });

  it('503 은 실패 안내와 다시 불러오기를 두고 누르면 같은 조건으로 다시 읽는다', async () => {
    fetchMock
      .mockResolvedValueOnce(fail(503, 'ASSISTANT_FINDING_501'))
      .mockResolvedValueOnce(ok(page([finding()])));
    await render();
    expect(node.querySelector('[role="alert"]')?.textContent).toContain('불러오지 못했습니다.');

    await act(async () =>
      [...node.querySelectorAll('button')]
        .find((button) => button.textContent === '다시 불러오기')
        ?.click(),
    );
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([
      `${API}?status=OPEN&page=0&size=20`,
      `${API}?status=OPEN&page=0&size=20`,
    ]);
    expect(node.querySelector('[aria-live="polite"]')?.textContent).toBe('1건');
  });

  it('조건이 바뀌면 늦게 온 이전 조건의 응답은 버리고 지금 조건의 결과만 보인다', async () => {
    let resolveFirst: (response: Response) => void = () => undefined;
    let resolveSecond: (response: Response) => void = () => undefined;
    fetchMock
      .mockReturnValueOnce(new Promise<Response>((resolve) => (resolveFirst = resolve)))
      .mockReturnValueOnce(new Promise<Response>((resolve) => (resolveSecond = resolve)));

    await render();
    expect(node.textContent).toContain('불러오는 중');
    await render({ ...DEFAULT_FINDING_QUERY, type: 'REPEATED_CANCELLATION' });
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([
      `${API}?status=OPEN&page=0&size=20`,
      `${API}?status=OPEN&type=REPEATED_CANCELLATION&page=0&size=20`,
    ]);

    await act(async () =>
      resolveSecond(
        ok(page([finding({ type: codeName('REPEATED_CANCELLATION', '반복 취소 고객') })])),
      ),
    );
    await act(async () =>
      resolveFirst(
        ok(
          page([
            finding(),
            finding({ findingId: '700000000000000004' }),
            finding({ findingId: '700000000000000005' }),
          ]),
        ),
      ),
    );

    expect(node.querySelector('[aria-live="polite"]')?.textContent).toBe('1건');
    const kinds = [...node.querySelectorAll('tbody th')].map((th) => th.textContent);
    expect(kinds).toEqual(['반복 취소 고객']);
    expect(node.querySelectorAll('tbody tr')).toHaveLength(1);
  });

  it('다시 불러오기를 누르면 새 응답이 올 때까지 버튼을 막는다', async () => {
    let resolveRetry: (response: Response) => void = () => undefined;
    fetchMock
      .mockResolvedValueOnce(fail(503, 'ASSISTANT_FINDING_501'))
      .mockReturnValueOnce(new Promise<Response>((resolve) => (resolveRetry = resolve)));
    await render();

    const retry = () =>
      [...node.querySelectorAll('button')].find((button) => button.textContent === '다시 불러오기');
    expect(retry()?.disabled).toBe(false);
    await act(async () => retry()?.click());

    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(retry()?.disabled).toBe(true);
    await act(async () => retry()?.click());
    expect(fetchMock).toHaveBeenCalledTimes(2);

    await act(async () => resolveRetry(ok(page([finding()]))));
    expect(retry()).toBeUndefined();
    expect(node.querySelector('[aria-live="polite"]')?.textContent).toBe('1건');
  });
});
