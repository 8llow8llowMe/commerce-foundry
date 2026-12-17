// @vitest-environment jsdom
import { ApiError } from '@cf/api-client';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { orderItem } from '@/lib/order/test-fixtures';
import { pickingBatch } from '@/lib/picking/test-fixtures';
import type { PickingBatch } from '@/lib/picking/types';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import {
  ALL_HELD_ELSEWHERE_NOTICE,
  BATCH_CLOSED_NOTICE,
  CLOSE_CONFLICT_NOTICE,
  CLOSE_UNKNOWN_NOTICE,
  CREATE_RACE_NOTICE,
  HOLDINGS_FAILED,
  NO_OPEN_HOLDING,
} from '@/lib/picking/workbench';
import { PickingBatchPanel } from './PickingBatchPanel';
import { PickingWorkbench } from './PickingWorkbench';

const { apiFetch } = vi.hoisted(() => ({ apiFetch: vi.fn() }));
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
}));
vi.mock('next/link', () => ({
  default: ({ children, ...props }: ComponentProps<'a'>) => <a {...props}>{children}</a>,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn() }) }));

const BATCH_PATH = '/api/v1/admin/deliveries/picking-batches/9';
const CLOSURE_PATH = `${BATCH_PATH}/closure`;
const ORDER_CHECK_PATH = `${BATCH_PATH}/orders/1/checks`;
const HOLDINGS_PREFIX = '/api/v1/admin/deliveries/picking-batches/holdings?orderIds=';
const CLOSED_AT = '2026-11-01T03:00:00Z';

const closedBatch = (base: PickingBatch = pickingBatch()): PickingBatch => ({
  ...base,
  version: base.version + 1,
  closedAt: CLOSED_AT,
  orders: base.orders.map((order) => ({ ...order, holding: false })),
});

/** 담긴 묶음 조회는 요청한 주문마다 `held` 의 값(없으면 null)을 돌려준다 */
function route(options: {
  detail: () => PickingBatch;
  close?: () => PickingBatch;
  check?: () => PickingBatch;
  held?: Record<string, string | null>;
  holdingsFail?: boolean;
}) {
  apiFetch.mockImplementation(async (path: string, init?: { method?: string }) => {
    if (path === BATCH_PATH && !init?.method) return options.detail();
    if (path === CLOSURE_PATH && init?.method === 'POST') {
      if (!options.close) throw new Error('닫기 응답 없음');
      return options.close();
    }
    if (path === ORDER_CHECK_PATH && init?.method === 'POST') {
      if (!options.check) throw new Error('검수 응답 없음');
      return options.check();
    }
    if (path.startsWith(HOLDINGS_PREFIX)) {
      if (options.holdingsFail) throw new ApiError('unavailable', 503, null, null);
      const orderIds = path.slice(HOLDINGS_PREFIX.length).split(',');
      return {
        holdings: orderIds.map((orderId) => ({
          orderId,
          batchId: options.held?.[orderId] ?? null,
        })),
      };
    }
    // 옵션 이름용 주문 상세 — 못 읽어도 화면은 옵션 ID 로 그린다
    if (path.startsWith('/api/v1/admin/orders/')) throw new ApiError('notFound', 404, null, null);
    throw new Error(`예상하지 못한 요청 ${init?.method ?? 'GET'} ${path}`);
  });
}

let host: HTMLElement;
let root: Root;
const dialogMethods = ['showModal', 'close'] as const;
const originalDialogMethods = Object.getOwnPropertyDescriptors(HTMLDialogElement.prototype);

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  for (const method of dialogMethods) {
    Object.defineProperty(HTMLDialogElement.prototype, method, {
      configurable: true,
      value(this: HTMLDialogElement) {
        this.open = method === 'showModal';
      },
    });
  }
  apiFetch.mockReset();
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  for (const method of dialogMethods) {
    const original = originalDialogMethods[method];
    if (original) Object.defineProperty(HTMLDialogElement.prototype, method, original);
    else Reflect.deleteProperty(HTMLDialogElement.prototype, method);
  }
  vi.unstubAllGlobals();
});

const render = (canClose: boolean | null) =>
  act(async () => root.render(<PickingWorkbench batchId="9" canClose={canClose} />));
const button = (label: string) =>
  [...host.querySelectorAll('button')].find((item) => item.textContent === label);
