// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { questionAnswerOf, type QuestionResult } from '@/lib/assistant/question-result';
import { JOB_POLL_INTERVAL_MS } from '@/lib/job/detail';
import { AssistantQuestionResult } from './AssistantQuestionResult';

const { replace } = vi.hoisted(() => ({ replace: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace }) }));
vi.mock('next/link', () => ({ default: (props: ComponentProps<'a'>) => <a {...props} /> }));

const ID = '9223372036854775807';
const OTHER_ID = '9250000000000001';
const API = '/api/v1/admin/assistant/questions/';
const INSTANT = '2026-11-23T00:05:00.123456Z';
const DATE = '2026-11-21';
const status = (code: string) => ({
  code,
  name: '응답의 설명 원문',
  description: '내부 설명 원문',
});

function result(
  source: unknown = null,
  code = 'SUCCEEDED',
  retryScheduledAt: string | null = null,
) {
  return { questionId: ID, status: status(code), retryScheduledAt, source };
}

function source(evidence: unknown, code = 'SUCCEEDED', retryScheduledAt: string | null = null) {
  return {
    jobId: '9250000000000002',
    periodType: status('WEEKLY'),
    startDate: '2026-11-16',
    endDate: '2026-11-22',
    zone: 'Asia/Seoul',
    currency: 'USD',
    status: status(code),
    retryScheduledAt,
    evidence,
  };
}

const dollars = (amount: number) => ({ currency: 'USD', amount });
function evidence(code = 'PARTIAL') {
  return {
    status: status(code),
    reportId: '9250000000000003',
    generatedAt: INSTANT,
    dailyNetSales: [
      { date: '2026-11-19', netSales: dollars(125) },
      { date: DATE, netSales: dollars(0) },
    ],
    periodNetSales: null,
  };
}

function availableZero() {
  return {
    ...source({
      ...evidence('AVAILABLE'),
      dailyNetSales: [{ date: DATE, netSales: dollars(0) }],
      periodNetSales: dollars(0),
    }),
    periodType: status('DAILY'),
    startDate: DATE,
    endDate: DATE,
  };
}

const ok = (dataBody: unknown) => Response.json({ dataHeader: { success: true }, dataBody });
const fail = (status: number, resultCode: string) =>
  Response.json(
    { dataHeader: { success: false, resultCode, resultMessage: '내부 오류 원문' }, dataBody: null },
    { status },
  );

