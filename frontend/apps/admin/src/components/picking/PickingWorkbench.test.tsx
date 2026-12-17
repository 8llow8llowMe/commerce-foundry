// @vitest-environment jsdom
import { ApiError } from '@cf/api-client';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { orderItem } from '@/lib/order/test-fixtures';
import { pickingBatch } from '@/lib/picking/test-fixtures';
import type { BulkCheckResponse, PickingBatch } from '@/lib/picking/types';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import {
  ALL_HELD_ELSEWHERE_NOTICE,
  BATCH_CLOSED_NOTICE,
  BULK_CLOSED_NOTICE,
  BULK_RETRY_CLOSED_NOTICE,
  CLOSE_CONFLICT_NOTICE,
  CLOSE_UNKNOWN_NOTICE,
  CREATE_RACE_NOTICE,
  HOLDINGS_FAILED,
  HOLDINGS_RETRY,
  HOLDINGS_SESSION_EXPIRED,
  NO_OPEN_HOLDING,
  NOT_HOLDING_NOTICE,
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
const BULK_CHECK_PATH = `${BATCH_PATH}/checks`;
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
  bulk?: () => BulkCheckResponse;
  held?: Record<string, string | null>;
  holdingsFail?: boolean;
  /** 담긴 묶음 조회 실패의 오류 — 없으면 503 */
  holdingsError?: ApiError;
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
    if (path === BULK_CHECK_PATH && init?.method === 'POST') {
      if (!options.bulk) throw new Error('일괄 검수 응답 없음');
      return options.bulk();
    }
    if (path.startsWith(HOLDINGS_PREFIX)) {
      if (options.holdingsFail)
        throw options.holdingsError ?? new ApiError('unavailable', 503, null, null);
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
/** 첫 수량 칸에 글자를 넣는다(주문 1) */
const typeFirstCount = async (text: string) => {
  const input = host.querySelector<HTMLInputElement>('input')!;
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, text);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
};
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
    // 묶음이 열린 채라 초점을 다시 켜진 닫기 버튼으로 되돌린다
    const closeButton = button('출고 묶음 닫기')!;
    expect(closeButton.disabled).toBe(false);
    expect(document.activeElement).toBe(closeButton);
  });

  it('미검수 · 실패 주문이 남아 있으면 확인 대화상자에 경고 한 줄을 보이고 설명으로 읽히게 한다', async () => {
    // 주문 1 미검수 · 주문 2 검수 완료(기본 픽스처)
    route({ detail: () => pickingBatch() });
    await render(true);
    await click(button('출고 묶음 닫기')!);
    const dialog = host.querySelector('dialog')!;
    const warning =
      '검수하지 않은 주문 1건이 남아 있습니다. 닫으면 이 묶음에서는 더 검수할 수 없습니다.';
    expect(dialog.textContent).toContain(warning);
    const described = dialog.getAttribute('aria-describedby')!.split(' ');
    expect(described).toHaveLength(2);
    expect(described.map((id) => document.getElementById(id)?.textContent)).toContain(warning);
  });

  it('모든 주문의 검수를 마쳤으면 경고 없이 묻는다', async () => {
    const base = pickingBatch();
    route({
      detail: () => ({
        ...base,
        inspectionComplete: true,
        orders: base.orders.map((order) => ({ ...order, checked: true })),
      }),
    });
    await render(true);
    await click(button('출고 묶음 닫기')!);
    const dialog = host.querySelector('dialog')!;
    expect(dialog.textContent).not.toContain('남아 있습니다');
    expect(dialog.getAttribute('aria-describedby')!.split(' ')).toHaveLength(1);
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

describe('일괄 검수', () => {
  it('409 DELIVERY_043 이면 일괄 닫힘 안내와 함께 상세를 다시 읽어 닫힌 묶음으로 바꿔 그린다', async () => {
    let closed = false;
    route({
      detail: () => (closed ? closedBatch() : pickingBatch()),
      bulk: () => {
        closed = true;
        throw new ApiError('conflict', 409, 'DELIVERY_043', '닫힘');
      },
    });
    await render(true);
    await typeFirstCount('2');
    await click(button('수량 넣은 주문 모두 검수')!);
    expect(calls(BULK_CHECK_PATH)).toHaveLength(1);
    expect(host.textContent).toContain(BULK_CLOSED_NOTICE);
    expect(detailReads()).toBe(2);
    expect(host.textContent).toContain('닫힌 출고 묶음');
    expect(host.textContent).not.toContain('일괄 검수 1건');
    expect(button('수량 넣은 주문 모두 검수')?.disabled).toBe(true);
    expect(button('출고 묶음 닫기')).toBeUndefined();
  });

  it('저장이 겹친 주문을 다시 보낼 때 대상이 같으면 담긴 묶음은 보낸 뒤 한 번만 다시 읽는다', async () => {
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
      bulk: () => ({
        batchId: '9',
        results: [
          {
            orderId: '1',
            successful: false,
            retryable: true,
            reason: { code: 'CONFLICT', name: '저장 충돌', description: '' },
          },
        ],
      }),
      held: { '5': '12' },
    });
    await render(true);
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(1);
    await typeFirstCount('2');
    await click(button('수량 넣은 주문 모두 검수')!);
    expect(detailReads()).toBe(2);
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(2);

    await click(button('저장이 겹친 1건만 다시 보내기')!);
    expect(calls(BULK_CHECK_PATH)).toHaveLength(2);
    // 보내기 전 · 뒤 두 번 상세를 읽지만 담긴 묶음은 보낸 뒤 한 번만
    expect(detailReads()).toBe(4);
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(3);
    expect(host.querySelector('a[href="/picking/12"]')).not.toBeNull();
  });

  /** 주문 1 충돌(다시 보내기 대상)로 끝나는 일괄 검수 — 다시 보내기 전 상세(세 번째 읽기)를 `third` 로 바꾼다 */
  const conflictThen = (third: () => PickingBatch, retry?: () => BulkCheckResponse) => {
    let reads = 0;
    let bulks = 0;
    route({
      detail: () => (++reads >= 3 ? third() : pickingBatch()),
      bulk: () => {
        bulks += 1;
        if (bulks > 1 && retry) return retry();
        return {
          batchId: '9',
          results: [
            {
              orderId: '1',
              successful: false,
              retryable: true,
              reason: { code: 'DELIVERY_037', name: '다시 시도', description: '' },
            },
          ],
        };
      },
    });
  };

  it('다시 보내기 전에 읽은 상세가 그사이 닫혔으면 보내지 않고 닫힌 묶음으로 보인다', async () => {
    conflictThen(() => closedBatch());
    await render(true);
    await typeFirstCount('2');
    await click(button('수량 넣은 주문 모두 검수')!);
    await click(button('저장이 겹친 1건만 다시 보내기')!);
    expect(calls(BULK_CHECK_PATH)).toHaveLength(1);
    expect(detailReads()).toBe(3);
    expect(host.textContent).toContain(BULK_RETRY_CLOSED_NOTICE);
    expect(host.textContent).toContain('닫힌 출고 묶음');
    expect(button('저장이 겹친 1건만 다시 보내기')).toBeUndefined();
  });

  it('다시 보내기 전에 읽은 상세에서 밀린 주문은 빼고, 남는 게 없으면 보내지 않고 담긴 묶음을 읽는다', async () => {
    const base = pickingBatch();
    conflictThen(() => ({
      ...base,
      orders: base.orders.map((order) =>
        order.orderId === '1' ? { ...order, holding: false } : order,
      ),
    }));
    await render(true);
    await typeFirstCount('2');
    await click(button('수량 넣은 주문 모두 검수')!);
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(0);
    await click(button('저장이 겹친 1건만 다시 보내기')!);
    expect(calls(BULK_CHECK_PATH)).toHaveLength(1);
    // 미룬 담긴 묶음 읽기는 보내지 않았으니 여기서 한 번
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(1);
    expect(host.textContent).toContain('이 묶음에서는 검수할 수 없습니다');
  });

  it('다시 보내기가 400 으로 거절돼 상세를 다시 읽지 않으면 미룬 담긴 묶음 읽기를 한 번 한다', async () => {
    const withExcluded = () =>
      pickingBatch({
        exclusions: [
          {
            orderId: '5',
            reason: { code: 'IN_ANOTHER_BATCH', name: '다른 출고 묶음에 있음', description: '' },
          },
        ],
      });
    let reads = 0;
    let bulks = 0;
    route({
      detail: () => {
        reads += 1;
        return withExcluded();
      },
      bulk: () => {
        bulks += 1;
        if (bulks > 1)
          throw new ApiError('validation', 400, 'DELIVERY_152', '검수 수량이 잘못됐습니다');
        return {
          batchId: '9',
          results: [
            {
              orderId: '1',
              successful: false,
              retryable: true,
              reason: { code: 'DELIVERY_037', name: '다시 시도', description: '' },
            },
          ],
        };
      },
      held: { '5': '12' },
    });
    await render(true);
    await typeFirstCount('2');
    await click(button('수량 넣은 주문 모두 검수')!);
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(2);
    await click(button('저장이 겹친 1건만 다시 보내기')!);
    expect(calls(BULK_CHECK_PATH)).toHaveLength(2);
    expect(reads).toBe(3);
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(3);
  });
});