const click = (target: HTMLElement) => act(async () => target.click());
/** 닫은 뒤 초점 이동(setTimeout 0)까지 흘려 보낸다 */
const flushTimers = () => act(async () => new Promise((resolve) => setTimeout(resolve, 0)));
const detailReads = () => apiFetch.mock.calls.filter(([path]) => path === BATCH_PATH).length;
const calls = (path: string) =>
  apiFetch.mock.calls.filter(([called]) => (called as string).startsWith(path));

describe('출고 묶음 닫기', () => {
  it('권한이 없으면(STAFF) 닫기 버튼을 숨기고, 역할을 모르면 숨기지 않는다', async () => {
    route({ detail: () => pickingBatch() });
    await render(false);
    expect(host.textContent).toContain('출고 작업대');
    expect(button('출고 묶음 닫기')).toBeUndefined();

    await render(null);
    expect(button('출고 묶음 닫기')).toBeDefined();
  });

  it('확인 대화상자에서 취소하면 보내지 않고, 확인하면 한 번 보내 닫힌 묶음으로 바꿔 그린다', async () => {
    route({ detail: () => pickingBatch(), close: () => closedBatch() });
    await render(true);

    await click(button('출고 묶음 닫기')!);
    const dialog = host.querySelector('dialog')!;
    expect(dialog.open).toBe(true);
    expect(dialog.textContent).toContain('닫으면 되돌릴 수 없고');
    expect(document.activeElement?.textContent).toBe('취소');
    await click(button('취소')!);
    expect(host.querySelector('dialog')).toBeNull();
    expect(calls(CLOSURE_PATH)).toHaveLength(0);

    await click(button('출고 묶음 닫기')!);
    await click(button('묶음 닫기')!);
    expect(calls(CLOSURE_PATH)).toHaveLength(1);
    expect(calls(CLOSURE_PATH)[0]?.[1]).toEqual({ method: 'POST' });
    expect(host.textContent).toContain('닫힌 출고 묶음');
    expect(host.querySelector('time')?.getAttribute('datetime')).toBe(CLOSED_AT);
    expect(button('출고 묶음 닫기')).toBeUndefined();
  });

  it('결과를 모르면 자동으로 다시 보내지 않고 상세를 다시 읽어 닫혔는지 보인다', async () => {
    // 서버는 닫았지만 응답을 잃었다
    let closed = false;
    route({
      detail: () => (closed ? closedBatch() : pickingBatch()),
      close: () => {
        closed = true;
        throw new ApiError('unknownOutcome', 504, null, null);
      },
    });
    await render(true);

    await click(button('출고 묶음 닫기')!);
    await click(button('묶음 닫기')!);
    expect(calls(CLOSURE_PATH)).toHaveLength(1);
    expect(host.textContent).toContain(CLOSE_UNKNOWN_NOTICE);
    expect(host.textContent).toContain('닫힌 출고 묶음');
    expect(detailReads()).toBe(2);
    // 다시 읽은 묶음이 닫혀 있으면 성공 때처럼 닫힌 묶음 안내로 초점을 옮긴다
    await flushTimers();
    expect(document.activeElement?.id).toBe('picking-closed');
  });

  it('확인 버튼을 연달아 눌러도 닫기는 한 번만 보낸다', async () => {
    route({ detail: () => pickingBatch(), close: () => closedBatch() });
    await render(true);
    await click(button('출고 묶음 닫기')!);
    const confirm = button('묶음 닫기')!;
    await act(async () => {
      confirm.click();
      confirm.click();
    });
    expect(calls(CLOSURE_PATH)).toHaveLength(1);
    expect(host.textContent).toContain('닫힌 출고 묶음');
  });

  it('저장 충돌(037)이면 안내하고 상세 · 담긴 묶음을 다시 읽으며, 열려 있으면 닫기 버튼이 남는다', async () => {
    const base = pickingBatch();
    const withDisplaced = {
      ...base,
      orders: base.orders.map((order) =>
        order.orderId === '1' ? { ...order, holding: false } : order,
      ),
    };
    route({
      detail: () => withDisplaced,
      close: () => {
        throw new ApiError('conflict', 409, 'DELIVERY_037', '충돌');
      },
      held: { '1': '12' },
    });
    await render(true);
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(1);

    await click(button('출고 묶음 닫기')!);
    await click(button('묶음 닫기')!);
    expect(calls(CLOSURE_PATH)).toHaveLength(1);
    expect(host.textContent).toContain(CLOSE_CONFLICT_NOTICE);
    expect(detailReads()).toBe(2);
    // 대상이 같아도 상세를 다시 읽으면 담긴 묶음도 다시 읽는다
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(2);
    expect(button('출고 묶음 닫기')?.disabled).toBe(false);
    expect(host.textContent).not.toContain('닫힌 출고 묶음');
  });

  it('403 이면 작업대를 그대로 두고 줄 문구로 알린다(다시 읽지 않는다)', async () => {
    route({
      detail: () => pickingBatch(),
      close: () => {
        throw new ApiError('forbidden', 403, 'SECURITY_005', '권한');
      },
    });
    await render(null);
    await click(button('출고 묶음 닫기')!);
    await click(button('묶음 닫기')!);
    expect(host.textContent).toContain(FORBIDDEN_INLINE);
    expect(host.textContent).toContain('피킹 목록');
    expect(host.textContent).toContain('주문별 포장 검수');
    expect(detailReads()).toBe(1);
  });
});

