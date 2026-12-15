import { ApiError } from '@cf/api-client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import { readReportObservation } from '@/lib/home/assistant-evidence';
import {
  ASSISTANT_QUESTION_OPERATOR_HEADER,
  ASSISTANT_QUESTION_PATH,
  ASSISTANT_QUESTION_SESSION_CHANGED,
  assistantQuestionOperator,
  INTAKE_DISABLED,
  INTAKE_UNKNOWN,
  intakeFailure,
  keepsAttempt,
  nextAttempt,
  prepareQuestion,
  submitQuestion,
  type QuestionAttempt,
} from './question-intake';

const fetchMock = vi.fn<typeof fetch>();
const envelope = (dataBody: unknown, status = 200, resultCode: string | null = null) =>
  Response.json({ dataBody, dataHeader: { success: status < 400, resultCode } }, { status });
const signal = () => new AbortController().signal;

const body = {
  periodType: 'WEEKLY',
  date: '2026-11-30',
  currency: 'USD',
  sourceSalesReportJobId: '9007199254740993',
} as const;
const attempt: QuestionAttempt = { body, key: '00000000-0000-4000-8000-000000000001' };
const receipt = (overrides: Record<string, unknown> = {}) => ({
  questionId: '4611686018427387905',
  replayed: false,
  periodType: { code: 'WEEKLY', name: '주간', description: '' },
  startDate: '2026-11-30',
  endDate: '2026-12-06',
  zone: 'Asia/Seoul',
  currency: 'USD',
  ...overrides,
});

function observation(period: string, startDate: string, endDate: string, extra = {}) {
  return {
    periodType: { code: period, name: '', description: '' },
    startDate,
    endDate,
    status: { code: 'GENERATED', name: '', description: '' },
    reportId: '71',
    jobId: '72',
    sourceFailureDate: null,
    ...extra,
  };
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal('fetch', fetchMock);
});
afterEach(() => vi.unstubAllGlobals());

describe('readReportObservation', () => {
  it.each([
    ['DAILY', '2026-12-02', '2026-12-02'],
    ['WEEKLY', '2026-11-30', '2026-12-06'],
    ['MONTHLY', '2026-02-01', '2026-02-28'],
    ['MONTHLY', '2028-02-01', '2028-02-29'],
  ] as const)('%s 의 온전한 기간과 근거 작업 ID를 읽는다', (period, start, end) => {
    expect(readReportObservation(observation(period, start, end), period)).toEqual({
      kind: 'observed',
      date: start,
      endDate: end,
      status: 'GENERATED',
      href: '/reports/sales/71',
      sourceJobId: '72',
    });
  });

  it.each([null, 72, '0', 'javascript:alert(1)'])(
    '저장 행의 작업 ID %j 는 근거 없음으로 낮추고 리포트 상태는 그대로 읽는다',
    (jobId) => {
      const raw = observation('DAILY', '2026-12-02', '2026-12-02', { jobId });
      expect(readReportObservation(raw, 'DAILY')).toMatchObject({
        status: 'GENERATED',
        href: '/reports/sales/71',
        sourceJobId: null,
      });
    },
  );

  it.each([
    [observation('WEEKLY', '2026-12-01', '2026-12-07'), 'WEEKLY'],
    [observation('WEEKLY', '2026-11-30', '2026-12-05'), 'WEEKLY'],
    [observation('MONTHLY', '2026-02-01', '2026-03-01'), 'MONTHLY'],
    [observation('MONTHLY', '2026-02-02', '2026-02-28'), 'MONTHLY'],
    [observation('DAILY', '2026-12-02', '2026-12-02'), 'WEEKLY'],
    [
      observation('WEEKLY', '2026-11-30', '2026-12-06', {
        status: { code: 'SOURCE_UNAVAILABLE' },
        reportId: null,
        sourceFailureDate: '2026-12-07',
      }),
      'WEEKLY',
    ],
  ] as const)('기간이나 근거가 맞지 않으면 실패로 본다 %#', (raw, period) => {
    expect(readReportObservation(raw, period)).toEqual({ kind: 'error' });
  });

  it('주간 원천 실패일은 기간 안이면 받는다', () => {
    const raw = observation('WEEKLY', '2026-11-30', '2026-12-06', {
      status: { code: 'SOURCE_UNAVAILABLE' },
      reportId: null,
      sourceFailureDate: '2026-12-03',
    });
    expect(readReportObservation(raw, 'WEEKLY')).toMatchObject({
      status: 'SOURCE_UNAVAILABLE',
      sourceJobId: null,
    });
  });
});

