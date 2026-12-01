// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  emptyReorderSetting,
  type ReorderQuery,
  type ReorderSuggestion,
  type ReorderSuggestionList,
} from '@/lib/stock/reorder';
import { ReorderSuggestions } from './ReorderSuggestions';

const { apiFetch } = vi.hoisted(() => ({ apiFetch: vi.fn() }));
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
}));
vi.mock('next/link', () => ({ default: (props: ComponentProps<'a'>) => <a {...props} /> }));

const endpoint = '/api/v1/admin/stocks/reorder-suggestions';
const baseQuery: ReorderQuery = { status: null, page: 0 };
const optionName = '색상: 군청(은퇴) · 알 수 없는 옵션';
const unavailable = '옵션 이름을 확인할 수 없습니다';

function row(
  skuId: string,
  productId: string,
  productName: string,
  patch: Partial<ReorderSuggestion> = {},
): ReorderSuggestion {
  return {
    skuId,
    productId,
    productName,
    optionValueKey: '41:52',
    availableQuantity: 30,
    netSoldQuantity: 56,
    effectiveDays: 28,
    daysOfCover: 15,
    leadTimeDays: 14,
    leadTimeSource: { code: 'SKU', name: '상품별 납기', description: '' },
    incomingQuantity: 10,
    reorderPointQuantity: 42,
    recommendedQuantity: 30,
    recentSoldQuantity: 36,
    previousSoldQuantity: 20,
    status: { code: 'REORDER_NOW', name: '지금 주문 필요', description: '' },
    uncertainties: [],
    ...patch,
  };
}

function list(contents: ReorderSuggestion[], page = 0): ReorderSuggestionList {
  return {
    calculatedAt: '2026-11-29T10:00:00Z',
    stale: false,
    salesWindowDays: 28,
    defaultLeadTimeDays: 10,
    safetyDays: 7,
    coverDays: 14,
    suggestions: { contents, page, size: 20, totalElements: 21, totalPages: 2 },
  };
}

describe('재주문 추천 옵션명 조회', () => {
  let container: HTMLDivElement;
  let root: Root;
  beforeEach(() => {
    apiFetch.mockReset();
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
  });

  const render = (query = baseQuery) =>
    act(async () => root.render(<ReorderSuggestions query={query} canManage={false} />));

  it('상품 여러 개의 옵션명을 목록 조회 한 번으로 서버 순서대로 표시한다', async () => {
    apiFetch.mockResolvedValueOnce(
      list([
        row('9', '4', '첫째 상품', { optionName }),
        row('2', '7', '둘째 상품', { optionName: null, optionValueKey: '' }),
        row('7', '5', '셋째 상품'),
      ]),
    );
    await render();

    expect(apiFetch.mock.calls).toEqual([[`${endpoint}?page=0&size=20`]]);
    const cells = [...container.querySelectorAll('tbody th[scope="row"]')];
    expect(cells.map((cell) => cell.querySelector('a')?.textContent)).toEqual([
      '첫째 상품',
      '둘째 상품',
      '셋째 상품',
    ]);
    expect(cells.map((cell) => cell.querySelector('p')?.textContent)).toEqual([
      optionName,
      '기본',
      unavailable,
    ]);
    expect(container.textContent).not.toContain('41:52');

    apiFetch.mockResolvedValueOnce(emptyReorderSetting('9'));
    await act(async () =>
      container.querySelector<HTMLButtonElement>('#reorder-setting-9')!.click(),
    );
    expect(apiFetch.mock.calls).toEqual([
      [`${endpoint}?page=0&size=20`],
      ['/api/v1/admin/stocks/9/reorder-setting'],
    ]);
    const heading = [...container.querySelectorAll('h2')].find(
      (h) => h.textContent === '재주문 설정',
    );
    expect(heading?.nextElementSibling?.textContent).toBe(`첫째 상품 · ${optionName}`);
  });

  it('필터, 페이지 이동, 새로 고침은 지정한 추천 목록만 읽는다', async () => {
    apiFetch
      .mockResolvedValueOnce(list([row('1', '2', '필터 상품')]))
      .mockResolvedValueOnce(list([row('3', '4', '다음 페이지')], 1))
      .mockResolvedValueOnce(list([row('3', '4', '새로 고친 상품', { optionName })], 1));
    const filtered = { status: 'REORDER_NOW' } as const;
    await render({ ...filtered, page: 0 });
    const next = [...container.querySelectorAll('a')].find((a) => a.textContent === '다음');
    expect(next?.getAttribute('href')).toBe(
      '/stocks/reorder-suggestions?status=REORDER_NOW&page=1',
    );

    await render({ ...filtered, page: 1 });
    expect(container.textContent).toContain('다음 페이지');
    expect(container.textContent).not.toContain('필터 상품');
    const refresh = [...container.querySelectorAll('button')].find(
      (b) => b.textContent === '새로 고침',
    );
    await act(async () => refresh!.click());
    expect(container.textContent).toContain(optionName);

    expect(apiFetch.mock.calls).toEqual([
      [`${endpoint}?status=REORDER_NOW&page=0&size=20`],
      [`${endpoint}?status=REORDER_NOW&page=1&size=20`],
      [`${endpoint}?status=REORDER_NOW&page=1&size=20`],
    ]);
  });
});
