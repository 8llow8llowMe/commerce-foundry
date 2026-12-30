import { ApiError } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { submissionFailure } from './job-request';
import { inquiryLength, SALES_INQUIRY_JOB, salesInquiryBody } from './sales-inquiry';

const ID = '9250000000000001';
const code = (value: string, name = '이름') => ({ code: value, name, description: '설명' });
const won = (amount: number) => ({ amount, currency: 'KRW' });
const net = (extra: Record<string, unknown> = {}) => ({
  kind: code('NET_SALES'),
  unsupportedReason: null,
  period: {
    code: 'LAST_WEEK',
    name: '지난주',
    startDate: '2026-12-21',
    endDate: '2026-12-27',
    zone: 'Asia/Seoul',
    clamped: false,
  },
  requestedCurrency: null,
  evidence: code('AVAILABLE'),
  periodDays: 7,
  recordedDays: 7,
  missingDates: [],
  truncatedDates: [],
  currencies: [{ currency: 'KRW', netSales: won(1000), orderCount: 1, rows: [] }],
  text: '답 문장',
  notices: [],
  answeredAt: '2026-12-30T01:00:00Z',
  ...extra,
});
const view = (answer: unknown, extra: Record<string, unknown> = {}) =>
  SALES_INQUIRY_JOB.readView(
    {
      inquiryId: ID,
      status: code('SUCCEEDED'),
      retryScheduledAt: null,
      failureNotice: null,
      answer,
      ...extra,
    },
    ID,
  );

describe('매출 문장 질문의 입력', () => {
  it('서버와 같이 NFKC와 앞뒤 공백 제거 뒤 코드 포인트로 1~200자를 본다', () => {
    expect(salesInquiryBody('  지난주　순매출？ ')).toEqual({ question: '지난주 순매출?' });
    expect(salesInquiryBody(' 　 ')).toBe('질문을 입력해 주세요.');
    // 두 코드 유닛인 글자도 한 자로 센다
    const emoji = String.fromCodePoint(0x20000);
    expect(inquiryLength(emoji.repeat(200))).toBe(200);
    expect(salesInquiryBody(emoji.repeat(200))).toEqual({ question: emoji.repeat(200) });
    expect(salesInquiryBody('가'.repeat(201))).toContain('200자까지');
  });

  it.each(['어제\n매출', '어제\u0007매출', '어제\u200b매출', '어제\u2028매출', '어제\ud800매출'])(
    '줄바꿈 · 제어 · 보이지 않는 문자는 보내지 않는다 %j',
    (input) => {
      expect(salesInquiryBody(input)).toContain('줄바꿈 없이');
    },
  );
});

describe('매출 문장 질문의 응답', () => {
  it('순매출은 0과 음수도 받고, 접수 응답은 ID와 replayed를 확인한다', () => {
    expect(view(net())?.result).toMatchObject({ figures: { basis: 'net', periodDays: 7 } });
    for (const amount of [0, -5000]) {
      expect(
        view(
          net({
            currencies: [{ currency: 'KRW', netSales: won(amount), orderCount: 0, rows: [] }],
          }),
        )?.result,
      ).toMatchObject({ figures: { currencies: [{ netSales: won(amount) }] } });
    }
    const body = { question: '질문' };
    expect(SALES_INQUIRY_JOB.readReceipt({ inquiryId: ID, replayed: true }, body)).toBe(ID);
    expect(SALES_INQUIRY_JOB.readReceipt({ inquiryId: ID }, body)).toBeNull();
    expect(SALES_INQUIRY_JOB.readReceipt({ inquiryId: 925, replayed: false }, body)).toBeNull();
  });

  it('기록 없음 · 잘림에는 숫자를 두지 않는다', () => {
    expect(
      view(net({ evidence: code('EMPTY'), currencies: [], recordedDays: 0 }))?.result,
    ).toMatchObject({ figures: null });
    expect(
      view(
        net({
          kind: code('TOP_PRODUCTS'),
          evidence: code('TRUNCATED'),
          truncatedDates: ['2026-12-22'],
          currencies: [{ currency: 'KRW', netSales: null, orderCount: null, rows: [] }],
        }),
      )?.result,
    ).toMatchObject({ figures: null, truncatedDates: ['2026-12-22'] });
  });

  it.each([
    ['다른 ID', net(), { inquiryId: '9250000000000002' }],
    ['모르는 상태', net(), { status: code('PAUSED') }],
    ['안내 없는 실패', null, { status: code('FAILED') }],
    ['잘못된 예약 시각', null, { status: code('RETRY_WAITING'), retryScheduledAt: '내일' }],
    ['없는 answer', undefined, {}],
    ['모르는 종류', net({ kind: code('FORECAST') }), {}],
    ['모르는 근거', net({ evidence: code('GUESSED') }), {}],
    ['빈 문장', net({ text: ' ' }), {}],
    ['없는 기간', net({ period: null }), {}],
    ['숫자 없는 순매출', net({ currencies: [] }), {}],
    [
      '정확히 읽을 수 없는 금액',
      net({
        currencies: [{ currency: 'KRW', netSales: won(2 ** 53), orderCount: 1, rows: [] }],
      }),
      {},
    ],
    [
      '통화가 다른 금액',
      net({
        currencies: [{ currency: 'USD', netSales: won(1), orderCount: 1, rows: [] }],
      }),
      {},
    ],
    [
      '겹친 통화',
      net({
        currencies: [1, 2].map((amount) => ({
          currency: 'KRW',
          netSales: won(amount),
          orderCount: 1,
          rows: [],
        })),
      }),
      {},
    ],
    [
      '행 없는 순위',
      net({
        kind: code('TOP_PRODUCTS'),
        currencies: [{ currency: 'KRW', netSales: null, orderCount: null, rows: [] }],
      }),
      {},
    ],
    ['근거가 다른 지원하지 않는 질문', net({ kind: code('UNSUPPORTED') }), {}],
  ])('%s은 읽을 수 없는 응답이다', (_label, answer, extra) => {
    expect(view(answer, extra)).toBeNull();
  });
});

it('접수 실패는 코드와 서버 문구 없이 화면 문구로 바꾼다', () => {
  const failure = (status: number, resultCode: string | null) =>
    submissionFailure(
      new ApiError('server', status, resultCode, '서버 원문'),
      SALES_INQUIRY_JOB.copy,
    );
  expect(failure(400, 'OPERATIONS_ASSISTANT_105').kind).toBe('input');
  expect(failure(400, 'OPERATIONS_ASSISTANT_106').kind).toBe('input');
  expect(failure(400, 'OPERATIONS_ASSISTANT_103').kind).toBe('retry');
  expect(failure(503, 'OPERATIONS_ASSISTANT_502').kind).toBe('disabled');
  for (const [status, resultCode] of [
    [503, 'OPERATIONS_ASSISTANT_503'],
    [500, null],
    [502, 'GATEWAY_002'],
    [504, null],
  ] as const) {
    expect(failure(status, resultCode)).toEqual({
      kind: 'unknown',
      message: SALES_INQUIRY_JOB.copy.unknown,
    });
  }
});
