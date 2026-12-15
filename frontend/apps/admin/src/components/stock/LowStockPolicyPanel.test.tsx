// @vitest-environment jsdom

import { ApiError } from '@cf/api-client';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  emptyLowStockPolicy,
  POLICY_CONFLICT_NOTICE,
  POLICY_DELETED,
  POLICY_NOT_FOUND,
  POLICY_SAVED_WITH_VELOCITY,
  THRESHOLD_INVALID,
  type LowStockPolicy,
} from '@/lib/stock/low-policy';
import { LowStockPolicyPanel, MANAGE_ONLY_NOTICE } from './LowStockPolicyPanel';

const { apiFetch } = vi.hoisted(() => ({ apiFetch: vi.fn() }));
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
}));
vi.mock('@/components/AccessNotice', () => ({
  AccessNotice: ({ denied }: { denied: string }) => <p>access:{denied}</p>,
}));

const path = '/api/v1/admin/stocks/11/low-stock-policy';

const policy = (patch: Partial<LowStockPolicy> = {}): LowStockPolicy => ({
  skuId: '11',
  enabled: true,
  thresholdQuantity: 5,
  velocityThresholdEnabled: false,
  updatedAt: '2026-12-01T00:00:00Z',
  ...patch,
});

describe('LowStockPolicyPanel', () => {
  let container: HTMLDivElement;
  let root: Root;
  const onChanged = vi.fn();
  const onClose = vi.fn();
  beforeEach(() => {
    apiFetch.mockReset();
    onChanged.mockReset();
    onClose.mockReset();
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

  const render = (canManage = true) =>
    act(async () =>
      root.render(
        <LowStockPolicyPanel
          skuId="11"
          label="예시 상품 · 옵션 SKU"
          canManage={canManage}
          onClose={onClose}
          onChanged={onChanged}
        />,
      ),
    );
  const input = () => container.querySelector<HTMLInputElement>('input[inputmode="numeric"]')!;
  const toggle = () => container.querySelector<HTMLInputElement>('input[type="checkbox"]')!;
  const button = (text: string) =>
    [...container.querySelectorAll('button')].find((b) => b.textContent === text);
  const type = (value: string) =>
    act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(
        input(),
        value,
      );
      input().dispatchEvent(new Event('input', { bubbles: true }));
    });
  const submit = () =>
    act(async () => {
      container
        .querySelector('form')!
        .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    });
  const status = () => container.querySelector('[role="status"]')?.textContent;

  it('폼을 정책 GET 의 고정 기준으로 채우고 제목으로 포커스를 옮긴다', async () => {
    apiFetch.mockResolvedValueOnce(
      policy({ thresholdQuantity: 5, velocityThresholdEnabled: true }),
    );
    await render();

    expect(apiFetch.mock.calls).toEqual([[path]]);
    expect(input().value).toBe('5');
    expect(toggle().checked).toBe(true);
    expect(document.activeElement?.textContent).toBe('품절 임박 기준');
    expect(container.textContent).toContain('판매 속도에 맞춰 기준 자동으로 올리기');
    expect(container.textContent).toContain('직접 정한 기준 수량보다 낮아지지는 않습니다');
    expect(container.textContent).toContain('재주문 추천 계산이 돌아야 반영됩니다');
    expect(button('기준 해제')).toBeDefined();
  });

  it('토글을 켜고 저장하면 두 칸을 명시해 PUT 하고 목록을 다시 읽게 한다', async () => {
    apiFetch
      .mockResolvedValueOnce(policy())
      .mockResolvedValueOnce(policy({ thresholdQuantity: 8, velocityThresholdEnabled: true }));
    await render();
    await type('8');
    await act(async () => toggle().click());
    await submit();

    expect(apiFetch.mock.calls[1]).toEqual([
      path,
      { method: 'PUT', json: { thresholdQuantity: 8, velocityThresholdEnabled: true } },
    ]);
    expect(status()).toBe(POLICY_SAVED_WITH_VELOCITY);
    expect(onChanged).toHaveBeenCalledTimes(1);
  });

  it('토글을 끈 채 저장해도 false 를 명시해 보낸다', async () => {
    apiFetch
      .mockResolvedValueOnce(policy({ velocityThresholdEnabled: true }))
      .mockResolvedValueOnce(policy());
    await render();
    await act(async () => toggle().click());
    await submit();
    expect(apiFetch.mock.calls[1]?.[1]).toEqual({
      method: 'PUT',
      json: { thresholdQuantity: 5, velocityThresholdEnabled: false },
    });
  });

  it('잘못된 기준 수량은 보내지 않고 칸 오류로 보인다', async () => {
    apiFetch.mockResolvedValueOnce(policy());
    await render();
    await type('-1');
    await submit();
    expect(apiFetch).toHaveBeenCalledTimes(1);
    expect(container.textContent).toContain(THRESHOLD_INVALID);
    expect(onChanged).not.toHaveBeenCalled();
  });

  it('409 면 최신 기준을 다시 읽어 폼을 바꾸고 안내한다', async () => {
    apiFetch
      .mockResolvedValueOnce(policy())
      .mockRejectedValueOnce(new ApiError('conflict', 409, 'STOCK_ALERT_002', '서버 원문'))
      .mockResolvedValueOnce(policy({ thresholdQuantity: 20, velocityThresholdEnabled: true }));
    await render();
    await type('9');
    await submit();

    expect(apiFetch.mock.calls[2]).toEqual([path]);
    expect(input().value).toBe('20');
    expect(toggle().checked).toBe(true);
    expect(status()).toBe(POLICY_CONFLICT_NOTICE);
    expect(container.textContent).not.toContain('서버 원문');
    expect(onChanged).not.toHaveBeenCalled();
  });

  it('404 면 폼을 닫고 찾을 수 없다고 알린다', async () => {
    apiFetch
      .mockResolvedValueOnce(policy())
      .mockRejectedValueOnce(new ApiError('notFound', 404, 'STOCK_ALERT_001', '서버 원문'));
    await render();
    await submit();
    expect(container.querySelector('form')).toBeNull();
    expect(container.querySelector('[role="alert"]')?.textContent).toBe(POLICY_NOT_FOUND);
  });

  it('조회 404 · 403 도 안내로 넘긴다', async () => {
    apiFetch.mockRejectedValueOnce(new ApiError('notFound', 404, 'STOCK_ALERT_001', null));
    await render();
    expect(container.textContent).toContain(POLICY_NOT_FOUND);

    await act(async () => root.unmount());
    root = createRoot(container);
    apiFetch.mockRejectedValueOnce(new ApiError('forbidden', 403, 'SECURITY_005', null));
    await render();
    expect(container.textContent).toContain('access:forbidden');
  });

  it('저장 400 필드 오류는 서버 문구 대신 고정 문구로 보인다', async () => {
    apiFetch
      .mockResolvedValueOnce(policy())
      .mockRejectedValueOnce(
        new ApiError('validation', 400, 'STOCK_ALERT_102', 'thresholdQuantity must be >= 0', [
          { code: 'Min', field: 'thresholdQuantity', message: 'thresholdQuantity must be >= 0' },
        ]),
      );
    await render();
    await submit();
    expect(container.textContent).toContain(THRESHOLD_INVALID);
    expect(container.textContent).not.toContain('must be');
    expect(container.textContent).not.toContain('STOCK_ALERT');
  });

  it('기준 해제는 DELETE 후 미설정 폼으로 바꾸고 해제 버튼을 감춘다', async () => {
    apiFetch.mockResolvedValueOnce(policy()).mockResolvedValueOnce(null);
    await render();
    await act(async () => button('기준 해제')!.click());

    expect(apiFetch.mock.calls[1]).toEqual([path, { method: 'DELETE' }]);
    expect(input().value).toBe('');
    expect(toggle().checked).toBe(false);
    expect(button('기준 해제')).toBeUndefined();
    expect(status()).toBe(POLICY_DELETED);
    expect(onChanged).toHaveBeenCalledTimes(1);
  });

  it('미설정이면 해제 버튼 없이 빈 폼과 안내를 보인다', async () => {
    apiFetch.mockResolvedValueOnce(emptyLowStockPolicy('11'));
    await render();
    expect(input().value).toBe('');
    expect(toggle().checked).toBe(false);
    expect(button('기준 해제')).toBeUndefined();
    expect(container.textContent).toContain('아직 기준을 정하지 않았습니다');
  });

  it('매니저는 읽기 전용으로 보고 저장 · 해제할 수 없다', async () => {
    apiFetch.mockResolvedValueOnce(
      policy({ thresholdQuantity: 1200, velocityThresholdEnabled: true }),
    );
    await render(false);
    expect(container.querySelector('form')).toBeNull();
    expect(container.querySelector('input')).toBeNull();
    const dl = container.querySelector('dl')!.textContent;
    expect(dl).toContain('1,200개');
    expect(dl).toContain('켜짐');
    expect(container.textContent).toContain(MANAGE_ONLY_NOTICE);
  });

  it('모양이 다른 응답은 불러오기 실패로 보고 다시 불러올 수 있다', async () => {
    apiFetch.mockResolvedValueOnce({ skuId: 11 }).mockResolvedValueOnce(policy());
    await render();
    expect(container.querySelector('[role="alert"]')?.textContent).toContain('불러오지 못했습니다');
    await act(async () => button('다시 불러오기')!.click());
    expect(input().value).toBe('5');
  });

  it('닫기를 누르면 부모에게 알린다', async () => {
    apiFetch.mockResolvedValueOnce(policy());
    await render();
    await act(async () => button('닫기')!.click());
    expect(onClose).toHaveBeenCalledTimes(1);
  });
});
