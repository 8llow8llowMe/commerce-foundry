import { ApiError } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import {
  aiAnswersPath,
  defaultQualityPeriod,
  feedbackBody,
  feedbackFailure,
  feedbackListPath,
  feedbackPath,
  feedbackSummaryPath,
  interleaveAiAnswers,
  isSupportQualityRead,
  memoError,
  parseAiAnswerPage,
  parseFeedbackPage,
  parseFeedbackResult,
  parseFeedbackSummary,
  qualityPeriodValid,
  type AiAnswer,
} from './ai-feedback';
import { CONVERSATION_SESSION_CHANGED } from './conversations';

const reason = (code: string) => ({ code, name: '서버 이름', description: '' });
const createdAt = '2026-12-01T01:02:03.123456Z';
const answer = {
  messageId: '31',
  seq: 3,
  sourceCustomerMessageId: '30',
  content: '합성 답변',
  createdAt,
  myFeedback: null,
};

describe('경로', () => {
  it('대화 · 메시지 아이디와 기간 · 불투명 커서를 그대로 싣는다', () => {
    expect(aiAnswersPath('12', 40)).toBe(
      '/api/v1/admin/support/conversations/12/ai-answers?cursor=40&size=20',
    );
    expect(feedbackPath('12', '31')).toBe(
      '/api/v1/admin/support/conversations/12/messages/31/feedback',
    );
    const period = { from: '2026-11-01', to: '2026-12-01' };
    expect(feedbackListPath(period, null)).toBe(
      '/api/v1/admin/support/message-feedbacks?from=2026-11-01&to=2026-12-01&size=20',
    );
    expect(feedbackListPath(period, 'MTIz-NA')).toContain('&cursor=MTIz-NA');
    expect(feedbackSummaryPath(period)).toBe(
      '/api/v1/admin/support/feedback/summary?from=2026-11-01&to=2026-12-01',
    );
  });

  it('품질 조회 GET 만 개인 캐시 대상으로 고른다', () => {
    expect(isSupportQualityRead('GET', '/api/v1/admin/support/message-feedbacks')).toBe(true);
    expect(isSupportQualityRead('GET', '/api/v1/admin/support/feedback/summary/')).toBe(true);
    expect(isSupportQualityRead('POST', '/api/v1/admin/support/message-feedbacks')).toBe(false);
    expect(isSupportQualityRead('GET', '/api/v1/admin/support/metrics')).toBe(false);
  });
});

describe('기간 (서울, to 제외, 1~92일)', () => {
  it('기본은 오늘을 포함한 최근 7일이다', () => {
    expect(defaultQualityPeriod(new Date('2026-12-05T15:00:00Z'))).toEqual({
      from: '2026-11-30',
      to: '2026-12-07',
    });
  });

  it.each([
    [{ from: '2026-11-01', to: '2026-11-02' }, true],
    [{ from: '2026-09-01', to: '2026-12-02' }, true],
    [{ from: '2026-09-01', to: '2026-12-03' }, false],
    [{ from: '2026-11-01', to: '2026-11-01' }, false],
    [{ from: '0001-01-01', to: '0001-01-02' }, false],
    [{ from: '0001-01-02', to: '0001-01-03' }, true],
    [{ from: '2026-02-29', to: '2026-03-01' }, false],
  ])('%j → %s', (period, valid) => {
    expect(qualityPeriodValid(period)).toBe(valid);
  });
});

describe('AI 답변 페이지', () => {
  it('내 피드백 사유를 코드로 읽는다', () => {
    const page = parseAiAnswerPage({
      answers: [
        answer,
        {
          ...answer,
          messageId: '33',
          seq: 5,
          myFeedback: { feedbackId: '9', reason: reason('NO_EVIDENCE'), memo: null, createdAt },
        },
      ],
      hasNext: false,
      nextCursor: 5,
    });
    expect(page?.answers[1]?.myFeedback).toEqual({
      feedbackId: '9',
      reason: 'NO_EVIDENCE',
      memo: null,
      createdAt,
    });
  });

  it.each([
    { answers: [{ ...answer, messageId: 31 }], hasNext: false, nextCursor: 3 },
    {
      answers: [{ ...answer, myFeedback: { reason: reason('OTHER') } }],
      hasNext: false,
      nextCursor: 3,
    },
    { answers: [answer], hasNext: 'no', nextCursor: 3 },
    { answers: [answer], hasNext: false, nextCursor: -1 },
    { answers: [{ ...answer, createdAt: '2026-12-01 01:02:03' }], hasNext: false, nextCursor: 3 },
  ])('계약에 맞지 않으면 받지 않는다 (%j)', (body) => {
    expect(parseAiAnswerPage(body)).toBeNull();
  });
});

describe('대화 이력에 AI 답변 끼우기', () => {
  const messages = [{ id: '30' }, { id: '32' }, { id: '34' }];
  const answers: AiAnswer[] = [
    { ...answer, messageId: '35', seq: 6, sourceCustomerMessageId: '30' },
    { ...answer, messageId: '31', seq: 3, sourceCustomerMessageId: '30' },
    { ...answer, messageId: '99', seq: 99, sourceCustomerMessageId: '98' },
  ];

  it('원천 고객 메시지 바로 뒤에 순번 순으로 놓고, 원천이 아직 없는 답변은 뺀다', () => {
    expect(
      interleaveAiAnswers(messages, answers).map((entry) =>
        entry.kind === 'message' ? entry.message.id : `ai-${entry.answer.messageId}`,
      ),
    ).toEqual(['30', 'ai-31', 'ai-35', '32', '34']);
  });
});

