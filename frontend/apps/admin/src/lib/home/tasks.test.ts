import { ApiError } from '@cf/api-client';
import { describe, expect, it, vi } from 'vitest';
import { loadHomeTasks } from './tasks';

const PAID = '/api/v1/admin/orders?status=PAID&page=0&size=1';
const PREPARING = '/api/v1/admin/orders?status=PREPARING&page=0&size=1';
const HANDOFF = '/api/v1/admin/support/conversations?status=WAITING_AGENT&page=0&size=1';
const REORDER = '/api/v1/admin/stocks/reorder-suggestions?status=REORDER_NOW&page=0&size=1';
const LOW_STOCK = '/api/v1/admin/stocks/low?page=0&size=1';
const FINDINGS = '/api/v1/admin/assistant/findings?status=OPEN&page=0&size=1';
const calculatedAt = '2026-11-29T10:00:00.123456Z';
const page = (totalElements: number) => ({
  totalElements,
  contents: [{ name: '목록 내용을 홈에 보내지 않는다' }],
});

describe('loadHomeTasks', () => {
  it('페이지 하나 크기로 현재 상태별 집계를 병렬 조회하고 전체 건수와 해당 목록 주소를 돌려준다', async () => {
    let resolveFirst!: (value: unknown) => void;
    const first = new Promise<unknown>((resolve) => {
      resolveFirst = resolve;
    });
    const load = vi
      .fn()
      .mockReturnValueOnce(first)
      .mockResolvedValueOnce(page(0))
      .mockResolvedValueOnce(page(21))
      .mockResolvedValueOnce({ calculatedAt, stale: false, suggestions: page(9) })
      .mockResolvedValueOnce(page(4))
      .mockResolvedValueOnce(page(6));
    const pending = loadHomeTasks('MANAGER', load);

    const options = expect.objectContaining({ cache: 'no-store', signal: expect.any(AbortSignal) });
    expect(load.mock.calls).toEqual([
      [PAID, options],
      [PREPARING, options],
      [HANDOFF, options],
      [REORDER, options],
      [LOW_STOCK, options],
      [FINDINGS, options],
    ]);

    resolveFirst(page(35));
    const results = await pending;
    expect(results.map(({ id, href, state }) => ({ id, href, state }))).toEqual([
      { id: 'paid', href: '/orders?status=PAID', state: { kind: 'ready', count: 35 } },
      { id: 'preparing', href: '/orders?status=PREPARING', state: { kind: 'ready', count: 0 } },
      {
        id: 'handoff',
        href: '/support/conversations?status=WAITING_AGENT&page=0',
        state: { kind: 'ready', count: 21 },
      },
      {
        id: 'reorder',
        href: '/stocks/reorder-suggestions?status=REORDER_NOW',
        state: { kind: 'ready', count: 9 },
      },
      { id: 'lowStock', href: '/stocks/low', state: { kind: 'ready', count: 4 } },
      { id: 'findings', href: '/assistant/findings', state: { kind: 'ready', count: 6 } },
    ]);
    expect(JSON.stringify(results)).not.toContain('목록 내용을 홈에 보내지 않는다');
  });

  it('알려진 역할에 재고 조회 권한이 없으면 요청이나 링크를 만들지 않는다', async () => {
    const load = vi.fn().mockResolvedValue(page(5));
    const results = await loadHomeTasks('STAFF', load);

    // 탐지 결과는 출고 · 주문 조회만으로도 부른다(any-of)
    expect(load.mock.calls.map(([path]) => path)).toEqual([PAID, PREPARING, HANDOFF, FINDINGS]);
    expect(results[3]).toMatchObject({ id: 'reorder', href: null, state: { kind: 'forbidden' } });
    expect(results[4]).toMatchObject({ id: 'lowStock', href: null, state: { kind: 'forbidden' } });
  });

  it('품절 임박은 재고 조회 권한이 있는 역할만 부르고 품절 임박 목록으로 잇는다', async () => {
    const load = vi.fn(async (path: string) =>
      path === REORDER ? { calculatedAt, stale: false, suggestions: page(2) } : page(7),
    );
    const results = await loadHomeTasks('MANAGER', load);

    expect(load).toHaveBeenCalledWith(LOW_STOCK, expect.anything());
    expect(results[4]).toEqual({
      id: 'lowStock',
      title: '품절 임박 SKU',
      description: expect.stringContaining('기준 수량'),
      unit: '개',
      href: '/stocks/low',
      state: { kind: 'ready', count: 7 },
    });
    expect(results[3]).toMatchObject({ title: '지금 주문이 필요한 SKU', unit: '개' });
    expect(results[0]).toMatchObject({ unit: '건', description: expect.stringContaining('결제') });
    expect(results.every(({ description }) => description.length > 0)).toBe(true);
  });

  it.each([
    { cause: new ApiError('unauthorized', 401, null, null), kind: 'unauthorized' },
    { cause: new ApiError('forbidden', 403, null, null), kind: 'forbidden' },
    { cause: new DOMException('timed out', 'TimeoutError'), kind: 'error' },
  ])('품절 임박 조회 실패를 다른 카드와 따로 구분한다 ($kind)', async ({ cause, kind }) => {
    const load = vi.fn(async (path: string) => {
      if (path === LOW_STOCK) throw cause;
      return path === REORDER ? { calculatedAt, stale: false, suggestions: page(2) } : page(1);
    });
    const results = await loadHomeTasks('OWNER', load);
    expect(results[4]?.state).toEqual({ kind });
    expect(results[3]?.state).toEqual({ kind: 'ready', count: 2 });
  });

  it('권한 힌트를 알 수 없을 때는 서버 응답을 쓰며 각 조회의 실패를 분리한다', async () => {
    const load = vi
      .fn()
      .mockRejectedValueOnce(new ApiError('unauthorized', 401, null, null))
      .mockRejectedValueOnce(new ApiError('forbidden', 403, null, null))
      .mockRejectedValueOnce(new Error('read failed'))
      .mockResolvedValueOnce({ calculatedAt, stale: false, suggestions: page(0) })
      .mockResolvedValueOnce({ contents: [] })
      .mockRejectedValueOnce(new ApiError('forbidden', 403, null, null));

    const results = await loadHomeTasks(null, load);
    expect(load).toHaveBeenCalledTimes(6);
    expect(results[0]).toMatchObject({ href: null, state: { kind: 'unauthorized' } });
    expect(results[1]).toMatchObject({ href: null, state: { kind: 'forbidden' } });
    expect(results[2]).toMatchObject({ state: { kind: 'error' } });
    expect(results[3]).toMatchObject({ state: { kind: 'ready', count: 0 } });
    expect(results[4]).toMatchObject({ state: { kind: 'error' } });
    expect(results[5]).toMatchObject({ id: 'findings', href: null, state: { kind: 'forbidden' } });
  });

  it.each(['ADMIN', 'OWNER', 'MANAGER', 'STAFF'] as const)(
    '열린 탐지 결과 수는 any-of 권한이 맞는 %s 에게 상태 OPEN 의 전체 건수로 읽고 목록으로 잇는다',
    async (role) => {
      const load = vi.fn(async (path: string) =>
        path === REORDER ? { calculatedAt, stale: false, suggestions: page(2) } : page(3),
      );
      const results = await loadHomeTasks(role, load);

      expect(load).toHaveBeenCalledWith(FINDINGS, expect.anything());
      expect(results[5]).toEqual({
        id: 'findings',
        title: '확인할 탐지 결과',
        description: expect.stringContaining('AI 운영 비서'),
        unit: '건',
        href: '/assistant/findings',
        state: { kind: 'ready', count: 3 },
      });
    },
  );

  it('탐지 결과 조회 실패는 다른 카드와 따로 표시한다', async () => {
    const load = vi.fn(async (path: string) => {
      if (path === FINDINGS) throw new ApiError('unavailable', 503, 'ASSISTANT_FINDING_501', null);
      return path === REORDER ? { calculatedAt, stale: false, suggestions: page(2) } : page(1);
    });
    const results = await loadHomeTasks('OWNER', load);
    expect(results[5]).toMatchObject({ href: '/assistant/findings', state: { kind: 'error' } });
    expect(results[0]?.state).toEqual({ kind: 'ready', count: 1 });
  });

  it.each([
    null,
    {},
    { totalElements: '0' },
    page(-1),
    page(3.5),
    page(Number.MAX_SAFE_INTEGER + 1),
  ])('목록 응답의 건수가 올바르지 않으면 모르는 상태로 남긴다 (%o)', async (response) => {
    const load = vi.fn().mockResolvedValue(page(1)).mockResolvedValueOnce(response);
    const results = await loadHomeTasks('STAFF', load);
    expect(results[0]?.state).toEqual({ kind: 'error' });
    expect(results[1]?.state).toEqual({ kind: 'ready', count: 1 });
  });

  it.each([
    { response: { calculatedAt: null, stale: true, suggestions: page(0) }, kind: 'notCalculated' },
    { response: { calculatedAt, stale: true, suggestions: page(42) }, kind: 'stale' },
    { response: { calculatedAt: '1', stale: false, suggestions: page(42) }, kind: 'error' },
    {
      response: { calculatedAt: '2026-02-30T02:00:00Z', stale: false, suggestions: page(42) },
      kind: 'error',
    },
    {
      response: { calculatedAt: '2026-11-29T10:00:00', stale: false, suggestions: page(42) },
      kind: 'error',
    },
    { response: { calculatedAt, stale: 'false', suggestions: page(42) }, kind: 'error' },
    { response: { calculatedAt, stale: false, suggestions: page(-1) }, kind: 'error' },
  ])(
    '재주문 추천의 미계산, 오래된 계산, 잘못된 값을 숫자로 표시하지 않는다 ($kind)',
    async ({ response, kind }) => {
      const load = vi.fn(async (path: string) => (path === REORDER ? response : page(1)));
      const results = await loadHomeTasks('OWNER', load);
      expect(results[3]).toMatchObject({ href: '/stocks/reorder-suggestions?status=REORDER_NOW' });
      expect(results[3]?.state).toEqual({ kind });
    },
  );
});