describe('prepareQuestion', () => {
  it('가장 최근 끝난 기간의 시작일과 저장 리포트 작업 ID로 본문을 만든다', async () => {
    fetchMock.mockResolvedValueOnce(envelope(observation('WEEKLY', '2026-11-30', '2026-12-06')));
    await expect(prepareQuestion('WEEKLY', 'KRW', signal())).resolves.toEqual({
      periodType: 'WEEKLY',
      date: '2026-11-30',
      currency: 'KRW',
      sourceSalesReportJobId: '72',
    });
    expect(fetchMock.mock.calls[0]?.[0]).toBe(
      '/api/v1/admin/reports/sales/scheduled-observation?period=WEEKLY',
    );
  });

  it.each([
    { jobId: null },
    { jobId: 72 },
    {
      status: { code: 'IN_PROGRESS' },
      reportId: null,
    },
  ])('저장된 리포트 근거가 없으면 null 이다 %j', async (extra) => {
    fetchMock.mockResolvedValueOnce(
      envelope(observation('DAILY', '2026-12-02', '2026-12-02', extra)),
    );
    await expect(prepareQuestion('DAILY', 'KRW', signal())).resolves.toBeNull();
  });

  it('확인할 수 없는 관측 응답은 형식 오류다', async () => {
    fetchMock.mockResolvedValueOnce(envelope(observation('DAILY', '2026-12-02', '2026-12-03')));
    await expect(prepareQuestion('DAILY', 'KRW', signal())).rejects.toMatchObject({
      kind: 'invalidResponse',
    });
  });
});

describe('submitQuestion', () => {
  it('키 · 작업자 헤더 · 본문을 보내고 202 접수의 질문 ID를 돌려준다', async () => {
    fetchMock.mockResolvedValueOnce(envelope(receipt({ replayed: true }), 202));
    await expect(submitQuestion(attempt, '105', signal())).resolves.toBe('4611686018427387905');
    const [path, init] = fetchMock.mock.calls[0]!;
    expect(path).toBe(ASSISTANT_QUESTION_PATH);
    expect(init?.method).toBe('POST');
    const headers = new Headers(init?.headers);
    expect(headers.get('idempotency-key')).toBe(attempt.key);
    expect(headers.get(ASSISTANT_QUESTION_OPERATOR_HEADER)).toBe('105');
    expect(JSON.parse(String(init?.body))).toEqual(body);
  });

  it.each([
    [receipt(), 200],
    [receipt({ questionId: 12 }), 202],
    [receipt({ replayed: 'false' }), 202],
    [receipt({ periodType: { code: 'DAILY', name: '', description: '' } }), 202],
    [receipt({ currency: 'KRW' }), 202],
    [receipt({ startDate: '2026-12-01' }), 202],
    [receipt({ endDate: '2026-11-29' }), 202],
    [receipt({ zone: ' ' }), 202],
  ])('접수 형식이 맞지 않으면 결과를 모르는 응답이다 %#', async (data, status) => {
    fetchMock.mockResolvedValueOnce(envelope(data, status));
    const failure = await submitQuestion(attempt, '105', signal()).catch((cause) => cause);
    expect(failure).toBeInstanceOf(ApiError);
    expect(failure.kind).toBe('invalidResponse');
    expect(intakeFailure(failure, 'submission')).toEqual({
      kind: 'unknown',
      message: INTAKE_UNKNOWN,
    });
  });
});