describe('단건 검수 409 DELIVERY_043', () => {
  it('닫힌 묶음 안내와 함께 상세를 다시 읽어 닫힌 묶음으로 바꿔 그린다', async () => {
    let closed = false;
    route({
      detail: () => (closed ? closedBatch() : pickingBatch()),
      check: () => {
        closed = true;
        throw new ApiError('conflict', 409, 'DELIVERY_043', '닫힘');
      },
    });
    await render(true);
    const input = host.querySelector<HTMLInputElement>('input')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, '2');
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await click(button('이 주문 검수')!);
    expect(calls(ORDER_CHECK_PATH)).toHaveLength(1);
    expect(host.textContent).toContain(BATCH_CLOSED_NOTICE);
    expect(detailReads()).toBe(2);
    expect(host.textContent).toContain('닫힌 출고 묶음');
    expect(button('출고 묶음 닫기')).toBeUndefined();
    expect(button('이 주문 검수')?.disabled).toBe(true);
  });
});

describe('닫힌 묶음 · 점유 표시', () => {
  it('닫힌 묶음은 닫은 시각을 보이고 검수 입력 · 일괄 검수를 막고 완료 배너를 숨긴다', async () => {
    route({ detail: () => closedBatch(pickingBatch({ inspectionComplete: true })) });
    await render(true);
    expect(host.textContent).toContain('닫힌 출고 묶음');
    expect(host.textContent).toContain('조회와 피킹 목록(인쇄 · CSV)만 됩니다');
    expect(host.textContent).not.toContain('모든 주문의 포장 검수를 마쳤습니다');
    expect(button('출고 묶음 닫기')).toBeUndefined();
    expect(button('수량 넣은 주문 모두 검수')?.disabled).toBe(true);
    expect(button('CSV 받기')?.disabled).toBe(false);
    const inputs = [...host.querySelectorAll('input')];
    expect(inputs.length).toBeGreaterThan(0);
    expect(inputs.every((input) => input.disabled)).toBe(true);
    // 닫힌 묶음의 holding=false 는 밀린 주문이 아니라 담긴 묶음을 찾지 않는다
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(0);
  });

  it('다른 묶음에 있어 빠진 주문과 점유하지 않는 주문을 합쳐 담긴 묶음을 한 번만 읽고 링크한다', async () => {
    const base = pickingBatch();
    route({
      detail: () => ({
        ...base,
        orders: base.orders.map((order) =>
          order.orderId === '1' ? { ...order, holding: false } : order,
        ),
        exclusions: [
          ...base.exclusions,
          {
            orderId: '5',
            reason: { code: 'IN_ANOTHER_BATCH', name: '다른 출고 묶음에 있음', description: '' },
          },
        ],
      }),
      held: { '1': '12', '5': null },
    });
    await render(true);
    expect(calls(HOLDINGS_PREFIX).map(([path]) => path)).toEqual([`${HOLDINGS_PREFIX}1,5`]);
    expect(host.textContent).toContain('이 묶음에서는 검수할 수 없습니다');
    expect(host.querySelector('a[href="/picking/12"]')).not.toBeNull();
    expect(host.textContent).toContain('다른 출고 묶음에 있음');
    expect(host.textContent).toContain(NO_OPEN_HOLDING);
    // 점유하지 않는 주문 카드에는 수량 칸이 없다(점유 주문 2 는 검수 완료라 칸이 없다)
    expect(host.querySelectorAll('input')).toHaveLength(0);
  });

  it('담긴 묶음 조회가 실패하면 링크 없이 사유와 안내만 보인다', async () => {
    route({
      detail: () =>
        pickingBatch({
          exclusions: [
            {
              orderId: '5',
              reason: { code: 'IN_ANOTHER_BATCH', name: '다른 출고 묶음에 있음', description: '' },
            },
          ],
        }),
      holdingsFail: true,
    });
    await render(true);
    expect(host.textContent).toContain('다른 출고 묶음에 있음');
    expect(host.textContent).toContain(HOLDINGS_FAILED);
    expect(host.querySelector('a[href^="/picking/"]')).toBeNull();
  });
});

