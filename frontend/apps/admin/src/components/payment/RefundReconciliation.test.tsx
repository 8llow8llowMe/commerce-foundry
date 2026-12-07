// @vitest-environment jsdom
import { ApiError, apiFetch, type PageResponse } from '@cf/api-client';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import RefundReconciliationsPage from '@/app/(console)/payments/refund-reconciliations/page';
import { canAccessPath, requiredPermissionOf } from '@/lib/auth/permissions';
import {
  isUrgentReason,
  parseRefundReconciliationPage,
  parseRefundReconciliationView,
  REFUND_RECONCILIATIONS_ROUTE,
  refundReconciliationsApiPath,
  refundReconciliationsHref,
  type RefundReconciliationItem,
  type RefundReconciliationView,
} from '@/lib/payment/refund-reconciliation';
import { RefundReconciliationList } from './RefundReconciliationList';
import { isClaimLinked, RefundReconciliationTable } from './RefundReconciliationTable';

vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch: vi.fn(),
}));
vi.mock('next/link', () => ({
  default: ({ children, ...props }: ComponentProps<'a'>) => <a {...props}>{children}</a>,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }));

const reason = (code: string, name: string) => ({ code, name, description: `${name} 설명` });

const item = (overrides: Partial<RefundReconciliationItem> = {}): RefundReconciliationItem => ({
  claimId: '9007199254740993',
  paymentId: '9007199254740994',
  orderId: '9007199254740995',
  reason: reason('PENDING', '클레임 환불 반영 대기'),
  firstObservedAt: '2026-12-01T00:00:00Z',
  lastObservedAt: '2026-12-01T00:05:00Z',
  ...overrides,
});

const page = (
  contents: RefundReconciliationItem[],
  overrides: Partial<PageResponse<RefundReconciliationItem>> = {},
): PageResponse<RefundReconciliationItem> =>
  ({
    contents,
    page: 0,
    size: 20,
    totalElements: contents.length,
    totalPages: contents.length > 0 ? 1 : 0,
    ...overrides,
  }) as PageResponse<RefundReconciliationItem>;

describe('수동 환불 대사 경로 · 조건', () => {
  it('결제 확인 아래라 SETTLEMENT_READ 로 걸리고, 클레임 권한만으로는 들어가지 못한다', () => {
    expect(requiredPermissionOf(REFUND_RECONCILIATIONS_ROUTE)).toBe('SETTLEMENT_READ');
    expect(canAccessPath(['ORDER_READ'], REFUND_RECONCILIATIONS_ROUTE)).toBe(false);
    expect(canAccessPath(['SETTLEMENT_READ'], REFUND_RECONCILIATIONS_ROUTE)).toBe(true);
  });

  it('페이지는 숫자 6자리까지만 받고 나머지는 첫 페이지다', () => {
    expect(parseRefundReconciliationPage({ page: '3' })).toBe(3);
    expect(parseRefundReconciliationPage({ page: ['2', '9'] })).toBe(2);
    expect(parseRefundReconciliationPage({ page: '-1' })).toBe(0);
    expect(parseRefundReconciliationPage({ page: '1234567' })).toBe(0);
    expect(parseRefundReconciliationPage({})).toBe(0);
  });

  it('화면 주소는 첫 페이지면 파라미터를 빼고, BFF 경로는 페이지 · 크기를 늘 보낸다', () => {
    expect(refundReconciliationsHref(0)).toBe('/payments/refund-reconciliations');
    expect(refundReconciliationsHref(2)).toBe('/payments/refund-reconciliations?page=2');
    expect(refundReconciliationsApiPath(1)).toBe(
      '/api/v1/admin/claims/manual-refund-reconciliations?page=1&size=20',
    );
  });

  it('화면 주소에서 영구 불일치 분류를 복원하고 알 수 없는 값은 전체로 처리한다', () => {
    expect(parseRefundReconciliationView({ view: ['permanent', 'all'] })).toBe('permanent');
    expect(parseRefundReconciliationView({ view: 'CORRELATION_ERROR' })).toBe('all');
    expect(parseRefundReconciliationView({})).toBe('all');
    expect(refundReconciliationsHref(0, 'permanent')).toBe(
      '/payments/refund-reconciliations?view=permanent',
    );
    expect(refundReconciliationsHref(2, 'permanent')).toBe(
      '/payments/refund-reconciliations?page=2&view=permanent',
    );
  });

  it('저절로 맞춰지지 않는 두 사유만 먼저 확인할 건으로 본다 — 모르는 코드는 일반 건', () => {
    expect(isUrgentReason(reason('PERMANENT_DIVERGENCE', ''))).toBe(true);
    expect(isUrgentReason(reason('CORRELATION_ERROR', ''))).toBe(true);
    for (const code of ['PENDING', 'RESTORATION_FAILED', 'ORDER_CLEANUP_FAILED', 'NEW_CODE']) {
      expect(isUrgentReason(reason(code, ''))).toBe(false);
    }
  });
});

