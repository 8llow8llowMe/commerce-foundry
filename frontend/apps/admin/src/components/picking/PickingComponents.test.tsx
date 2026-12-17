import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { orderItem } from '@/lib/order/test-fixtures';
import { pickingBatch } from '@/lib/picking/test-fixtures';
import { HOLDINGS_FAILED, HOLDINGS_RETRY, NO_OPEN_HOLDING } from '@/lib/picking/workbench';
import { DisplacedOrdersNote } from './DisplacedOrdersNote';
import type { HeldBatch } from './HeldBatchLink';
import { OrderCheckCard } from './OrderCheckCard';
import { PickingBatchPanel } from './PickingBatchPanel';

vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn() }) }));

const noop = () => {};

describe('OrderCheckCard', () => {
  const batch = pickingBatch({
    checks: [
      {
        orderId: '1',
        successful: false,
        reason: { code: 'SHORTAGE', name: '수량 부족', description: '1개 모자랍니다' },
        quantities: [],
      },
    ],
  });

  it('미검수 · 실패 주문은 주문 수량 옆에 센 수량 칸 · 마지막 실패 사유 · 다른 옵션 고르기를 보인다', () => {
    const html = renderToStaticMarkup(
      <OrderCheckCard
        batch={batch}
        order={batch.orders[0]!}
        labels={{ '10': '저고리 · M', '11': '치마' }}
        counts={{ '10': '1' }}
        extraSkuIds={[]}
        errors={{ '10': '정수로 입력해 주세요.' }}
        busy={false}
        onCount={noop}
        onAddExtra={noop}
        onCheck={noop}
      />,
    );
    expect(html).toContain('검수 실패');
    expect(html).toContain('마지막 검수: 수량 부족 — 1개 모자랍니다');
    expect(html).toContain('저고리 · M');
    expect(html).toContain('value="1"');
    expect(html).toContain('aria-invalid="true"');
    expect(html).toContain('정수로 입력해 주세요.');
    // 주문에 없는 묶음 옵션(11)만 고를 수 있다
    expect(html).toContain('<option value="11">치마</option>');
    expect(html).not.toContain('<option value="10">');
    expect(html).toContain('이 주문 검수');
  });

  it('주문에 없는 옵션을 고르면 줄로 붙고, 검수 완료 주문은 입력 없이 안내만 보인다', () => {
    const extra = renderToStaticMarkup(
      <OrderCheckCard
        batch={batch}
        order={batch.orders[0]!}
        labels={{}}
        counts={{}}
        extraSkuIds={['11']}
        errors={{}}
        busy
        onCount={noop}
        onAddExtra={noop}
        onCheck={noop}
      />,
    );
    expect(extra).toContain('주문에 없는 옵션');
    expect(extra).toContain('옵션 ID 11');
    expect(extra).toContain('검수 중…');

    const done = renderToStaticMarkup(
      <OrderCheckCard
        batch={batch}
        order={batch.orders[1]!}
        labels={{}}
        counts={{}}
        extraSkuIds={[]}
        errors={{}}
        busy={false}
        onCount={noop}
        onAddExtra={noop}
        onCheck={noop}
      />,
    );
    expect(done).toContain('검수 완료');
    expect(done).not.toContain('<input');
  });
});