describe('묶음 만들기 409 DELIVERY_041 · 042', () => {
  const panel = (orderIds: string[]) =>
    act(async () =>
      root.render(
        <PickingBatchPanel
          selected={orderIds.map((orderId) => orderItem({ orderId }))}
          onDenied={vi.fn()}
        />,
      ),
    );
  const createFails = (code: string) =>
    apiFetch.mockImplementation(async (path: string, init?: { method?: string }) => {
      if (init?.method === 'POST') throw new ApiError('conflict', 409, code, '거절');
      if (path.startsWith(HOLDINGS_PREFIX)) {
        // 1 은 다른 묶음이 점유, 2 는 그사이 닫힘, 3 은 상태로 빠져 담긴 적 없음 — 둘 다 null
        return {
          holdings: [
            { orderId: '1', batchId: '12' },
            { orderId: '2', batchId: null },
            { orderId: '3', batchId: null },
          ],
        };
      }
      throw new Error(`예상하지 못한 요청 ${path}`);
    });

  it('담을 수 있는 주문이 모두 다른 묶음이면 담긴 묶음을 한 번 읽어 주문별 링크를, 점유 없는 주문은 중립 안내를 보인다', async () => {
    createFails('DELIVERY_041');
    await panel(['1', '2', '3']);
    await click(button('출고 묶음 만들기')!);
    expect(apiFetch.mock.calls.filter(([, init]) => init?.method === 'POST')).toHaveLength(1);
    expect(calls(HOLDINGS_PREFIX).map(([path]) => path)).toEqual([`${HOLDINGS_PREFIX}1,2,3`]);
    expect(host.textContent).toContain(ALL_HELD_ELSEWHERE_NOTICE);
    expect(host.querySelectorAll('a[href^="/picking/"]')).toHaveLength(1);
    expect(host.querySelector('a[href="/picking/12"]')).not.toBeNull();
    // 상태로 빠진 주문(3)도 null 이라 "다시 만들 수 있다" 고 단정하지 않는다
    const rows = [...host.querySelectorAll('li')].map((item) => item.textContent);
    expect(rows.filter((text) => text?.includes(NO_OPEN_HOLDING))).toHaveLength(2);
    expect(host.textContent).not.toContain('다시 만들 수 있');
    expect(button('출고 묶음 만들기')?.disabled).toBe(false);

    // 고른 주문이 바뀌면 앞선 안내와 링크를 비운다
    await panel(['1', '2']);
    expect(host.textContent).not.toContain(ALL_HELD_ELSEWHERE_NOTICE);
    expect(host.querySelector('a[href^="/picking/"]')).toBeNull();
    await panel(['1', '2', '3']);
    expect(host.textContent).not.toContain(ALL_HELD_ELSEWHERE_NOTICE);
  });

  it('동시 생성 경합(042)은 잠시 뒤 다시 하라고만 안내하고 담긴 묶음을 읽지 않는다', async () => {
    createFails('DELIVERY_042');
    await panel(['1']);
    await click(button('출고 묶음 만들기')!);
    expect(host.textContent).toContain(CREATE_RACE_NOTICE);
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(0);
    expect(apiFetch.mock.calls.filter(([, init]) => init?.method === 'POST')).toHaveLength(1);
  });
});