describe('RefundReconciliationTable', () => {
  it('서버 사유 이름 · 설명과 클레임 · 주문 상세 링크, 결제 아이디, 처음 · 마지막 확인 시각(KST)을 보인다', () => {
    const html = renderToStaticMarkup(<RefundReconciliationTable items={[item()]} />);
    expect(html).toContain('클레임 환불 반영 대기');
    expect(html).toContain('클레임 환불 반영 대기 설명');
    expect(html).toContain('href="/claims/9007199254740993"');
    expect(html).toContain('href="/orders/9007199254740995"');
    expect(html).toContain('9007199254740994');
    expect(html).toContain('26. 12. 1. 오전 9:00');
    expect(html).toContain('26. 12. 1. 오전 9:05');
    expect(html).not.toContain('먼저 확인');
  });

  it('영구 갈라짐 · 연결 확인 필요는 글자와 선으로 가르고, 주문을 연결하지 못하면 링크를 만들지 않는다', () => {
    const html = renderToStaticMarkup(
      <RefundReconciliationTable
        items={[
          item({ reason: reason('PERMANENT_DIVERGENCE', '거절한 취소에 환불 기록') }),
          item({
            claimId: '11',
            orderId: null,
            reason: reason('CORRELATION_ERROR', '환불 기록 연결 확인 필요'),
          }),
          item({ claimId: '12', reason: reason('RESTORATION_FAILED', '환불 후 재고 복원 실패') }),
        ]}
      />,
    );
    expect(html.match(/영구 불일치/g)).toHaveLength(1);
    expect(html.match(/먼저 확인/g)).toHaveLength(1);
    expect(html.match(/border-l-danger/g)).toHaveLength(2);
    expect(html).toContain('연결 안 됨');
    expect(html.match(/href="\/orders\//g)).toHaveLength(2);
    // 연결 확인 필요는 클레임이 없거나 다른 결제에 묶인 건 — 상세로 걸지 않는다
    expect(html).not.toContain('href="/claims/11"');
    expect(html).toContain('결제 기록의 아이디');
    expect(html.match(/href="\/claims\//g)).toHaveLength(2);
  });

  it('연결 오류가 있는 응답은 주문 ID가 들어 있어도 상세 링크를 만들지 않는다', () => {
    const html = renderToStaticMarkup(
      <RefundReconciliationTable
        items={[item({ reason: reason('CORRELATION_ERROR', '환불 기록 연결 확인 필요') })]}
      />,
    );
    expect(html).toContain('연결 안 됨');
    expect(html).not.toContain('href="/orders/');
    expect(html).not.toContain('href="/claims/');
  });

  it('클레임 상세 링크는 서버가 연결을 확인한 건에만 건다', () => {
    expect(isClaimLinked(item())).toBe(true);
    expect(isClaimLinked(item({ orderId: null }))).toBe(false);
    expect(isClaimLinked(item({ reason: reason('CORRELATION_ERROR', '') }))).toBe(false);
  });
});

describe('RefundReconciliationList', () => {
  let container: HTMLDivElement;
  let root: Root;

  const render = async (pageNumber = 0, view: RefundReconciliationView = 'all') => {
    await act(async () => root.render(<RefundReconciliationList page={pageNumber} view={view} />));
  };

  beforeEach(() => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    vi.mocked(apiFetch).mockReset();
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });

  afterEach(async () => {
    await act(async () => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
  });

  it('주소의 페이지로 한 번 읽고 건수 · 표 · 페이지 이동을 그린다', async () => {
    vi.mocked(apiFetch).mockResolvedValue(
      page([item()], { totalElements: 41, totalPages: 3, page: 1 }),
    );
    await render(1);
    expect(apiFetch).toHaveBeenCalledExactlyOnceWith(
      '/api/v1/admin/claims/manual-refund-reconciliations?page=1&size=20',
    );
    expect(container.textContent).toContain('41건');
    expect(container.textContent).toContain('2 / 3');
    const hrefs = [...container.querySelectorAll('nav[aria-label="페이지"] a')].map((a) =>
      a.getAttribute('href'),
    );
    expect(hrefs).toEqual([
      '/payments/refund-reconciliations',
      '/payments/refund-reconciliations?page=2',
    ]);
    expect(container.querySelector('button')).toBeNull();
  });

  it('빈 목록은 수집 전일 수 있다고 알리고, 건은 있는데 페이지가 비면 첫 페이지로 돌려보낸다', async () => {
    vi.mocked(apiFetch).mockResolvedValueOnce(page([]));
    await render();
    expect(container.textContent).toContain('저장된 미해결 관측이 없습니다.');

    vi.mocked(apiFetch).mockResolvedValueOnce(page([], { totalElements: 5, totalPages: 1 }));
    await render(4);
    expect(container.textContent).toContain('이 페이지에는 건이 없습니다.');
    expect(container.querySelector('a')?.getAttribute('href')).toBe(
      '/payments/refund-reconciliations',
    );
  });

  it('기존 페이지 응답 안에서 영구 불일치만 골라보고, 범용 조회를 다시 보내지 않는다', async () => {
    vi.mocked(apiFetch).mockResolvedValue(
      page(
        [
          item({ claimId: '23', reason: reason('CORRELATION_ERROR', '연결 필요') }),
          item({ claimId: '22', reason: reason('PERMANENT_DIVERGENCE', '거절 후 환불 기록') }),
          item({ claimId: '21', reason: reason('FUTURE_REASON', '새 대사 사유') }),
          item({ claimId: '20' }),
        ],
        { totalElements: 41, totalPages: 3, page: 1 },
      ),
    );
    await render(1);
    expect(container.querySelectorAll('tbody tr')).toHaveLength(4);
    const filter = container.querySelector('nav[aria-label="현재 페이지 분류"]');
    expect(filter?.querySelector('a[aria-current="page"]')?.textContent).toBe('전체 미해결');
    expect(filter?.querySelector('a[href$="page=1&view=permanent"]')).not.toBeNull();
    const status = container.querySelector('[role="status"]');

    await render(1, 'permanent');

    expect(apiFetch).toHaveBeenCalledExactlyOnceWith(
      '/api/v1/admin/claims/manual-refund-reconciliations?page=1&size=20',
    );
    expect(filter?.querySelector('a[aria-current="page"]')?.textContent).toBe('영구 불일치');
    expect(container.querySelector('[role="status"]')).toBe(status);
    expect(status?.textContent).toContain('전체 미해결 41건');
    expect(status?.textContent).toContain('이 페이지의 영구 불일치 1건');
    expect(container.querySelectorAll('tbody tr')).toHaveLength(1);
    expect(container.querySelector('tbody')?.textContent).toContain('거절 후 환불 기록');
    expect(container.querySelector('tbody')?.textContent).not.toContain('연결 필요');
  });

  it('직접 연 영구 불일치 주소는 페이지 일치 건이 없어도 다음 페이지를 유지한다', async () => {
    vi.mocked(apiFetch).mockResolvedValue(page([item()], { totalElements: 62, totalPages: 4 }));
    const screen = await RefundReconciliationsPage({
      params: Promise.resolve({}),
      searchParams: Promise.resolve({ view: 'permanent' }),
    });
    await act(async () => root.render(screen));

    expect(container.querySelector('[role="status"]')?.textContent).toContain(
      '이 페이지에 영구 불일치 관측이 없습니다.',
    );
    expect(container.textContent).toContain('전체 미해결 62건');
    expect(container.querySelector('table')).toBeNull();
    expect(container.querySelector('nav[aria-label="페이지"] a')?.getAttribute('href')).toBe(
      '/payments/refund-reconciliations?page=1&view=permanent',
    );
  });

  it('영구 불일치 분류의 범위 밖 페이지에서는 분류를 유지해 첫 페이지로 돌아간다', async () => {
    vi.mocked(apiFetch).mockResolvedValue(page([], { totalElements: 5, totalPages: 1, page: 4 }));
    await render(4, 'permanent');
    expect(container.querySelector('a')?.getAttribute('href')).toBe(
      '/payments/refund-reconciliations?view=permanent',
    );
    expect(container.textContent).not.toContain('이 페이지에 영구 불일치 관측이 없습니다.');
  });

  it('조회 불가(503)는 다시 불러오기로 받고, 다시 누르면 새로 읽는다', async () => {
    vi.mocked(apiFetch)
      .mockRejectedValueOnce(new ApiError('unavailable', 503, 'ORDER_064', null))
      .mockResolvedValueOnce(page([item()]));
    await render();
    expect(container.querySelector('[role="alert"]')?.textContent).toContain('불러오지 못했습니다');
    await act(async () => container.querySelector('button')?.click());
    expect(apiFetch).toHaveBeenCalledTimes(2);
    expect(container.textContent).toContain('1건');
  });

  it('권한이 없으면(403) 오류가 아니라 권한 안내를 그린다', async () => {
    vi.mocked(apiFetch).mockRejectedValueOnce(new ApiError('forbidden', 403, 'SECURITY_005', null));
    await render();
    expect(container.textContent).toContain('이 기능을 사용할 권한이 없습니다.');
    expect(container.querySelector('[role="alert"] button')).toBeNull();
    expect(container.querySelector('nav[aria-label="현재 페이지 분류"]')).toBeNull();
  });
});