function deferredResponse() {
  let resolve!: (response: Response) => void;
  const promise = new Promise<Response>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

function pageTransition(type: 'pagehide' | 'pageshow', persisted = true) {
  window.dispatchEvent(new PageTransitionEvent(type, { persisted }));
}

describe('운영 비서 질문 결과', () => {
  const fetchMock = vi.fn<typeof fetch>();
  let node: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    fetchMock.mockReset();
    replace.mockClear();
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    node = document.createElement('div');
    document.body.append(node);
    root = createRoot(node);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    node.remove();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  const render = (questionId = ID) =>
    act(async () => root.render(<AssistantQuestionResult questionId={questionId} />));
  const reload = () => act(async () => node.querySelector('button')?.click());

  it('정규 문자열 ID로 보낸 단건 GET의 확정된 0 합계와 일별 0을 표시한다', async () => {
    fetchMock.mockResolvedValueOnce(ok(result(availableZero())));
    await render();

    expect(fetchMock).toHaveBeenCalledExactlyOnceWith(
      API + ID,
      expect.objectContaining({ cache: 'no-store', credentials: 'same-origin' }),
    );
    expect(fetchMock.mock.calls[0]?.[1]?.method ?? 'GET').toBe('GET');
    expect(node.textContent).toContain('기간 순매출$0.00');
    expect(node.querySelector('tbody')?.textContent).toBe(DATE + '$0.00');
    expect(node.textContent).not.toContain('응답의 설명 원문');
  });

  it('확정된 근거에서 서버 기간 합계로 답 문장을 만들고 근거(생성 시각 · 일별 표) 앞에 둔다', async () => {
    fetchMock.mockResolvedValueOnce(ok(result(availableZero())));
    await render();

    const answer = [...node.querySelectorAll('section p')].find((p) =>
      p.textContent?.includes('순매출은'),
    );
    expect(answer?.textContent).toContain('일간 2026-11-21 ~ 2026-11-21 USD 순매출은 $0.00입니다.');
    expect(answer?.textContent).not.toContain('근거가 확인된 날짜만 합친 값');
    const evidenceTime = node.querySelector('section time');
    const table = node.querySelector('section table');
    expect(evidenceTime && answer?.compareDocumentPosition(evidenceTime)).toBe(
      Node.DOCUMENT_POSITION_FOLLOWING,
    );
    expect(table && answer?.compareDocumentPosition(table)).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
  });

  it('답 문장의 금액은 일별 값을 더하지 않고 서버 기간 합계를 그대로 쓴다', async () => {
    const week = ['16', '17', '18', '19', '20', '21', '22'].map((day) => ({
      date: `2026-11-${day}`,
      netSales: dollars(100),
    }));
    fetchMock.mockResolvedValueOnce(
      ok(
        result(
          source({ ...evidence('AVAILABLE'), dailyNetSales: week, periodNetSales: dollars(999) }),
        ),
      ),
    );
    await render();

    expect(node.textContent).toContain('주간 2026-11-16 ~ 2026-11-22 USD 순매출은 $9.99입니다.');
    expect(node.textContent).not.toContain('$7.00');
  });

  it('답 문장은 끝난 질문의 확정 · 부분 근거에 서버 합계가 있을 때만 만든다', () => {
    const base = {
      status: { code: 'SUCCEEDED' },
      retryScheduledAt: null,
      source: {
        status: { code: 'SUCCEEDED' },
        retryScheduledAt: null,
        periodType: { code: 'MONTHLY' },
        startDate: '2026-10-01',
        endDate: '2026-10-31',
        zone: 'Asia/Seoul',
        currency: 'KRW',
        evidence: {
          status: { code: 'AVAILABLE' },
          generatedAt: INSTANT,
          dailyNetSales: [],
          periodNetSales: { amount: 1_250_000, currency: 'KRW' },
        },
      },
    } satisfies QuestionResult;
    const partial = {
      ...base,
      source: {
        ...base.source,
        evidence: { ...base.source.evidence, status: { code: 'PARTIAL' } },
      },
    } satisfies QuestionResult;

    expect(questionAnswerOf(base)).toBe(
      '월간 2026-10-01 ~ 2026-10-31 KRW 순매출은 1,250,000원입니다.',
    );
    expect(questionAnswerOf(partial)).toBe(
      '월간 2026-10-01 ~ 2026-10-31 KRW 순매출은 1,250,000원입니다. 근거가 확인된 날짜만 합친 값입니다.',
    );
    expect(
      questionAnswerOf({
        ...partial,
        source: {
          ...partial.source,
          evidence: { ...partial.source.evidence, periodNetSales: null },
        },
      }),
    ).toBeNull();
    expect(
      questionAnswerOf({
        ...base,
        source: {
          ...base.source,
          evidence: {
            status: { code: 'UNVERIFIED' },
            generatedAt: null,
            dailyNetSales: [],
            periodNetSales: null,
          },
        },
      }),
    ).toBeNull();
    expect(questionAnswerOf({ ...base, status: { code: 'RUNNING' } })).toBeNull();
    expect(questionAnswerOf({ ...base, source: null })).toBeNull();
    expect(questionAnswerOf({ ...base, source: { ...base.source, evidence: null } })).toBeNull();
    expect(questionAnswerOf(null)).toBeNull();
  });

  it('부분 근거에서 확인된 날짜, 실제 0 및 센트를 유지하고 기간 합계를 확인 불가로 표시한다', async () => {
    fetchMock.mockResolvedValueOnce(ok(result(source(evidence()))));
    await render();

    // 부분 근거는 서버 합계가 없어 답 문장을 만들지 않는다
    expect(node.textContent).not.toContain('순매출은');

    expect(node.textContent).toContain('2026-11-16 ~ 2026-11-22 (Asia/Seoul)');
    expect(node.textContent).toContain('기간 순매출확인 불가');
    expect(node.textContent).toContain('근거가 확인된 날짜만 표시합니다.');
    expect([...node.querySelectorAll('tbody tr')].map((row) => row.textContent)).toEqual([
      '2026-11-19$1.25',
      DATE + '$0.00',
    ]);
  });

  it.each([
    [result(null, 'QUEUED'), '질문 상태대기'],
    [result(null, 'RUNNING'), '질문 상태실행 중'],
    [result(null, 'FAILED'), '질문 상태실패'],
    [result(null, 'CANCELLED'), '질문 상태취소'],
    [result(null, 'LEASE_EXPIRED'), '질문 상태실행 시간 만료'],
    [result(), '질문의 매출 리포트 원천을 확인할 수 없습니다.'],
    [result(source(null, 'UNAVAILABLE')), '원천 상태확인 불가'],
    [
      result(
        source({
          ...evidence('UNVERIFIED'),
          reportId: null,
          generatedAt: null,
          dailyNetSales: [],
        }),
      ),
      '표시할 수 있는 저장 근거를 확인하지 못했습니다.',
    ],
  ])('확인된 금액이 없는 상태를 표시한다 (%#)', async (data, expected) => {
    fetchMock.mockResolvedValueOnce(ok(data));
    await render();

    expect(node.textContent).toContain(expected);
    expect(node.textContent).not.toContain('기간 순매출');
    expect(node.textContent).not.toContain('순매출은');
    expect(node.querySelector('table')).toBeNull();
  });

  it('질문과 매출 원천의 재시도 시각을 해당 단계에 표시한다', async () => {
    fetchMock
      .mockResolvedValueOnce(ok(result(null, 'RETRY_WAITING', INSTANT)))
      .mockResolvedValueOnce(ok(result(source(null, 'RETRY_WAITING', INSTANT))));
    await render();

    expect(node.textContent).toContain('질문 상태재시도 대기');
    expect(node.querySelector('section')).toBeNull();
    expect(node.querySelector('time')?.getAttribute('datetime')).toBe(INSTANT);
    await reload();

    expect(node.textContent).toContain('질문 상태완료');
    const sourceSection = node.querySelector('section');
    expect(sourceSection?.textContent).toContain('원천 상태재시도 대기');
    expect(sourceSection?.querySelector('time')?.getAttribute('datetime')).toBe(INSTANT);
    expect(sourceSection?.querySelector('table')).toBeNull();
  });

  it.each([
    { ...result(availableZero()), questionId: OTHER_ID },
    result({ ...availableZero(), currency: 'KRW' }),
    result(source({ ...evidence(), periodNetSales: dollars(0) })),
    result(source({ ...evidence('AVAILABLE'), periodNetSales: dollars(125) })),
    result(
      source({
        ...evidence(),
        dailyNetSales: [{ date: DATE, netSales: dollars(Number.MAX_SAFE_INTEGER + 1) }],
      }),
    ),
    result(
      source({
        ...evidence(),
        dailyNetSales: [evidence().dailyNetSales[0], evidence().dailyNetSales[0]],
      }),
    ),
    result(source(evidence(), 'RUNNING')),
  ])('응답 계약이 어긋나면 금액을 노출하지 않고 재조회할 수 있다 (%#)', async (data) => {
    fetchMock.mockResolvedValueOnce(ok(data));
    await render();
    expect(node.querySelector('[role="alert"]')?.textContent).toContain('다시 조회해 주세요.');
    expect(node.querySelector('table')).toBeNull();
    expect(node.querySelector('button')?.getAttribute('aria-disabled')).toBe('false');
  });

  it('성공 뒤 재조회 중 이전 근거를 지우고 서버 권한 철회 시 계속 숨긴다', async () => {
    const response = deferredResponse();
    fetchMock
      .mockResolvedValueOnce(ok(result(availableZero())))
      .mockReturnValueOnce(response.promise);
    await render();
    expect(node.querySelector('table')).not.toBeNull();
    expect(node.textContent).toContain('결과 링크 복사');
    node.querySelector('button')?.focus();

    await reload();
    expect(node.querySelector('table')).toBeNull();
    expect(node.textContent).not.toContain('결과 링크 복사');
    expect(node.textContent).toContain('불러오는 중');
    expect(node.querySelector('button')?.getAttribute('aria-disabled')).toBe('true');
    expect(document.activeElement).toBe(node.querySelector('button'));
    await reload();
    expect(fetchMock).toHaveBeenCalledTimes(2);
    await act(async () => response.resolve(fail(403, 'SECURITY_005')));

    expect(node.textContent).toContain('이 기능을 사용할 권한이 없습니다.');
    expect(node.textContent).not.toContain('내부 오류 원문');
    expect(node.textContent).not.toContain('결과 링크 복사');
    expect(node.querySelector('table')).toBeNull();
    expect(replace).not.toHaveBeenCalled();
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([API + ID, API + ID]);
  });

  it('404와 503을 구분하고 수동으로 같은 질문을 다시 조회한다', async () => {
    fetchMock
      .mockResolvedValueOnce(fail(404, 'OPERATIONS_ASSISTANT_001'))
      .mockResolvedValueOnce(fail(503, 'OPERATIONS_ASSISTANT_501'))
      .mockResolvedValueOnce(ok(result(availableZero())));
    await render();
    expect(node.querySelector('[role="status"]')?.textContent).toBe(
      '질문 결과를 찾을 수 없습니다.',
    );
    expect(fetchMock).toHaveBeenCalledTimes(1);

    await reload();
    expect(node.querySelector('[role="alert"]')?.textContent).toContain('불러오지 못했습니다.');
    expect(fetchMock).toHaveBeenCalledTimes(2);
    await reload();
    expect(node.textContent).toContain('기간 순매출$0.00');
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([API + ID, API + ID, API + ID]);
  });

  it('세션 만료는 로그인 안내를 사용한다', async () => {
    fetchMock.mockResolvedValueOnce(fail(401, 'SECURITY_001'));
    await render();
    expect(node.textContent).toContain('로그인이 만료되었습니다.');
    expect(replace).toHaveBeenCalledOnce();
    expect(node.querySelector('table')).toBeNull();
  });

  it('탭에서 나갈 때 이전 요청을 취소하고 복귀 후 새 세션의 조회 결과만 표시한다', async () => {
    const previous = deferredResponse();
    const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
    const changeVisibility = (state: DocumentVisibilityState) =>
      act(async () => {
        visibility.mockReturnValue(state);
        document.dispatchEvent(new Event('visibilitychange'));
      });
    try {
      fetchMock
        .mockReturnValueOnce(previous.promise)
        .mockResolvedValueOnce(fail(404, 'OPERATIONS_ASSISTANT_001'));
      await render();
      await changeVisibility('hidden');
      expect(fetchMock.mock.calls[0]?.[1]?.signal?.aborted).toBe(true);
      expect(fetchMock).toHaveBeenCalledTimes(1);
      await changeVisibility('visible');
      await act(async () => previous.resolve(ok(result(availableZero()))));

      expect(node.textContent).toContain('질문 결과를 찾을 수 없습니다.');
      expect(node.querySelector('table')).toBeNull();
      expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([API + ID, API + ID]);
    } finally {
      visibility.mockRestore();
    }
  });

  it.each([
    [401, 'SECURITY_001', '로그인이 만료되었습니다.'],
    [403, 'SECURITY_005', '이 기능을 사용할 권한이 없습니다.'],
    [404, 'OPERATIONS_ASSISTANT_001', '질문 결과를 찾을 수 없습니다.'],
  ])(
    '다른 문서에서 복원한 뒤 재조회 중과 %i 응답에 이전 근거를 숨긴다',
    async (status, code, notice) => {
      const restored = deferredResponse();
      fetchMock
        .mockResolvedValueOnce(ok(result(availableZero())))
        .mockReturnValueOnce(restored.promise);
      await render();
      expect(node.querySelector('table')).not.toBeNull();
      expect(node.textContent).toContain('결과 링크 복사');

      await act(async () => {
        pageTransition('pagehide');
        expect(node.querySelector('table')).toBeNull();
        expect(node.textContent).not.toContain('결과 링크 복사');
      });
      expect(fetchMock).toHaveBeenCalledTimes(1);

      await act(async () => pageTransition('pageshow'));
      expect(node.textContent).toContain('질문 결과를 불러오는 중…');
      expect(node.querySelector('table')).toBeNull();
      expect(node.textContent).not.toContain('결과 링크 복사');
      await reload();
      expect(
        fetchMock.mock.calls.map(([path, options]) => [
          path,
          options?.method ?? 'GET',
          options?.cache,
          options?.credentials,
        ]),
      ).toEqual(Array.from({ length: 2 }, () => [API + ID, 'GET', 'no-store', 'same-origin']));

      await act(async () => restored.resolve(fail(status, code)));
      expect(node.textContent).toContain(notice);
      expect(node.querySelector('table')).toBeNull();
      expect(node.textContent).not.toContain('결과 링크 복사');
    },
  );

  it('일반 페이지 표시를 유지하고 복원 이벤트에서는 기존 조회를 폐기한다', async () => {
    const restored = deferredResponse();
    fetchMock
      .mockResolvedValueOnce(ok(result(availableZero())))
      .mockReturnValueOnce(restored.promise);
    await render();
    await act(async () => pageTransition('pageshow', false));
    expect(node.querySelector('table')).not.toBeNull();
    expect(fetchMock).toHaveBeenCalledTimes(1);

    await act(async () => pageTransition('pageshow'));
    expect(node.querySelector('table')).toBeNull();
    expect(node.textContent).not.toContain('결과 링크 복사');
    expect(fetchMock).toHaveBeenCalledTimes(2);
    await act(async () => restored.resolve(ok(result(source(evidence())))));
    expect(node.querySelector('tbody')?.textContent).toContain('$1.25');
  });

  describe('진행 상태 자동 조회', () => {
    beforeEach(() => {
      vi.useFakeTimers();
    });

    const advance = (ms = JOB_POLL_INTERVAL_MS) => act(async () => vi.advanceTimersByTimeAsync(ms));

    it('각 진행 응답부터 3초를 기다리고 실행 중인 자동 조회와 수동 조회가 겹치지 않는다', async () => {
      const running = deferredResponse();
      fetchMock
        .mockResolvedValueOnce(ok(result(null, 'QUEUED')))
        .mockReturnValueOnce(running.promise)
        .mockResolvedValueOnce(ok(result(null, 'RETRY_WAITING', INSTANT)))
        .mockResolvedValueOnce(ok(result(availableZero())));
      await render();
      await advance(JOB_POLL_INTERVAL_MS - 1);
      expect(fetchMock).toHaveBeenCalledTimes(1);

      await advance(1);
      expect(fetchMock).toHaveBeenCalledTimes(2);
      expect(node.querySelector('button')?.getAttribute('aria-disabled')).toBe('true');
      expect(node.querySelector('[role="status"]')?.textContent).toBe(
        '질문 결과를 다시 불러오는 중…',
      );
      await reload();
      await advance(JOB_POLL_INTERVAL_MS * 2);
      expect(fetchMock).toHaveBeenCalledTimes(2);

      await act(async () => running.resolve(ok(result(null, 'RUNNING'))));
      expect(node.textContent).toContain('질문 상태실행 중');
      await render();
      await advance(JOB_POLL_INTERVAL_MS - 1);
      expect(fetchMock).toHaveBeenCalledTimes(2);
      await advance(1);
      expect(node.textContent).toContain('질문 상태재시도 대기');
      expect(node.querySelector('time')?.getAttribute('datetime')).toBe(INSTANT);

      await advance();
      expect(node.textContent).toContain('기간 순매출$0.00');
      expect(node.textContent).toContain('결과 링크 복사');
      await advance(JOB_POLL_INTERVAL_MS * 2);
      expect(
        fetchMock.mock.calls.map(([path, options]) => [
          path,
          options?.method ?? 'GET',
          options?.cache,
          options?.credentials,
        ]),
      ).toEqual(Array.from({ length: 4 }, () => [API + ID, 'GET', 'no-store', 'same-origin']));
    });

    it('예약 직전 수동으로 조회하면 새 진행 응답부터 자동 조회를 예약한다', async () => {
      const manual = deferredResponse();
      fetchMock
        .mockResolvedValueOnce(ok(result(null, 'RUNNING')))
        .mockReturnValueOnce(manual.promise)
        .mockResolvedValueOnce(ok(result()));
      await render();
      await advance(JOB_POLL_INTERVAL_MS - 1);
      await act(async () => {
        const button = node.querySelector('button');
        button?.click();
        button?.click();
      });
      await advance(JOB_POLL_INTERVAL_MS * 2);
      expect(fetchMock).toHaveBeenCalledTimes(2);

      await act(async () => manual.resolve(ok(result(null, 'RUNNING'))));
      await advance(JOB_POLL_INTERVAL_MS - 1);
      expect(fetchMock).toHaveBeenCalledTimes(2);
      await advance(1);
      expect(fetchMock).toHaveBeenCalledTimes(3);
    });

    it.each([
      ['실패', () => ok(result(null, 'FAILED')), '질문 상태실패'],
      ['취소', () => ok(result(null, 'CANCELLED')), '질문 상태취소'],
      ['실행 시간 만료', () => ok(result(null, 'LEASE_EXPIRED')), '질문 상태실행 시간 만료'],
      [
        '잘못된 계약',
        () => ok({ ...result(null, 'RUNNING'), questionId: OTHER_ID }),
        '불러오지 못했습니다.',
      ],
      ['조회 실패', () => fail(503, 'OPERATIONS_ASSISTANT_501'), '불러오지 못했습니다.'],
      ['404', () => fail(404, 'OPERATIONS_ASSISTANT_001'), '질문 결과를 찾을 수 없습니다.'],
      ['401', () => fail(401, 'SECURITY_001'), '로그인이 만료되었습니다.'],
      ['403', () => fail(403, 'SECURITY_005'), '이 기능을 사용할 권한이 없습니다.'],
    ])('%s 응답 뒤 자동 조회를 멈추고 수동 조회를 허용한다', async (_label, response, expected) => {
      fetchMock
        .mockResolvedValueOnce(ok(result(null, 'QUEUED')))
        .mockResolvedValueOnce(response())
        .mockResolvedValueOnce(ok(result(availableZero())));
      await render();
      await advance();
      expect(node.textContent).toContain(expected);
      expect(node.querySelector('table')).toBeNull();
      expect(node.textContent).not.toContain('결과 링크 복사');
      await advance(JOB_POLL_INTERVAL_MS * 2);
      expect(fetchMock).toHaveBeenCalledTimes(2);
      await reload();
      expect(fetchMock).toHaveBeenCalledTimes(3);
      expect(node.textContent).toContain('기간 순매출$0.00');
    });

    it.each([false, true])(
      '탭을 숨기면 예약 또는 진행 중인 자동 조회를 버린다 (요청 시작: %s)',
      async (started) => {
        const oldRead = deferredResponse();
        const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
        const changeVisibility = (state: DocumentVisibilityState) =>
          act(async () => {
            visibility.mockReturnValue(state);
            document.dispatchEvent(new Event('visibilitychange'));
          });
        try {
          fetchMock.mockResolvedValueOnce(ok(result(null, 'RUNNING')));
          if (started) fetchMock.mockReturnValueOnce(oldRead.promise);
          fetchMock.mockResolvedValueOnce(fail(403, 'SECURITY_005'));
          await render();
          if (started) await advance();
          await changeVisibility('hidden');
          if (started) expect(fetchMock.mock.calls[1]?.[1]?.signal?.aborted).toBe(true);
          await advance(JOB_POLL_INTERVAL_MS * 2);
          expect(fetchMock).toHaveBeenCalledTimes(started ? 2 : 1);
          expect(node.textContent).toBe('');

          await changeVisibility('visible');
          await act(async () => oldRead.resolve(ok(result(availableZero()))));
          expect(node.textContent).toContain('이 기능을 사용할 권한이 없습니다.');
          expect(node.querySelector('table')).toBeNull();
          expect(node.textContent).not.toContain('결과 링크 복사');
          expect(fetchMock).toHaveBeenCalledTimes(started ? 3 : 2);
        } finally {
          visibility.mockRestore();
        }
      },
    );

    it.each([false, true])(
      '다른 문서로 이동할 때 예약 또는 진행 중인 자동 조회를 버린다 (요청 시작: %s)',
      async (started) => {
        const previous = deferredResponse();
        const restored = deferredResponse();
        const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
        const changeVisibility = (state: DocumentVisibilityState) =>
          act(async () => {
            visibility.mockReturnValue(state);
            document.dispatchEvent(new Event('visibilitychange'));
          });
        try {
          fetchMock.mockResolvedValueOnce(ok(result(null, 'RUNNING')));
          if (started) fetchMock.mockReturnValueOnce(previous.promise);
          fetchMock
            .mockReturnValueOnce(restored.promise)
            .mockResolvedValueOnce(ok(result(null, 'CANCELLED')));
          await render();
          if (started) await advance();

          await act(async () => pageTransition('pagehide'));
          if (started) expect(fetchMock.mock.calls[1]?.[1]?.signal?.aborted).toBe(true);
          await changeVisibility('hidden');
          await advance(JOB_POLL_INTERVAL_MS * 2);
          const callsBeforeRestore = started ? 2 : 1;
          expect(fetchMock).toHaveBeenCalledTimes(callsBeforeRestore);

          if (started) await changeVisibility('visible');
          expect(fetchMock).toHaveBeenCalledTimes(callsBeforeRestore);
          await act(async () => pageTransition('pageshow'));
          if (!started) await changeVisibility('visible');
          await act(async () => previous.resolve(ok(result(availableZero()))));
          await advance(JOB_POLL_INTERVAL_MS * 2);
          expect(fetchMock).toHaveBeenCalledTimes(callsBeforeRestore + 1);
          expect(node.textContent).toContain('질문 결과를 불러오는 중…');
          expect(node.querySelector('table')).toBeNull();
          expect(node.textContent).not.toContain('결과 링크 복사');

          await act(async () => restored.resolve(ok(result(null, 'QUEUED'))));
          await advance(JOB_POLL_INTERVAL_MS - 1);
          expect(fetchMock).toHaveBeenCalledTimes(callsBeforeRestore + 1);
          await advance(1);
          expect(fetchMock).toHaveBeenCalledTimes(callsBeforeRestore + 2);
          expect(node.textContent).toContain('질문 상태취소');
        } finally {
          visibility.mockRestore();
        }
      },
    );

    it('질문을 전환한 뒤 이전 자동 조회의 지연 응답을 무시한다', async () => {
      const oldRead = deferredResponse();
      const newRead = deferredResponse();
      fetchMock
        .mockResolvedValueOnce(ok(result(null, 'RUNNING')))
        .mockReturnValueOnce(oldRead.promise)
        .mockResolvedValueOnce(ok({ ...result(null, 'QUEUED'), questionId: OTHER_ID }))
        .mockReturnValueOnce(newRead.promise);
      await render();
      await advance();
      await render(OTHER_ID);
      expect(fetchMock.mock.calls[1]?.[1]?.signal?.aborted).toBe(true);
      await render();
      await act(async () => oldRead.resolve(ok(result(availableZero()))));
      await advance(JOB_POLL_INTERVAL_MS * 2);
      expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([
        API + ID,
        API + ID,
        API + OTHER_ID,
        API + ID,
      ]);
      expect(node.textContent).toContain('질문 결과를 불러오는 중…');
      expect(node.querySelector('table')).toBeNull();
      expect(node.textContent).not.toContain('결과 링크 복사');

      await act(async () => newRead.resolve(ok(result(null, 'CANCELLED'))));
      expect(node.textContent).toContain('질문 상태취소');
    });

    it('화면을 떠나면 예약을 버린다', async () => {
      fetchMock.mockResolvedValueOnce(ok(result(null, 'RUNNING')));
      await render();
      await act(async () => root.render(null));
      await advance(JOB_POLL_INTERVAL_MS * 2);
      expect(fetchMock).toHaveBeenCalledTimes(1);
    });
  });

  it('이전 질문의 지연 응답이 현재 질문 화면으로 들어오지 않는다', async () => {
    const first = deferredResponse();
    fetchMock
      .mockReturnValueOnce(first.promise)
      .mockResolvedValueOnce(ok({ ...result(null, 'QUEUED'), questionId: OTHER_ID }));
    await render();
    await render(OTHER_ID);
    await act(async () => first.resolve(ok(result(availableZero()))));

    expect(fetchMock.mock.calls[0]?.[1]?.signal?.aborted).toBe(true);
    expect(node.textContent).toContain('질문 상태대기');
    expect(node.querySelector('table')).toBeNull();
  });
});