describe('intakeFailure · 시도 재사용', () => {
  const api = (status: number, code: string | null = null, retryAfterSec: number | null = null) =>
    new ApiError('server', status, code, '서버 원문', [], retryAfterSec);

  it.each([
    [new ApiError('network', null, null, null)],
    [new ApiError('unknownOutcome', 502, null, null)],
    [new ApiError('unknownOutcome', 504, null, null)],
    [api(503, 'OPERATIONS_ASSISTANT_503')],
    [api(503, 'BFF_002')],
    [api(500)],
    [new Error('예상하지 못한 오류')],
  ])('결과를 모르는 실패는 같은 시도를 보관한다 %#', (cause) => {
    const failure = intakeFailure(cause, 'submission');
    expect(failure).toEqual({ kind: 'unknown', message: INTAKE_UNKNOWN });
    expect(keepsAttempt(failure)).toBe(true);
  });

  it('429 는 Retry-After(1~60초) 동안 막고 같은 시도를 보관한다', () => {
    const failure = intakeFailure(api(429, 'GATEWAY_006', 7), 'submission');
    expect(failure).toEqual({ kind: 'limited', waitMs: 7000 });
    expect(keepsAttempt(failure)).toBe(true);
    expect(intakeFailure(api(429), 'observation')).toEqual({ kind: 'limited', waitMs: 3000 });
    expect(intakeFailure(api(429, null, 0), 'submission')).toEqual({
      kind: 'limited',
      waitMs: 1000,
    });
    expect(intakeFailure(api(429, null, 3600), 'submission')).toEqual({
      kind: 'limited',
      waitMs: 60_000,
    });
  });

  it.each([
    [api(400, 'OPERATIONS_ASSISTANT_104'), 'retry', '아직 끝나지 않은 기간'],
    [api(400, 'OPERATIONS_ASSISTANT_102'), 'retry', '질문 내용을 다시 확인'],
    [api(409, 'OPERATIONS_ASSISTANT_002'), 'retry', '새 질문으로 접수'],
    [api(404, 'GATEWAY_001'), 'retry', '접수하지 못했습니다'],
    [api(503, 'OPERATIONS_ASSISTANT_502'), 'disabled', INTAKE_DISABLED],
    [api(403, 'SECURITY_005'), 'forbidden', FORBIDDEN_INLINE],
    [api(401, ASSISTANT_QUESTION_SESSION_CHANGED), 'session', '로그인 계정이 바뀌었습니다'],
    [api(401, 'AUTH_001'), 'signedOut', '다시 로그인'],
  ])('처리되지 않은 실패는 시도를 버린다 %#', (cause, kind, message) => {
    const failure = intakeFailure(cause, 'submission');
    expect(failure.kind).toBe(kind);
    expect('message' in failure && failure.message).toContain(message);
    expect('message' in failure && failure.message).not.toContain('서버 원문');
    expect(keepsAttempt(failure)).toBe(false);
  });

  it('리포트 확인 단계의 실패는 아무것도 접수하지 않았으므로 다시 고를 수 있다', () => {
    for (const cause of [
      new ApiError('network', null, null, null),
      new ApiError('invalidResponse', 200, null, null),
      api(503, 'OPERATIONS_ASSISTANT_502'),
      api(400, 'SALES_REPORT_002'),
    ]) {
      expect(intakeFailure(cause, 'observation').kind).toBe('retry');
    }
    expect(intakeFailure(api(403), 'observation').kind).toBe('forbidden');
  });

  it('본문이 같으면 키를 다시 쓰고 다르면 새 키를 만든다', () => {
    expect(nextAttempt(attempt, { ...body })).toBe(attempt);
    const changed = nextAttempt(attempt, { ...body, currency: 'KRW' });
    expect(changed.key).not.toBe(attempt.key);
    expect(changed.key).toMatch(/^[0-9a-f-]{36}$/);
    expect(nextAttempt(null, body).key).not.toBe(attempt.key);
  });

  it('작업자 ID는 REPORT_READ 역할과 숫자 회원 ID일 때만 넘긴다', () => {
    expect(assistantQuestionOperator('MANAGER', '105')).toBe('105');
    expect(assistantQuestionOperator('OWNER', '105')).toBe('105');
    expect(assistantQuestionOperator('STAFF', '105')).toBeNull();
    expect(assistantQuestionOperator(null, '105')).toBeNull();
    expect(assistantQuestionOperator('ADMIN', null)).toBeNull();
  });
});
