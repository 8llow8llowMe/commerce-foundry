import { describe, expect, it, vi } from 'vitest';
import { reviewStructuredQuestion } from './question-entry';

const fields = {
  periodType: 'WEEKLY',
  date: '2026-11-28',
  currency: 'KRW',
  sourceSalesReportJobId: '9250000000000002',
  requestKey: 'ABCDEF12-3456-4789-ABCD-EF1234567890',
};
const context = { role: 'MANAGER', storeToday: '2026-11-30' } as const;
const id = '9250000000000001';
const same = () => vi.fn(async () => ({ status: 'SAME_ACTIVE_REQUEST' as const, questionId: id }));

describe('운영 비서 순매출 질문 합성 경계', () => {
  it.each(['ADMIN', 'OWNER', 'MANAGER'] as const)(
    '%s의 종료된 기간·통화·문자열 원천 ID와 동일 요청 키를 전달한다',
    async (role) => {
      const review = same();
      await expect(reviewStructuredQuestion(fields, { ...context, role }, review)).resolves.toBe(
        '/assistant/questions/' + id,
      );
      expect(review).toHaveBeenCalledExactlyOnceWith({
        ...fields,
        requestKey: fields.requestKey.toLowerCase(),
      });
    },
  );

  it.each([
    ['DAILY', '2026-11-29', '2026-11-30', 'KRW'],
    ['MONTHLY', '2024-02-29', '2024-03-01', 'USD'],
    ['WEEKLY', '2026-12-31', '2027-01-04', 'USD'],
  ])(
    '일·주·월 경계가 지난 %s %s를 매장 날짜 %s 기준으로 받는다',
    async (periodType, date, storeToday, currency) => {
      const review = same();
      await expect(
        reviewStructuredQuestion(
          { ...fields, periodType, date, currency },
          { ...context, storeToday },
          review,
        ),
      ).resolves.toBe('/assistant/questions/' + id);
      expect(review).toHaveBeenCalledExactlyOnceWith({
        ...fields,
        periodType,
        date,
        currency,
        requestKey: fields.requestKey.toLowerCase(),
      });
    },
  );

  it.each([
    [{ periodType: 'DAILY', date: '2026-11-30' }, '2026-11-30'],
    [{ date: '2026-11-24' }, '2026-11-29'],
    [{ periodType: 'MONTHLY', date: '2024-02-01' }, '2024-02-29'],
    [{ date: '2026-12-01' }, '2026-11-30'],
    [{ date: '2023-02-29' }, '2026-11-30'],
    [{ date: '0000-01-01' }, '2026-11-30'],
    [{ date: '' }, '2026-11-30'],
    [{ periodType: 'QUARTERLY' }, '2026-11-30'],
    [{ currency: 'JPY' }, '2026-11-30'],
    [{ sourceSalesReportJobId: '9223372036854775808' }, '2026-11-30'],
    [{ sourceSalesReportJobId: '0' }, '2026-11-30'],
    [{ requestKey: '' }, '2026-11-30'],
    [{ requestKey: 'not-a-uuid' }, '2026-11-30'],
    [{}, '2026-02-30'],
  ] as const)(
    '부적합 입력 %j 또는 매장 날짜 %s에서 조회하지 않는다',
    async (change, storeToday) => {
      const review = same();
      await expect(
        reviewStructuredQuestion({ ...fields, ...change }, { ...context, storeToday }, review),
      ).resolves.toBeNull();
      expect(review).not.toHaveBeenCalled();
    },
  );

  it.each(['STAFF', null] as const)(
    '%s의 조회 권한이 확인되지 않으면 어댑터를 호출하지 않는다',
    async (role) => {
      const review = same();
      await expect(
        reviewStructuredQuestion(fields, { ...context, role }, review),
      ).resolves.toBeNull();
      expect(review).not.toHaveBeenCalled();
    },
  );

  it.each(['AWAITING_REGISTRATION_POLICY', 'REQUEST_CONFLICT', 'DENIED'] as const)(
    '%s에서는 ID 모양의 값이 있어도 결과 URL을 내지 않는다',
    async (status) => {
      const review = vi.fn(async () => ({ status, questionId: id }));
      await expect(reviewStructuredQuestion(fields, context, review)).resolves.toBeNull();
      expect(review).toHaveBeenCalledTimes(1);
    },
  );

  it.each([
    null,
    9250000000000001,
    '0925',
    '0',
    '9223372036854775808',
    'https://example.test/1',
    '1?source=2',
    fields.sourceSalesReportJobId,
  ])('질문 ID로 사용할 수 없는 %s에서 결과 URL을 만들지 않는다', async (questionId) => {
    const review = vi.fn(async () => ({ status: 'SAME_ACTIVE_REQUEST' as const, questionId }));
    await expect(reviewStructuredQuestion(fields, context, review)).resolves.toBeNull();
  });

  it('합성 어댑터가 실패하면 결과 URL이나 자동 재호출을 만들지 않는다', async () => {
    const review = vi.fn().mockRejectedValue(new Error('unavailable'));
    await expect(reviewStructuredQuestion(fields, context, review)).rejects.toThrow('unavailable');
    expect(review).toHaveBeenCalledTimes(1);
  });
});
