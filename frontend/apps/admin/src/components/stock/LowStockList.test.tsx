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
const fixed = { code: 'FIXED', name: '고정 기준', description: '' };
const velocity = { code: 'SALES_VELOCITY', name: '판매 속도 기준', description: '' };

function row(skuId: string, productId: string, name: string, patch: Partial<LowStockItem> = {}) {
  return {
    skuId,
    productId,
    productName: name,
    optionValueKey: '41:52',
    availableQuantity: 2,
    thresholdQuantity: 5,
    configuredThresholdQuantity: 5,
    velocityThresholdQuantity: null,
    thresholdBasis: fixed,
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

  const render = (pageNo = 0, canManage = true) =>
    act(async () => root.render(<LowStockList query={{ page: pageNo }} canManage={canManage} />));
  const button = (text: string) =>
    [...container.querySelectorAll('button')].find((b) => b.textContent === text);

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
    expect(rows[0]!.querySelector('[data-threshold]')?.textContent).toBe('5');
    expect(rows[0]!.querySelectorAll('td')[1]!.textContent).toContain('직접 정한 기준');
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
    expect(status).not.toContain('직접 정한 기준');
    expect(status).toContain('상품 숨김');
    expect(status).toContain('옵션 판매 종료');
    expect(status).not.toContain('상품 판매중');
  });

  it('판매 속도로 올린 기준은 출처와 직접 정한 기준을 쉬운 말로 보이고 내부 코드는 숨긴다', async () => {
    apiFetch.mockResolvedValueOnce(
      page([
        row('1', '7', '예시 상품', {
          thresholdQuantity: 42,
          configuredThresholdQuantity: 5,
          velocityThresholdQuantity: 42,
          thresholdBasis: velocity,
        }),
      ]),
    );
    await render();
    const cell = container.querySelectorAll('tbody td')[1]!;
    expect(cell.querySelector('[data-threshold]')?.textContent).toBe('42');
    expect(cell.textContent).toContain('판매 속도로 올린 기준');
    expect(cell.textContent).toContain('직접 정한 기준 5개');
    expect(container.textContent).not.toContain('SALES_VELOCITY');
    expect(container.textContent).not.toContain('FIXED');
  });

  it('새 칸이 없는 이전 응답도 수량만으로 보인다', async () => {
    const legacy: Record<string, unknown> = row('1', '7', '예시 상품');
    delete legacy.configuredThresholdQuantity;
    delete legacy.velocityThresholdQuantity;
    delete legacy.thresholdBasis;
    apiFetch.mockResolvedValueOnce(page([legacy]));
    await render();
    expect(container.querySelectorAll('tbody td')[1]!.textContent).toBe('5');
  });

  it('기준 바꾸기로 정책을 읽어 패널을 열고 저장하면 목록을 다시 읽는다', async () => {
    vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => {
      callback(0);
      return 0;
    });
    const policyPath = '/api/v1/admin/stocks/1/low-stock-policy';
    // 정책의 고정 기준(7)은 목록의 적용 기준(42) · 목록이 준 고정 기준(5)과 모두 다르다
    const saved = {
      skuId: '1',
      enabled: true,
      thresholdQuantity: 7,
      velocityThresholdEnabled: true,
      updatedAt: '2026-12-02T00:00:00Z',
    };
    apiFetch
      .mockResolvedValueOnce(
        page([row('1', '7', '예시 상품', { thresholdQuantity: 42, thresholdBasis: velocity })]),
      )
      .mockResolvedValueOnce({ ...saved, velocityThresholdEnabled: false })
      .mockResolvedValueOnce(saved)
      .mockResolvedValueOnce(page([]));
    await render();
    const open = button('기준 바꾸기')!;
    expect(open.getAttribute('aria-expanded')).toBe('false');
    await act(async () => open.click());

    expect(apiFetch.mock.calls[1]).toEqual([policyPath]);
    expect(open.getAttribute('aria-expanded')).toBe('true');
    // 목록 값(적용 기준 42 · 고정 기준 5)이 아니라 정책 GET 의 고정 기준(7)으로 채운다
    const input = container.querySelector<HTMLInputElement>('section input[inputmode="numeric"]')!;
    expect(input.value).toBe('7');

    await act(async () =>
      container.querySelector<HTMLInputElement>('section input[type="checkbox"]')!.click(),
    );
    await act(async () => {
      container
        .querySelector('section form')!
        .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    });
    expect(apiFetch.mock.calls[2]).toEqual([
      policyPath,
      { method: 'PUT', json: { thresholdQuantity: 7, velocityThresholdEnabled: true } },
    ]);
    expect(apiFetch.mock.calls[3]).toEqual([lowStockApiPath({ page: 0 })]);
    // 목록에서 빠져도 패널과 결과 안내는 남는다
    expect(container.querySelector('section [role="status"]')?.textContent).toContain(
      '저장했습니다',
    );

    // 행이 목록에서 빠져 돌아갈 버튼이 없으면 닫을 때 화면 제목으로 포커스를 옮긴다
    const close = [...container.querySelectorAll('section button')].find(
      (b) => b.textContent === '닫기',
    )!;
    await act(async () => (close as HTMLButtonElement).click());
    expect(container.querySelector('section')).toBeNull();
    expect(document.activeElement).toBe(container.querySelector('h1'));
  });

  it('패널을 닫으면 그 행의 기준 바꾸기 버튼으로 포커스를 돌려준다', async () => {
    vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => {
      callback(0);
      return 0;
    });
    apiFetch.mockResolvedValueOnce(page([row('1', '7', '예시 상품')])).mockResolvedValueOnce({
      skuId: '1',
      enabled: true,
      thresholdQuantity: 5,
      velocityThresholdEnabled: false,
      updatedAt: null,
    });
    await render();
    await act(async () => button('기준 바꾸기')!.click());
    await act(async () => button('닫기')!.click());
    expect(document.activeElement).toBe(button('기준 바꾸기'));
  });

  it('대표 관리자가 아니면 기준 보기 버튼으로 읽기 전용 패널을 연다', async () => {
    apiFetch.mockResolvedValueOnce(page([row('1', '7', '예시 상품')])).mockResolvedValueOnce({
      skuId: '1',
      enabled: true,
      thresholdQuantity: 5,
      velocityThresholdEnabled: false,
      updatedAt: null,
    });
    await render(0, false);
    expect(button('기준 바꾸기')).toBeUndefined();
    await act(async () => button('기준 보기')!.click());
    expect(container.querySelector('section form')).toBeNull();
    expect(container.textContent).toContain('대표 관리자만 바꿀 수 있습니다');
  });

  it('빈 목록 안내에 기준을 정하는 곳을 알린다', async () => {
    apiFetch.mockResolvedValueOnce(page([]));
    await render();
    expect(container.textContent).toContain('지금 기준 이하인 SKU 가 없습니다.');
    expect(container.textContent).toContain('"품절 임박 기준"');
    expect(
      [...container.querySelectorAll('a')]
        .find((a) => a.textContent === '재고')
        ?.getAttribute('href'),
    ).toBe('/stocks');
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
