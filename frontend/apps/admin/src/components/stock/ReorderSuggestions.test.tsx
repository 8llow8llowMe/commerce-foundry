// @vitest-environment jsdom

import { ApiError } from '@cf/api-client';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { JOB_POLL_INTERVAL_MS, jobApiPath } from '@/lib/job/detail';
import {
  emptyReorderSetting,
  type ReorderQuery,
  type ReorderSuggestion,
  type ReorderSuggestionList,
} from '@/lib/stock/reorder';
import {
  REORDER_EXPLANATION_PATH,
  REORDER_EXPLANATION_SESSION_CHANGED,
  reorderExplanationOperator,
} from '@/lib/stock/reorder-explanation';
import { ReorderSuggestions } from './ReorderSuggestions';

const { apiFetch, router } = vi.hoisted(() => ({
  apiFetch: vi.fn(),
  router: { replace: vi.fn() },
}));
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
}));
vi.mock('next/link', () => ({ default: (props: ComponentProps<'a'>) => <a {...props} /> }));
vi.mock('next/navigation', () => ({ useRouter: () => router }));

const endpoint = '/api/v1/admin/stocks/reorder-suggestions';
const baseQuery: ReorderQuery = { status: null, page: 0 };
const optionName = '색상: 군청(은퇴) · 알 수 없는 옵션';
const unavailable = '옵션 이름을 확인할 수 없습니다';
const explanationGeneratedAt = '2026-11-29T10:05:00Z';
const operatorId = '229101';

