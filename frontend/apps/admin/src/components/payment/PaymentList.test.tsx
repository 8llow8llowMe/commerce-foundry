// @vitest-environment jsdom
import { apiFetch, type PageResponse } from '@cf/api-client';
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { expect, it, vi } from 'vitest';
import { DEFAULT_QUERY } from '@/lib/payment/query';
import type { PaymentListItem } from '@/lib/payment/types';
import { PaymentList } from './PaymentList';

vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch: vi.fn(),
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn() }) }));

it('결제 확인 중 새로고침은 같은 목록 GET만 보내고 최신 결과를 그린다', async () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const container = document.createElement('div');
  const root = createRoot(container);
  const empty: PageResponse<PaymentListItem> = {
    contents: [],
    page: 0,
    size: 20,
    totalElements: 0,
    totalPages: 0,
  };
  vi.mocked(apiFetch)
    .mockResolvedValueOnce({ ...empty, totalElements: 1, totalPages: 1 })
    .mockResolvedValueOnce(empty);
  try {
    await act(async () => {
      root.render(<PaymentList query={{ ...DEFAULT_QUERY, status: 'UNKNOWN', orderId: '42' }} />);
    });
    expect(container.textContent).toContain('이 페이지에는 결제가 없습니다.');
    const refresh = [...container.querySelectorAll('button')].find(
      (button) => button.textContent === '결제 목록 새로고침',
    );
    expect(refresh).toBeDefined();
    await act(async () => refresh?.click());

    const path = '/api/v1/admin/payments?status=UNKNOWN&orderId=42&page=0&size=20';
    expect(vi.mocked(apiFetch).mock.calls).toEqual([[path], [path]]);
    expect(container.textContent).toContain('조건에 맞는 결제가 없습니다.');
  } finally {
    await act(async () => root.unmount());
    vi.unstubAllGlobals();
  }
});