describe('피드백 등록', () => {
  it('빈 메모는 보내지 않는다', () => {
    expect(feedbackBody('WRONG_ANSWER', '  ')).toEqual({ reason: 'WRONG_ANSWER' });
    expect(feedbackBody('WRONG_ANSWER', ' 메모 ')).toEqual({
      reason: 'WRONG_ANSWER',
      memo: ' 메모 ',
    });
  });

  it('메모는 500자까지이고 NUL 을 막는다', () => {
    expect(memoError('가'.repeat(500))).toBeNull();
    expect(memoError('가'.repeat(501))).toContain('500자');
    expect(memoError('a\u0000b')).not.toBeNull();
  });

  it('201 · 200 결과를 같은 대화 · 메시지일 때만 받는다', () => {
    const body = {
      feedbackId: '7',
      conversationId: '12',
      messageId: '31',
      reason: reason('POLICY_VIOLATION'),
      memo: '가린 메모',
      createdAt,
      created: false,
    };
    expect(parseFeedbackResult(body, '12', '31')).toEqual({
      feedbackId: '7',
      reason: 'POLICY_VIOLATION',
      memo: '가린 메모',
      createdAt,
      created: false,
    });
    expect(parseFeedbackResult(body, '12', '32')).toBeNull();
  });

  const error = (status: number, code: string | null, kind = 'server' as ApiError['kind']) =>
    new ApiError(kind, status, code, '서버 문구');

  it.each([
    [error(409, 'SUPPORT_031', 'conflict'), { kind: 'conflict' }],
    [error(404, 'COMMON_001', 'notFound'), { kind: 'disabled' }],
    [error(404, 'SUPPORT_030', 'notFound'), { kind: 'rejected' }],
    [error(400, 'SUPPORT_125'), { kind: 'field', field: 'reason' }],
    [error(400, 'SUPPORT_126'), { kind: 'field', field: 'memo' }],
    [error(403, 'SECURITY_005', 'forbidden'), { kind: 'forbidden' }],
    [error(401, null, 'unauthorized'), { kind: 'unauthorized', sessionChanged: false }],
    [
      error(401, CONVERSATION_SESSION_CHANGED, 'unauthorized'),
      { kind: 'unauthorized', sessionChanged: true },
    ],
    [error(429, 'GATEWAY_006', 'rateLimited'), { kind: 'rejected', message: '서버 문구' }],
    [error(504, null, 'unknownOutcome'), { kind: 'unknown' }],
    [new TypeError('offline'), { kind: 'unknown' }],
  ])('%s 실패를 화면 처리로 가른다', (cause, expected) => {
    expect(feedbackFailure(cause)).toMatchObject(expected);
  });
});

describe('품질 조회 응답', () => {
  const period = { from: '2026-11-01', to: '2026-12-01' };
  const summary = {
    ...period,
    zone: 'Asia/Seoul',
    reasons: [
      { reason: reason('WRONG_ANSWER'), flaggedMessageCount: 4, feedbackCount: 5 },
      { reason: reason('NO_EVIDENCE'), flaggedMessageCount: 0, feedbackCount: 0 },
      { reason: reason('POLICY_VIOLATION'), flaggedMessageCount: 2, feedbackCount: 2 },
    ],
    flaggedMessageCount: 5,
    feedbackCount: 7,
  };

  it('사유 순서 · 0 행 · 대표값을 보존한다', () => {
    expect(parseFeedbackSummary(summary, period)).toEqual({
      reasons: [
        { reason: 'WRONG_ANSWER', flaggedMessageCount: 4, feedbackCount: 5 },
        { reason: 'NO_EVIDENCE', flaggedMessageCount: 0, feedbackCount: 0 },
        { reason: 'POLICY_VIOLATION', flaggedMessageCount: 2, feedbackCount: 2 },
      ],
      flaggedMessageCount: 5,
      feedbackCount: 7,
    });
  });

  it.each([
    { ...summary, to: '2026-12-02' },
    { ...summary, zone: 'UTC' },
    { ...summary, reasons: [...summary.reasons].reverse() },
    { ...summary, reasons: summary.reasons.slice(1) },
    { ...summary, flaggedMessageCount: 8 },
  ])('맞지 않는 집계는 받지 않는다 (%j)', (body) => {
    expect(parseFeedbackSummary(body, period)).toBeNull();
  });

  const item = {
    feedbackId: '7',
    conversationId: '12',
    messageId: '31',
    reason: reason('WRONG_ANSWER'),
    memo: null,
    createdAt,
    messageContent: null,
  };

  it('개선 목록의 null 본문 · 메모와 불투명 커서를 보존한다', () => {
    expect(parseFeedbackPage({ items: [item], nextCursor: 'MTIz-NA' })).toEqual({
      items: [{ ...item, reason: 'WRONG_ANSWER' }],
      nextCursor: 'MTIz-NA',
    });
    expect(parseFeedbackPage({ items: [], nextCursor: null })).toEqual({
      items: [],
      nextCursor: null,
    });
    expect(parseFeedbackPage({ items: [item], nextCursor: '' })).toBeNull();
    expect(
      parseFeedbackPage({ items: [{ ...item, conversationId: 12 }], nextCursor: null }),
    ).toBeNull();
  });
});