function deferred<T = ReorderSuggestionList>() {
  let resolve!: (value: T) => void;
  let reject!: (cause: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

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

function accepted(jobId: unknown = '9223372036854775807', status = 202) {
  return Response.json({ dataHeader: { success: true }, dataBody: { jobId } }, { status });
}

function job(jobId: string, code: string, type = 'REORDER_EXPLANATION') {
  return { jobId, type, status: { code }, notice: '작업 메타데이터 문구는 상품 설명이 아닙니다.' };
}

describe('재주문 추천 목록 조회', () => {
  let container: HTMLDivElement;
  let root: Root;
  beforeEach(() => {
    apiFetch.mockReset();
    router.replace.mockReset();
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    container.remove();
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  const render = (query = baseQuery, actor: string | null = null) =>
    act(async () =>
      root.render(
        <ReorderSuggestions query={query} canManage={false} explanationOperatorId={actor} />,
      ),
    );
  const refresh = () =>
    act(async () => {
      [...container.querySelectorAll('button')].find((b) => b.textContent === '새로 고침')!.click();
    });

  const actions = () =>
    container.querySelectorAll<HTMLButtonElement>('button[aria-label$="AI 설명 요청"]');
  const receipts = () => container.querySelectorAll<HTMLAnchorElement>('a[href^="/jobs/"]');
  const click = (index = 0) => act(async () => actions()[index]!.click());
  const listOnce = (...rows: ReorderSuggestion[]) => apiFetch.mockResolvedValueOnce(list(rows));
  const paths = () => apiFetch.mock.calls.map(([path]) => path);
  const listPath = `${endpoint}?page=0&size=20`;
  const nextPoll = () => act(async () => vi.advanceTimersByTimeAsync(JOB_POLL_INTERVAL_MS));
  const postOnce = async (response: Response | Promise<Response>) => {
    const { apiFetch: realApiFetch } =
      await vi.importActual<typeof import('@cf/api-client')>('@cf/api-client');
    const fetch = vi.fn<typeof globalThis.fetch>().mockReturnValue(Promise.resolve(response));
    vi.stubGlobal('fetch', fetch);
    apiFetch.mockImplementationOnce(realApiFetch);
    return fetch;
  };

  it.each([
    ['ADMIN', operatorId, operatorId],
    ['OWNER', operatorId, operatorId],
    ['MANAGER', operatorId, null],
    ['STAFF', operatorId, null],
    [null, operatorId, null],
    ['ADMIN', null, null],
  ] as const)(
    '확인된 양쪽 재고 권한과 세션 ID로만 행 액션을 노출한다 (%s)',
    async (role, actor, expected) => {
      const authorized = reorderExplanationOperator(role, actor);
      expect(authorized).toBe(expected);
      listOnce(row('1', '2', '합성 상품'), row('oops', '3', '잘못된 SKU'));
      await render(baseQuery, authorized);
      expect(actions().length).toBe(expected ? 1 : 0);
      expect(apiFetch).toHaveBeenCalledOnce();
    },
  );

  it.each([
    [200, '952'],
    [202, 952],
    [202, '/jobs/952'],
    [202, '9223372036854775808'],
  ] as const)(
    '잘못된 영수증 %i %s로 작업 링크를 만들거나 다시 전송하지 않는다',
    async (status, jobId) => {
      listOnce(row('1', '2', '합성 상품'));
      await render(baseQuery, operatorId);
      const fetch = await postOnce(accepted(jobId, status));
      await click();

      expect(receipts().length).toBe(0);
      expect(actions()[0]?.disabled).toBe(true);
      expect(container.querySelector('[role="alert"]')?.textContent).toContain(
        '요청 접수 여부를 확인할 수 없습니다.',
      );
      expect(fetch).toHaveBeenCalledOnce();
    },
  );

  it('현재 작업이 성공하면 같은 필터를 한 번 읽고 Product가 저장한 설명과 시각만 반영한다', async () => {
    vi.useFakeTimers();
    const suggestion = row('1', '2', '합성 상품');
    const query = { status: 'REORDER_NOW', page: 1 } as const;
    const filteredPath = `${endpoint}?status=REORDER_NOW&page=1&size=20`;
    const explanation = '납기와 현재 재고를 함께 확인해 주세요.';
    listOnce(suggestion);
    await render(query, operatorId);
    const post = await postOnce(accepted('952'));
    apiFetch.mockResolvedValueOnce(job('952', 'QUEUED'));
    await click();
    expect(paths()).toEqual([filteredPath, REORDER_EXPLANATION_PATH, jobApiPath('952')]);
    expect(container.querySelector('tbody time')).toBeNull();

    apiFetch.mockResolvedValueOnce(job('952', 'RUNNING'));
    await nextPoll();
    expect(paths().at(-1)).toBe(jobApiPath('952'));
    expect(container.textContent).toContain('설명 요청을 접수했습니다.');

    const result = deferred();
    apiFetch.mockResolvedValueOnce(job('952', 'SUCCEEDED')).mockReturnValueOnce(result.promise);
    await nextPoll();
    expect(container.textContent).toContain('설명 생성 작업이 완료되었습니다.');
    expect(container.textContent).not.toContain(explanation);
    expect(container.querySelector('tbody td:nth-of-type(2)')?.textContent).toBe('30개');
    await act(async () =>
      result.resolve(list([{ ...suggestion, explanation, explanationGeneratedAt }])),
    );
    expect(container.textContent).toContain(explanation);
    expect(container.textContent).not.toContain('작업 메타데이터 문구');
    expect(container.querySelector('tbody time')?.getAttribute('datetime')).toBe(
      '2026-11-29T10:05:00.000Z',
    );
    expect(container.querySelector('tbody td:nth-of-type(2)')?.textContent).toBe('30개');
    expect(receipts()[0]?.getAttribute('href')).toBe('/jobs/952');
    await nextPoll();
    expect(post).toHaveBeenCalledOnce();
    expect(paths()).toEqual([
      filteredPath,
      REORDER_EXPLANATION_PATH,
      jobApiPath('952'),
      jobApiPath('952'),
      jobApiPath('952'),
      filteredPath,
    ]);
  });

  it.each([
    ['SUCCEEDED', '완료되었습니다.'],
    ['FAILED', '실패했습니다.'],
    ['CANCELLED', '취소되었습니다.'],
  ])(
    '%s 작업의 목록에 설명과 시각 쌍이 없으면 결과 안내와 추천 수량만 보인다',
    async (status, notice) => {
      vi.useFakeTimers();
      const suggestion = row('1', '2', '합성 상품');
      listOnce(suggestion);
      await render(baseQuery, operatorId);
      await postOnce(accepted('952'));
      apiFetch.mockResolvedValueOnce(job('952', status));
      listOnce({ ...suggestion, explanation: '생성 시각이 없는 설명' });
      await click();
      await nextPoll();

      expect(container.textContent).toContain(`설명 생성 작업이 ${notice}`);
      expect(container.textContent).not.toContain('생성 시각이 없는 설명');
      expect(container.textContent).not.toContain('작업 메타데이터 문구');
      expect(container.querySelector('tbody time')).toBeNull();
      expect(container.querySelector('tbody td:nth-of-type(2)')?.textContent).toBe('30개');
      expect(actions()).toHaveLength(0);
      expect(receipts()).toHaveLength(1);
      expect(paths()).toEqual([listPath, REORDER_EXPLANATION_PATH, jobApiPath('952'), listPath]);
    },
  );

  it.each([
    ['다른 ID', job('953', 'SUCCEEDED')],
    ['다른 유형', job('952', 'RUNNING', 'SALES_REPORT_EXPORT')],
    ['알 수 없는 상태', job('952', 'COMPLETED')],
    ['잘못된 응답 모양', null],
    ['403', new ApiError('forbidden', 403, null, null)],
  ])(
    '작업 조회에서 %s을 받으면 작업 실패로 표시하거나 목록을 다시 읽지 않는다',
    async (_, response) => {
      vi.useFakeTimers();
      listOnce(row('1', '2', '합성 상품'));
      await render(baseQuery, operatorId);
      await postOnce(accepted('952'));
      if (response instanceof ApiError) apiFetch.mockRejectedValueOnce(response);
      else apiFetch.mockResolvedValueOnce(response);
      await click();
      await nextPoll();

      expect(container.textContent).toContain('설명 생성 작업 상태를 확인할 수 없습니다.');
      expect(container.textContent).not.toContain('설명 생성 작업이 실패했습니다.');
      expect(container.querySelector('tbody td:nth-of-type(2)')?.textContent).toBe('30개');
      expect(receipts()[0]?.getAttribute('href')).toBe('/jobs/952');
      expect(paths()).toEqual([listPath, REORDER_EXPLANATION_PATH, jobApiPath('952')]);
    },
  );

  it('작업 조회 401은 저장 설명과 영수증을 숨기고 진행 중 목록 재조회와 요청을 취소한다', async () => {
    const explanation = '기존에 저장된 합성 설명';
    const suggestions = [
      row('1', '2', '첫째 상품', { explanation, explanationGeneratedAt }),
      row('2', '3', '둘째 상품'),
      row('3', '4', '셋째 상품'),
    ];
    listOnce(...suggestions);
    await render(baseQuery, operatorId);

    const first = deferred<ReturnType<typeof job>>();
    await postOnce(accepted('951'));
    apiFetch.mockReturnValueOnce(first.promise);
    await click();
    const denied = deferred<ReturnType<typeof job>>();
    await postOnce(accepted('952'));
    apiFetch.mockReturnValueOnce(denied.promise);
    await click();
    const pendingPost = deferred<Response>();
    const fetch = await postOnce(pendingPost.promise);
    await click();
    expect(receipts()).toHaveLength(2);
    expect(container.textContent).toContain(explanation);

    const pendingList = deferred();
    apiFetch.mockReturnValueOnce(pendingList.promise);
    await act(async () => first.resolve(job('951', 'SUCCEEDED')));
    const listSignal = apiFetch.mock.calls.at(-1)?.[1]?.signal;
    expect(listSignal?.aborted).toBe(false);
    expect(fetch.mock.calls[0]?.[1]?.signal?.aborted).toBe(false);

    await act(async () => denied.reject(new ApiError('unauthorized', 401, null, null)));
    expect(container.querySelector('[role="status"]')?.textContent).toContain(
      '로그인이 만료되었습니다.',
    );
    expect(router.replace).toHaveBeenCalledOnce();
    expect(container.querySelector('table')).toBeNull();
    expect(receipts()).toHaveLength(0);
    expect(actions()).toHaveLength(0);
    expect(listSignal?.aborted).toBe(true);
    expect(fetch.mock.calls[0]?.[1]?.signal?.aborted).toBe(true);

    await act(async () => {
      pendingList.resolve(list(suggestions));
      pendingPost.resolve(accepted('953'));
    });
    expect(container.textContent).not.toContain(explanation);
    expect(container.querySelector('table')).toBeNull();
    expect(receipts()).toHaveLength(0);
    expect(paths()).toEqual([
      listPath,
      REORDER_EXPLANATION_PATH,
      jobApiPath('951'),
      REORDER_EXPLANATION_PATH,
      jobApiPath('952'),
      REORDER_EXPLANATION_PATH,
      listPath,
    ]);
  });

  it('동시에 끝난 작업의 목록 재조회를 합치고 다른 SKU의 진행 중 요청과 영수증을 보존한다', async () => {
    vi.useFakeTimers();
    const suggestions = [
      row('1', '2', '첫째 상품'),
      row('2', '3', '둘째 상품'),
      row('3', '4', '셋째 상품'),
    ];
    listOnce(...suggestions);
    await render(baseQuery, operatorId);
    for (const jobId of ['951', '952']) {
      await postOnce(accepted(jobId));
      apiFetch.mockResolvedValueOnce(job(jobId, 'RUNNING'));
      await click();
    }
    const lastPost = deferred<Response>();
    const fetch = await postOnce(lastPost.promise);
    await click();

    const first = deferred<ReturnType<typeof job>>();
    const second = deferred<ReturnType<typeof job>>();
    const read = deferred();
    apiFetch
      .mockReturnValueOnce(first.promise)
      .mockReturnValueOnce(second.promise)
      .mockReturnValueOnce(read.promise);
    await nextPoll();
    await act(async () => {
      first.resolve(job('951', 'SUCCEEDED'));
      second.resolve(job('952', 'FAILED'));
    });
    expect(fetch.mock.calls[0]?.[1]?.signal?.aborted).toBe(false);
    expect(paths().filter((path) => path === listPath)).toHaveLength(2);
    expect(receipts()).toHaveLength(2);
    expect(actions()[0]?.textContent).toBe('요청 중…');

    // 앞선 GET보다 나중에 끝난 작업을 포함하려면 뒤이어 한 번 읽어야 한다.
    apiFetch.mockResolvedValueOnce(job('953', 'SUCCEEDED'));
    await act(async () => lastPost.resolve(accepted('953')));
    expect(receipts()).toHaveLength(3);
    expect(paths().filter((path) => path === listPath)).toHaveLength(2);

    listOnce(...suggestions);
    await act(async () => read.resolve(list(suggestions)));
    expect(receipts()).toHaveLength(3);
    expect(actions()).toHaveLength(0);
    expect(paths().filter((path) => path === listPath)).toHaveLength(3);
    expect(paths().filter((path) => path === REORDER_EXPLANATION_PATH)).toHaveLength(3);
  });

  it('자동 조회에서 새 계산이 오면 이전 계산 영수증과 늦은 작업 결과를 버린다', async () => {
    vi.useFakeTimers();
    const suggestions = [row('1', '2', '첫째 상품'), row('2', '3', '둘째 상품')];
    listOnce(...suggestions);
    await render(baseQuery, operatorId);
    await postOnce(accepted('951'));
    apiFetch.mockResolvedValueOnce(job('951', 'RUNNING'));
    await click();
    const late = deferred<ReturnType<typeof job>>();
    await postOnce(accepted('952'));
    apiFetch.mockReturnValueOnce(late.promise);
    await click();
    apiFetch
      .mockResolvedValueOnce(job('951', 'SUCCEEDED'))
      .mockResolvedValueOnce({ ...list(suggestions), calculatedAt: '2026-11-29T11:00:00Z' });
    await nextPoll();
    expect(receipts()).toHaveLength(0);
    expect(actions()).toHaveLength(2);
    await act(async () => late.resolve(job('952', 'FAILED')));
    expect(receipts()).toHaveLength(0);
    expect(container.textContent).not.toContain('설명 생성 작업이 실패했습니다.');
    expect(paths().filter((path) => path === listPath)).toHaveLength(2);
  });

  it('자동 조회가 늦게 응답해도 새 운영자의 목록과 설명을 덮어쓰지 않는다', async () => {
    const suggestion = row('1', '2', '합성 상품');
    listOnce(suggestion);
    await render(baseQuery, operatorId);
    const late = deferred();
    await postOnce(accepted('952'));
    apiFetch.mockResolvedValueOnce(job('952', 'SUCCEEDED')).mockReturnValueOnce(late.promise);
    await click();
    const signal = apiFetch.mock.calls.at(-1)?.[1]?.signal;
    expect(signal?.aborted).toBe(false);

    listOnce({ ...suggestion, explanation: '새 운영자가 읽은 설명', explanationGeneratedAt });
    await render(baseQuery, '229102');
    expect(signal?.aborted).toBe(true);
    expect(receipts()).toHaveLength(0);
    expect(container.textContent).toContain('새 운영자가 읽은 설명');

    await act(async () =>
      late.resolve(list([{ ...suggestion, explanation: '이전 응답', explanationGeneratedAt }])),
    );
    expect(container.textContent).not.toContain('이전 응답');
    expect(container.textContent).toContain('새 운영자가 읽은 설명');
    expect(paths()).toEqual([
      listPath,
      REORDER_EXPLANATION_PATH,
      jobApiPath('952'),
      listPath,
      listPath,
    ]);
  });

  it('다른 행도 동시 요청을 막고 같은 계산 시각의 409 재조회에서는 앞서 접수한 작업을 유지한다', async () => {
    const suggestions = [row('1', '2', '접수할 상품'), row('2', '3', '충돌할 상품')];
    listOnce(...suggestions);
    await render(baseQuery, operatorId);
    let accept!: (response: Response) => void;
    const firstPost = await postOnce(
      new Promise((resolve) => {
        accept = resolve;
      }),
    );
    await act(async () => {
      const [first, second] = actions();
      first!.click();
      first!.click();
      second!.click();
    });
    expect(firstPost).toHaveBeenCalledOnce();
    expect([...actions()].map((button) => button.disabled)).toEqual([true, true]);
    apiFetch.mockResolvedValueOnce(job('952', 'RUNNING'));
    await act(async () => accept(accepted('952')));
    expect(receipts()[0]?.getAttribute('href')).toBe('/jobs/952');
    expect(actions()[0]?.disabled).toBe(false);

    apiFetch.mockRejectedValueOnce(new ApiError('conflict', 409, 'STOCK_REORDER_006', null));
    const pending = deferred();
    apiFetch.mockReturnValueOnce(pending.promise);
    await click();
    expect(actions().length).toBe(0);
    expect(receipts().length).toBe(0);
    apiFetch.mockResolvedValueOnce(job('952', 'RUNNING'));
    await act(async () => pending.resolve(list(suggestions)));
    expect(receipts()[0]?.getAttribute('href')).toBe('/jobs/952');
    expect(actions().length).toBe(0);
    expect(container.querySelector('[role="alert"]')?.textContent).toContain('최신 추천을 확인');
    expect(paths()).toEqual([
      listPath,
      REORDER_EXPLANATION_PATH,
      jobApiPath('952'),
      REORDER_EXPLANATION_PATH,
      listPath,
      jobApiPath('952'),
    ]);
  });

  it('409가 난 SKU는 필터에서 같은 계산 시각이 돌아와도 막고 새 시각에서 다시 요청할 수 있다', async () => {
    const suggestions = [row('1', '2', '충돌할 상품'), row('2', '3', '다른 상품')];
    listOnce(...suggestions);
    await render(baseQuery, operatorId);
    apiFetch.mockRejectedValueOnce(new ApiError('conflict', 409, 'STOCK_REORDER_006', null));
    listOnce(...suggestions);
    await click();
    const filtered: ReorderQuery = { status: 'REORDER_NOW', page: 0 };
    listOnce(...suggestions);
    await render(filtered, operatorId);
    expect(actions().length).toBe(1);
    expect(actions()[0]?.getAttribute('aria-label')).toContain('다른 상품');
    expect(container.querySelector('[role="alert"]')?.textContent).toContain('최신 추천을 확인');

    apiFetch.mockResolvedValueOnce({ ...list(suggestions), calculatedAt: '2026-11-29T11:00:00Z' });
    await refresh();
    expect(actions().length).toBe(2);
    expect(container.querySelector('[role="alert"]')).toBeNull();
  });

  it.each(['filter', 'refresh', 'tab', 'operator'] as const)(
    '%s 범위가 바뀌면 늦게 받은 종전 작업 영수증을 보여 주지 않는다',
    async (scope) => {
      let visibility: DocumentVisibilityState = 'visible';
      vi.spyOn(document, 'visibilityState', 'get').mockImplementation(() => visibility);
      const suggestions = [row('1', '2', '합성 상품'), row('2', '3', '다른 상품')];
      listOnce(...suggestions);
      await render(baseQuery, operatorId);
      await postOnce(accepted('952'));
      apiFetch.mockResolvedValueOnce(job('952', 'RUNNING'));
      await click();
      expect(receipts()[0]?.getAttribute('href')).toBe('/jobs/952');

      let resolve!: (response: Response) => void;
      const late = new Promise<Response>((settle) => {
        resolve = settle;
      });
      const fetch = await postOnce(late);
      await click();
      expect(actions()[0]?.disabled).toBe(true);

      listOnce(...suggestions);
      switch (scope) {
        case 'filter':
          await render({ status: 'REORDER_NOW', page: 0 }, operatorId);
          break;
        case 'refresh':
          await refresh();
          break;
        case 'tab':
          await act(async () => {
            visibility = 'hidden';
            document.dispatchEvent(new Event('visibilitychange'));
          });
          expect(actions().length).toBe(0);
          expect(receipts().length).toBe(0);
          await act(async () => {
            visibility = 'visible';
            document.dispatchEvent(new Event('visibilitychange'));
          });
          break;
        case 'operator':
          await render(baseQuery, '229102');
          break;
      }
      expect(fetch.mock.calls[0]?.[1]?.signal?.aborted).toBe(true);
      await act(async () => resolve(accepted()));
      expect(receipts().length).toBe(0);
      expect([...actions()].map((button) => button.disabled)).toEqual([false, false]);
      expect(fetch).toHaveBeenCalledOnce();
    },
  );

  it('쓰기에서 세션 변경을 확인하면 기존 설명과 다른 행의 영수증을 즉시 가린다', async () => {
    const explanation = '이전 운영자가 받은 AI 설명';
    const rows = [
      row('1', '2', '합성 상품', { explanation, explanationGeneratedAt }),
      row('3', '4', '다른 상품'),
    ];
    listOnce(...rows);
    await render(baseQuery, operatorId);
    await postOnce(accepted());
    apiFetch.mockResolvedValueOnce(job('9223372036854775807', 'RUNNING'));
    await click();
    expect(receipts()[0]?.getAttribute('href')).toBe('/jobs/9223372036854775807');
    expect(container.textContent).toContain(explanation);

    await postOnce(
      Response.json(
        { dataHeader: { success: false, resultCode: REORDER_EXPLANATION_SESSION_CHANGED } },
        { status: 401 },
      ),
    );
    const next = deferred();
    apiFetch.mockReturnValueOnce(next.promise);
    await click();
    expect(container.querySelector('[role="alert"]')?.textContent).toContain(
      '현재 로그인 계정을 확인',
    );
    expect(container.textContent).not.toContain(explanation);
    expect(receipts().length).toBe(0);
    expect(actions().length).toBe(0);
    await act(async () => next.resolve(list(rows)));
    expect(container.textContent).not.toContain(explanation);
    expect(actions().length).toBe(0);
  });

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
    await refresh();
    expect(container.textContent).toContain(optionName);

    expect(apiFetch.mock.calls).toEqual([
      [`${endpoint}?status=REORDER_NOW&page=0&size=20`],
      [`${endpoint}?status=REORDER_NOW&page=1&size=20`],
      [`${endpoint}?status=REORDER_NOW&page=1&size=20`],
    ]);
  });

  it.each([
    [403, 'forbidden', '이 기능을 사용할 권한이 없습니다.'],
    [401, 'unauthorized', '로그인이 만료되었습니다.'],
  ] as const)(
    '새로 고침 대기 중과 권한 오류 %i 뒤에 이전 설명을 표시하지 않는다',
    async (status, kind, notice) => {
      const explanation = '이전 요청에서 받은 AI 설명 문장';
      const pending = deferred();
      apiFetch
        .mockResolvedValueOnce(
          list([row('1', '2', '합성 상품', { explanation, explanationGeneratedAt })]),
        )
        .mockReturnValueOnce(pending.promise);
      await render();
      expect(container.textContent).toContain(explanation);

      await refresh();
      expect(container.textContent).not.toContain(explanation);
      expect(container.querySelector('tbody time')).toBeNull();
      expect(container.querySelector('tbody td:nth-of-type(2)')?.textContent).toBe('30개');
      expect(container.querySelector<HTMLButtonElement>('#reorder-setting-1')?.disabled).toBe(
        false,
      );

      await act(async () => pending.reject(new ApiError(kind, status, null, null)));
      expect(container.querySelector('[role="status"]')?.textContent).toContain(notice);
      expect(container.textContent).not.toContain(explanation);
      expect(container.querySelector('table')).toBeNull();
      expect(router.replace).toHaveBeenCalledTimes(status === 401 ? 1 : 0);
    },
  );

  it('탭이 숨겨지면 설명을 가리고 돌아올 때마다 새 목록을 읽는다', async () => {
    let visibility: DocumentVisibilityState = 'visible';
    vi.spyOn(document, 'visibilityState', 'get').mockImplementation(() => visibility);
    const setVisibility = (state: DocumentVisibilityState) =>
      act(async () => {
        visibility = state;
        document.dispatchEvent(new Event('visibilitychange'));
      });
    const first = '탭과 함께 숨길 설명';
    const late = '탭이 숨겨진 뒤 도착한 설명';
    const firstReturn = deferred();
    const latestReturn = deferred();
    apiFetch
      .mockResolvedValueOnce(
        list([row('1', '2', '합성 상품', { explanation: first, explanationGeneratedAt })]),
      )
      .mockReturnValueOnce(firstReturn.promise)
      .mockReturnValueOnce(latestReturn.promise);
    await render();
    expect(container.textContent).toContain(first);

    await setVisibility('hidden');
    expect(container.querySelector('tbody time')).toBeNull();
    expect(container.querySelector('tbody td:nth-of-type(2)')?.textContent).toBe('30개');
    expect(apiFetch).toHaveBeenCalledTimes(1);
    await setVisibility('visible');
    expect(container.textContent).not.toContain(first);
    expect(apiFetch).toHaveBeenCalledTimes(2);

    await setVisibility('hidden');
    await act(async () =>
      firstReturn.resolve(
        list([row('1', '2', '합성 상품', { explanation: late, explanationGeneratedAt })]),
      ),
    );
    expect(container.textContent).not.toContain(late);
    await setVisibility('visible');
    expect(container.textContent).not.toContain(late);
    expect(apiFetch).toHaveBeenCalledTimes(3);

    await act(async () => latestReturn.reject(new ApiError('forbidden', 403, null, null)));
    expect(container.querySelector('[role="status"]')?.textContent).toContain(
      '이 기능을 사용할 권한이 없습니다.',
    );
    expect(container.querySelector('table')).toBeNull();
  });

  it('SKU 설정 조회가 권한 오류를 받으면 설명을 가리고 목록을 다시 읽는다', async () => {
    const suggestion = row('1', '2', '합성 상품');
    const explanation = '권한 변경 전 설명';
    const pending = deferred();
    apiFetch
      .mockResolvedValueOnce(list([{ ...suggestion, explanation, explanationGeneratedAt }]))
      .mockRejectedValueOnce(new ApiError('forbidden', 403, null, null))
      .mockReturnValueOnce(pending.promise);
    await render();
    expect(container.textContent).toContain(explanation);

    await act(async () =>
      container.querySelector<HTMLButtonElement>('#reorder-setting-1')!.click(),
    );
    expect(apiFetch.mock.calls).toEqual([
      [`${endpoint}?page=0&size=20`],
      ['/api/v1/admin/stocks/1/reorder-setting'],
      [`${endpoint}?page=0&size=20`],
    ]);
    expect(container.textContent).not.toContain(explanation);
    expect(container.querySelector('section [role="status"]')?.textContent).toContain(
      '이 기능을 사용할 권한이 없습니다.',
    );

    await act(async () => pending.resolve(list([suggestion])));
    expect(container.textContent).not.toContain(explanation);
    expect(container.querySelector('tbody td:nth-of-type(2)')?.textContent).toBe('30개');
  });

  it('필터를 바꿨다 돌아와도 대기 중 이전 설명을 되살리지 않고 늦은 응답을 무시한다', async () => {
    const first = '처음 전체 설명';
    const filtered = '늦게 도착한 필터 설명';
    const latest = '새로 읽은 전체 설명';
    const filterRead = deferred();
    const latestRead = deferred();
    apiFetch
      .mockResolvedValueOnce(
        list([row('1', '2', '전체 상품', { explanation: first, explanationGeneratedAt })]),
      )
      .mockReturnValueOnce(filterRead.promise)
      .mockReturnValueOnce(latestRead.promise);
    await render();
    expect(container.textContent).toContain(first);

    await render({ status: 'REORDER_NOW', page: 0 });
    expect(container.querySelector('table')).toBeNull();
    await render();
    expect(container.querySelector('table')).toBeNull();
    expect(container.textContent).not.toContain(first);

    await act(async () =>
      latestRead.resolve(
        list([row('1', '2', '전체 상품', { explanation: latest, explanationGeneratedAt })]),
      ),
    );
    expect(container.textContent).toContain(latest);
    await act(async () =>
      filterRead.resolve(
        list([row('9', '8', '필터 상품', { explanation: filtered, explanationGeneratedAt })]),
      ),
    );
    expect(container.textContent).toContain(latest);
    expect(container.textContent).not.toContain(filtered);
    expect(apiFetch.mock.calls).toEqual([
      [`${endpoint}?page=0&size=20`],
      [`${endpoint}?status=REORDER_NOW&page=0&size=20`],
      [`${endpoint}?page=0&size=20`],
    ]);
  });
});