describe('OrderCheckCard — 닫힘 · 점유(#742)', () => {
  const card = (batch: ReturnType<typeof pickingBatch>, held?: HeldBatch) =>
    renderToStaticMarkup(
      <OrderCheckCard
        batch={batch}
        order={batch.orders[0]!}
        labels={{}}
        counts={{ '10': '2' }}
        extraSkuIds={[]}
        errors={{}}
        busy={false}
        onCount={noop}
        onAddExtra={noop}
        onCheck={noop}
        held={held}
      />,
    );
  const displaced = (base = pickingBatch()) =>
    pickingBatch({
      orders: base.orders.map((order) =>
        order.orderId === '1' ? { ...order, holding: false } : order,
      ),
    });

  it('열린 묶음이 점유하지 않는 주문은 입력 · 버튼 대신 안내와 담긴 묶음 링크를 보인다', () => {
    const html = card(displaced(), { kind: 'ok', batchId: '12' });
    expect(html).toContain('이 묶음에서는 검수할 수 없습니다');
    expect(html).toContain('href="/picking/12"');
    expect(html).not.toContain('<input');
    expect(html).not.toContain('이 주문 검수');
  });

  it('담긴 열린 묶음이 없으면 빈 링크 대신 주문 상태 확인 안내(재생성 단정 없음), 조회 실패면 링크 없이 안내만', () => {
    const none = card(displaced(), { kind: 'ok', batchId: null });
    expect(none).toContain(NO_OPEN_HOLDING);
    expect(none).toContain('주문 상태를 확인해 주세요');
    expect(none).not.toContain('다시 만들 수 있');
    expect(none).not.toContain('href=');
    const failed = card(displaced(), { kind: 'failed' });
    expect(failed).toContain(HOLDINGS_FAILED);
    expect(failed).not.toContain('href=');
    // 다시 읽을 방법(onRetryHeld)을 주지 않으면 버튼 없이 사유만
    expect(failed).not.toContain(HOLDINGS_RETRY);
  });

  it('닫는 중(busy 이지만 검수가 아님)이면 버튼을 막되 "검수 중…" 으로 바꾸지 않는다', () => {
    const html = renderToStaticMarkup(
      <OrderCheckCard
        batch={pickingBatch()}
        order={pickingBatch().orders[0]!}
        labels={{}}
        counts={{}}
        extraSkuIds={[]}
        errors={{}}
        busy
        checking={false}
        onCount={noop}
        onAddExtra={noop}
        onCheck={noop}
      />,
    );
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*>이 주문 검수<\/button>/);
    expect(html).not.toContain('검수 중…');
  });

  it('밀린 주문이 있는 열린 묶음은 피킹 목록 위 한 줄로 그 수량이 포함됐다고 알리고, 없으면 그리지 않는다', () => {
    const html = renderToStaticMarkup(<DisplacedOrdersNote batch={displaced()} />);
    expect(html).toContain('이 묶음에서 검수할 수 없는 주문 1건의 수량이 포함돼 있습니다');
    expect(html).toContain('이 목록으로 꺼내지 말고');
    expect(html).toContain('출고 관리 권한으로 이 묶음을 닫을 수 있습니다');
    expect(renderToStaticMarkup(<DisplacedOrdersNote batch={pickingBatch()} />)).toBe('');
  });

  it('닫힌 묶음은 holding=false 여도 밀린 주문 안내가 아니라 입력 · 버튼을 막는다', () => {
    const closed = pickingBatch({
      closedAt: '2026-11-01T03:00:00Z',
      orders: pickingBatch().orders.map((order) => ({ ...order, holding: false })),
    });
    const html = card(closed);
    expect(html).toContain('닫힌 출고 묶음이라 검수할 수 없습니다.');
    expect(html).not.toContain('이 묶음에서는 검수할 수 없습니다');
    expect(html).toMatch(/<input[^>]*disabled=""/);
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*>이 주문 검수<\/button>/);
    expect(html).not.toContain('다른 옵션 고르기');
  });
});

describe('PickingBatchPanel', () => {
  it('고른 주문이 없으면 버튼을 막고, 20건을 넘으면 오류를 보인다', () => {
    const empty = renderToStaticMarkup(<PickingBatchPanel selected={[]} onDenied={noop} />);
    expect(empty).toContain('disabled=""');
    expect(empty).toContain('data-tour="order-picking"');

    const many = Array.from({ length: 21 }, (_, index) => orderItem({ orderId: String(index) }));
    const over = renderToStaticMarkup(<PickingBatchPanel selected={many} onDenied={noop} />);
    expect(over).toContain('고른 주문 21건');
    expect(over).toContain('20건까지 담을 수 있습니다');
    // 다시 만들어도 새 묶음이 생긴다는 옛 안내 대신 점유 규칙을 알린다
    expect(over).toContain('이미 다른 출고 묶음에 담긴 주문은 빠집니다');
  });
});
