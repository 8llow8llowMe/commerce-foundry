// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DEFAULT_FINDING_QUERY, type FindingQuery } from '@/lib/assistant/findings/query';
import type { FindingItem } from '@/lib/assistant/findings/types';
import { permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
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
              severity: codeName('UNKNOWN_LEVEL', '모름'),
              resolvedAt: null,
            }),
            sourceHref: null,
          },
        ]}
      />,
    );
    expect(html).toContain('닫힌 시각');
    expect(html).toContain('새 종류');
    expect(html).toContain('OTHER');
    expect(html).toContain('text-danger');
    expect(html).toContain(formatFindingTime('2026-12-17T06:00:00Z'));
    expect(html).not.toContain('<a ');
    expect(formatFindingTime(null)).toBe('-');
    expect(formatFindingTime('not-a-date')).toBe('-');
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
});
