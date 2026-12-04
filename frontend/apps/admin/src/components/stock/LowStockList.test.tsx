// @vitest-environment jsdom

import { ApiError } from '@cf/api-client';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { lowStockApiPath, type LowStockItem } from '@/lib/stock/low';
import { LowStockList } from './LowStockList';

const { apiFetch } = vi.hoisted(() => ({ apiFetch: vi.fn() }));
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
}));
vi.mock('next/link', () => ({ default: (props: ComponentProps<'a'>) => <a {...props} /> }));
vi.mock('@/components/AccessNotice', () => ({
  AccessNotice: ({ denied }: { denied: string }) => <p>access:{denied}</p>,
}));

const ok = { code: 'ON_SALE', name: '판매중', description: '' };
const stop = { code: 'STOP_SELLING', name: '판매 종료', description: '' };

function row(skuId: string, productId: string, name: string, patch: Partial<LowStockItem> = {}) {
  return {
    skuId,
    productId,
    productName: name,
    optionValueKey: '41:52',
    availableQuantity: 2,
    thresholdQuantity: 5,
    productVisible: true,
    productSaleStatus: ok,
    skuSaleStatus: ok,
    policyUpdatedAt: '2026-12-01T00:00:00Z',
    ...patch,
  };
}

const page = (contents: unknown[], over = {}) => ({
  contents,
  page: 0,
  size: 20,
  totalElements: contents.length,
  totalPages: 1,
  ...over,
});

describe('LowStockList', () => {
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

  const render = (pageNo = 0) =>
    act(async () => root.render(<LowStockList query={{ page: pageNo }} />));

  it('서버 순서대로 상품 · 수량 · 기준과 재고 보기 링크를 보이고 옵션 아이디는 숨긴다', async () => {
    apiFetch.mockResolvedValueOnce(
      page([
        row('1', '7', '예시 상품 A'),
        row('2', '8', '예시 상품 B', { optionValueKey: '', availableQuantity: 0 }),
      ]),
    );
    await render();

    expect(apiFetch.mock.calls).toEqual([[lowStockApiPath({ page: 0 })]]);
    const rows = [...container.querySelectorAll('tbody tr')];
    expect(rows.map((r) => r.querySelector('th span')?.textContent)).toEqual([
      '예시 상품 A',
      '예시 상품 B',
    ]);
    expect(rows.map((r) => r.querySelector('th p')?.textContent)).toEqual([
      '옵션 SKU',
      '옵션 없음',
    ]);
    expect(rows[1]!.querySelectorAll('td')[0]!.textContent).toBe('0');
    expect(rows[0]!.querySelectorAll('td')[1]!.textContent).toBe('5');
    expect(rows[0]!.querySelectorAll('td')[2]!.textContent).toBe('—');
    expect(rows[0]!.querySelector('a')?.getAttribute('href')).toBe('/stocks/7');
    expect(container.textContent).not.toContain('41:52');
    expect(container.textContent).toContain('2건');
  });

  it('상품 숨김 · 정상이 아닌 판매 상태를 서버 이름으로 보인다', async () => {
    apiFetch.mockResolvedValueOnce(
      page([row('1', '7', '예시 상품', { productVisible: false, skuSaleStatus: stop })]),
    );
    await render();
    const status = container.querySelectorAll('tbody td')[2]!.textContent;
    expect(status).toContain('상품 숨김');
    expect(status).toContain('옵션 판매 종료');
    expect(status).not.toContain('상품 판매중');
  });

  it('빈 목록 안내를 보인다', async () => {
    apiFetch.mockResolvedValueOnce(page([]));
    await render();
    expect(container.textContent).toContain('지금 기준 이하인 SKU 가 없습니다.');
    expect(container.querySelector('table')).toBeNull();
  });

  it('범위를 벗어난 페이지는 첫 페이지 링크를 보인다', async () => {
    apiFetch.mockResolvedValueOnce(page([], { page: 5, totalElements: 3, totalPages: 1 }));
    await render(5);
    const link = [...container.querySelectorAll('a')].find((a) => a.textContent === '첫 페이지로');
    expect(link?.getAttribute('href')).toBe('/stocks/low');
  });

  it('여러 페이지면 이전 · 다음 링크를 주소로 만든다', async () => {
    apiFetch.mockResolvedValueOnce(page([row('1', '7', '예시 상품')], { page: 1, totalPages: 3 }));
    await render(1);
    const links = [...container.querySelectorAll('nav a')];
    expect(links.map((a) => a.getAttribute('href'))).toEqual(['/stocks/low', '/stocks/low?page=2']);
    expect(container.querySelector('nav')?.textContent).toContain('2 / 3');
  });

  it('권한 없음 · 로그인 만료는 안내로 넘긴다', async () => {
    apiFetch.mockRejectedValueOnce(new ApiError('forbidden', 403, null, null));
    await render();
    expect(container.textContent).toContain('access:forbidden');

    apiFetch.mockRejectedValueOnce(new ApiError('unauthorized', 401, null, null));
    await render(1);
    expect(container.textContent).toContain('access:unauthorized');
  });

  it('조회 실패와 모양이 다른 응답은 실패로 보이고 다시 불러올 수 있다', async () => {
    apiFetch.mockRejectedValueOnce(new Error('boom')).mockResolvedValueOnce(page([]));
    await render();
    expect(container.querySelector('[role="alert"]')?.textContent).toContain('불러오지 못했습니다');
    const retry = [...container.querySelectorAll('button')].find(
      (b) => b.textContent === '다시 불러오기',
    );
    await act(async () => retry!.click());
    expect(container.textContent).toContain('지금 기준 이하인 SKU 가 없습니다.');

    apiFetch.mockResolvedValueOnce({ contents: [{ skuId: 1 }] });
    await render(2);
    expect(container.querySelector('[role="alert"]')).not.toBeNull();
  });
});