describe('밀린 주문(holding=false)', () => {
  it('단건 검수 409 044 면 안내와 함께 상세를 다시 읽고, 입력해 둔 수량이 있어도 일괄 검수에서 뺀다', async () => {
    const base = pickingBatch();
    const third = {
      orderId: '4',
      status: 'PREPARING',
      countryCode: 'KR',
      holding: true,
      checked: false,
      quantities: [{ skuId: '11', quantity: 1 }],
    };
    let displaced = false;
    route({
      detail: () => ({
        ...base,
        orders: [...base.orders, third].map((order) =>
          displaced && order.orderId === '1' ? { ...order, holding: false } : order,
        ),
      }),
      check: () => {
        displaced = true;
        throw new ApiError('conflict', 409, 'DELIVERY_044', '점유 아님');
      },
      bulk: () => ({
        batchId: '9',
        results: [
          {
            orderId: '4',
            successful: true,
            retryable: false,
            reason: { code: 'NONE', name: '성공', description: '' },
          },
        ],
      }),
      held: { '1': '12' },
    });
    await render(true);
    // 주문 1 · 주문 4 둘 다 수량을 넣는다
    const inputs = [...host.querySelectorAll<HTMLInputElement>('input')];
    expect(inputs).toHaveLength(2);
    for (const input of inputs)
      await act(async () => {
        Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, '1');
        input.dispatchEvent(new Event('input', { bubbles: true }));
      });

    await click(button('이 주문 검수')!);
    expect(calls(ORDER_CHECK_PATH)).toHaveLength(1);
    expect(host.textContent).toContain(NOT_HOLDING_NOTICE);
    expect(detailReads()).toBe(2);
    expect(host.textContent).toContain('이 묶음에서는 검수할 수 없습니다');
    expect(host.querySelector('a[href="/picking/12"]')).not.toBeNull();

    await click(button('수량 넣은 주문 모두 검수')!);
    const [[, init]] = calls(BULK_CHECK_PATH) as [
      [string, { json: { items: { orderId: string }[] } }],
    ];
    expect(init.json.items.map((item) => item.orderId)).toEqual(['4']);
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

  it('담긴 묶음 조회가 401 이면 로그인 화면으로 보내지 않고 다시 로그인한 뒤 "다시 확인" 하라고 안내한다', async () => {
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
      holdingsError: new ApiError('unauthorized', 401, null, null),
    });
    await render(true);
    expect(host.textContent).toContain(HOLDINGS_SESSION_EXPIRED);
    expect(host.textContent).toContain('로그인이 만료되어');
    expect(button(HOLDINGS_RETRY)).toBeDefined();
    expect(host.textContent).toContain('주문별 포장 검수');
  });

  it('담긴 묶음 조회 실패 뒤 "다시 확인" 은 담긴 묶음만 한 번 다시 읽고(여러 행을 눌러도) 읽는 동안 확인 중으로 보인다', async () => {
    const base = pickingBatch();
    const detail = () => ({
      ...base,
      orders: base.orders.map((order) =>
        order.orderId === '1' ? { ...order, holding: false } : order,
      ),
      exclusions: [
        {
          orderId: '5',
          reason: { code: 'IN_ANOTHER_BATCH', name: '다른 출고 묶음에 있음', description: '' },
        },
      ],
    });
    route({ detail, holdingsFail: true });
    await render(true);
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(1);
    // 빠진 주문 줄과 밀린 주문 카드에 하나씩
    const retries = [...host.querySelectorAll('button')].filter(
      (item) => item.textContent === HOLDINGS_RETRY,
    );
    expect(retries).toHaveLength(2);
    expect(retries.every((item) => item.type === 'button')).toBe(true);

    // 이번에는 성공하되, 응답을 붙잡아 읽는 중 화면을 본다
    route({ detail, held: { '1': '12', '5': '13' } });
    const routed = apiFetch.getMockImplementation()!;
    let release!: () => void;
    const gate = new Promise<void>((resolve) => (release = resolve));
    apiFetch.mockImplementation(async (path: string, init?: { method?: string }) => {
      if (path.startsWith(HOLDINGS_PREFIX)) await gate;
      return routed(path, init);
    });
    await act(async () => {
      retries[0]!.click();
      retries[1]!.click();
    });
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(2);
    expect(detailReads()).toBe(1);
    expect(host.textContent).toContain('담긴 묶음 확인 중…');
    expect(button(HOLDINGS_RETRY)).toBeUndefined();

    await act(async () => release());
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(2);
    expect(host.querySelector('a[href="/picking/12"]')).not.toBeNull();
    expect(host.querySelector('a[href="/picking/13"]')).not.toBeNull();
    expect(host.textContent).not.toContain(HOLDINGS_FAILED);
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

  it('041 뒤 담긴 묶음 조회가 실패하면 "다시 확인" 으로 조회만 다시 해 링크를 보인다(연달아 눌러도 한 번)', async () => {
    let holdingsReads = 0;
    apiFetch.mockImplementation(async (path: string, init?: { method?: string }) => {
      if (init?.method === 'POST') throw new ApiError('conflict', 409, 'DELIVERY_041', '거절');
      if (path.startsWith(HOLDINGS_PREFIX)) {
        holdingsReads += 1;
        if (holdingsReads === 1) throw new ApiError('unavailable', 503, null, null);
        return { holdings: [{ orderId: '1', batchId: '12' }] };
      }
      throw new Error(`예상하지 못한 요청 ${path}`);
    });
    await panel(['1']);
    await click(button('출고 묶음 만들기')!);
    expect(host.textContent).toContain(ALL_HELD_ELSEWHERE_NOTICE);
    expect(host.textContent).toContain(HOLDINGS_FAILED);
    expect(host.querySelector('a[href^="/picking/"]')).toBeNull();

    const retry = button(HOLDINGS_RETRY)!;
    expect(retry.type).toBe('button');
    await act(async () => {
      retry.click();
      retry.click();
    });
    expect(calls(HOLDINGS_PREFIX)).toHaveLength(2);
    // 묶음은 다시 만들지 않는다
    expect(apiFetch.mock.calls.filter(([, init]) => init?.method === 'POST')).toHaveLength(1);
    expect(host.querySelector('a[href="/picking/12"]')).not.toBeNull();
    expect(host.textContent).not.toContain(HOLDINGS_FAILED);
    expect(host.textContent).toContain(ALL_HELD_ELSEWHERE_NOTICE);
  });
});
