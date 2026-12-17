import { ApiError } from '@cf/api-client';
import { addDays, isDateOnly, periodLength, seoulToday, type Period } from '@/lib/analytics/period';
import { CONVERSATION_SESSION_CHANGED, conversationPath } from './conversations';

/**
 * AI 답변 운영자 피드백 · 품질 지표(#472 · #473). 계약 정본은 `backend/docs/support-conversation-guide.md`
 * "운영자 피드백 어드민 API". 경로는 플래그 `support.ai-feedback.enabled` 가 꺼지면 404 다 — 화면은 오류가 아니라 "기능 꺼짐"으로 본다.
 */

const ADMIN_SUPPORT = '/api/v1/admin/support';
export const FEEDBACK_LIST_API_PATH = `${ADMIN_SUPPORT}/message-feedbacks`;
export const FEEDBACK_SUMMARY_API_PATH = `${ADMIN_SUPPORT}/feedback/summary`;
export const SUPPORT_QUALITY_HREF = '/support/conversations/quality';

export const FEEDBACK_REASONS = [
  ['WRONG_ANSWER', '잘못된 안내'],
  ['NO_EVIDENCE', '근거 없음'],
  ['POLICY_VIOLATION', '정책 위반'],
] as const;

export type FeedbackReason = (typeof FEEDBACK_REASONS)[number][0];

const REASON_LABELS: Record<FeedbackReason, string> = Object.fromEntries(
  FEEDBACK_REASONS,
) as Record<FeedbackReason, string>;

export function feedbackReasonLabel(reason: FeedbackReason): string {
  return REASON_LABELS[reason];
}

export const FEEDBACK_MEMO_MAX = 500;
export const FEEDBACK_MEMO_GUIDE =
  '고객 이름 · 주소 · 주문번호를 적지 마세요(자동으로 가려지지 않습니다). 전화번호 · 이메일 같은 형식 있는 정보만 가려집니다.';
export const FEEDBACK_DISABLED = 'AI 답변 피드백 기능이 꺼져 있습니다.';
export const FEEDBACK_CONFLICT = '이미 다른 내용으로 남긴 피드백이 있습니다.';

export type MyFeedback = {
  feedbackId: string;
  reason: FeedbackReason;
  memo: string | null;
  createdAt: string;
};

export type AiAnswer = {
  messageId: string;
  seq: number;
  sourceCustomerMessageId: string;
  content: string;
  createdAt: string;
  myFeedback: MyFeedback | null;
};

export type AiAnswerPage = { answers: AiAnswer[]; hasNext: boolean; nextCursor: number };

export type FeedbackResult = MyFeedback & { created: boolean };

export type FeedbackItem = {
  feedbackId: string;
  conversationId: string;
  messageId: string;
  reason: FeedbackReason;
  memo: string | null;
  createdAt: string;
  messageContent: string | null;
};

export type FeedbackPage = { items: FeedbackItem[]; nextCursor: string | null };

export type FeedbackReasonCount = {
  reason: FeedbackReason;
  flaggedMessageCount: number;
  feedbackCount: number;
};

export type FeedbackSummary = {
  reasons: FeedbackReasonCount[];
  flaggedMessageCount: number;
  feedbackCount: number;
};

const AI_ANSWER_PAGE_SIZE = 20;
const FEEDBACK_PAGE_SIZE = 20;

export function aiAnswersPath(conversationId: string, cursor: number): string {
  return `${conversationPath(conversationId)}/ai-answers?cursor=${cursor}&size=${AI_ANSWER_PAGE_SIZE}`;
}

export function feedbackPath(conversationId: string, messageId: string): string {
  return `${conversationPath(conversationId)}/messages/${encodeURIComponent(messageId)}/feedback`;
}

export function feedbackListPath(period: Period, cursor: string | null): string {
  const params = new URLSearchParams({ ...period, size: String(FEEDBACK_PAGE_SIZE) });
  if (cursor !== null) params.set('cursor', cursor);
  return `${FEEDBACK_LIST_API_PATH}?${params}`;
}

export function feedbackSummaryPath(period: Period): string {
  return `${FEEDBACK_SUMMARY_API_PATH}?${new URLSearchParams({ ...period })}`;
}

/** 메모 · AI 본문이 담긴 품질 조회. BFF 가 공유 캐시에 남지 않게 `private, no-store` 를 붙인다 */
export function isSupportQualityRead(method: string, pathname: string): boolean {
  const path = pathname.replace(/\/$/, '');
  return (
    method === 'GET' && (path === FEEDBACK_LIST_API_PATH || path === FEEDBACK_SUMMARY_API_PATH)
  );
}

// ---- 기간 (서울 날짜, from 포함 · to 제외, 1~92일) ----

const MAX_QUALITY_DAYS = 92;
export const QUALITY_PERIOD_ERROR =
  '서울 날짜 기준으로 시작일을 포함하고 종료일을 제외해 1~92일을 선택해 주세요.';

/** 오늘을 포함한 최근 7일 — 피드백은 실시간 기록이라 오늘까지 본다 */
export function defaultQualityPeriod(now: Date): Period {
  const today = seoulToday(now);
  return { from: addDays(today, -6), to: addDays(today, 1) };
}

export function qualityPeriodValid({ from, to }: Period): boolean {
  if (!isDateOnly(from) || !isDateOnly(to)) return false;
  // 서울 자정이 UTC 0001-01-01T00:00:00Z 보다 앞서면 서버가 거절한다(0001-01-01 서울 자정 = 0000-12-31T15:00Z).
  if (from <= '0001-01-01') return false;
  const days = periodLength({ from, to }) - 1;
  return days >= 1 && days <= MAX_QUALITY_DAYS;
}

// ---- 응답 파서 ----

function record(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function count(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function id(value: unknown): value is string {
  return typeof value === 'string' && /^[1-9]\d{0,18}$/.test(value);
}

function utcInstant(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    /^\d{4}-\d{2}-\d{2}T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,9})?Z$/.test(value) &&
    isDateOnly(value.slice(0, 10))
  );
}

function reasonOf(value: unknown): FeedbackReason | null {
  const code = record(value) ? value.code : value;
  return typeof code === 'string' && Object.hasOwn(REASON_LABELS, code)
    ? (code as FeedbackReason)
    : null;
}

function memoOf(value: unknown): value is string | null {
  return value === null || typeof value === 'string';
}

function parseMyFeedback(value: unknown): MyFeedback | null | undefined {
  if (value === null) return null;
  if (!record(value)) return undefined;
  const reason = reasonOf(value.reason);
  if (!id(value.feedbackId) || !reason || !memoOf(value.memo) || !utcInstant(value.createdAt)) {
    return undefined;
  }
  return { feedbackId: value.feedbackId, reason, memo: value.memo, createdAt: value.createdAt };
}

export function parseAiAnswerPage(body: unknown): AiAnswerPage | null {
  if (
    !record(body) ||
    !Array.isArray(body.answers) ||
    typeof body.hasNext !== 'boolean' ||
    !count(body.nextCursor)
  ) {
    return null;
  }
  const answers: AiAnswer[] = [];
  for (const answer of body.answers as unknown[]) {
    if (
      !record(answer) ||
      !id(answer.messageId) ||
      !count(answer.seq) ||
      !id(answer.sourceCustomerMessageId) ||
      typeof answer.content !== 'string' ||
      !utcInstant(answer.createdAt)
    ) {
      return null;
    }
    const myFeedback = parseMyFeedback(answer.myFeedback);
    if (myFeedback === undefined) return null;
    answers.push({
      messageId: answer.messageId,
      seq: answer.seq,
      sourceCustomerMessageId: answer.sourceCustomerMessageId,
      content: answer.content,
      createdAt: answer.createdAt,
      myFeedback,
    });
  }
  return { answers, hasNext: body.hasNext, nextCursor: body.nextCursor };
}

export function parseFeedbackResult(
  body: unknown,
  conversationId: string,
  messageId: string,
): FeedbackResult | null {
  if (
    !record(body) ||
    body.conversationId !== conversationId ||
    body.messageId !== messageId ||
    typeof body.created !== 'boolean'
  ) {
    return null;
  }
  const feedback = parseMyFeedback(body);
  return feedback ? { ...feedback, created: body.created } : null;
}

export function parseFeedbackPage(body: unknown): FeedbackPage | null {
  if (
    !record(body) ||
    !Array.isArray(body.items) ||
    (body.nextCursor !== null && (typeof body.nextCursor !== 'string' || body.nextCursor === ''))
  ) {
    return null;
  }
  const items: FeedbackItem[] = [];
  for (const item of body.items as unknown[]) {
    if (!record(item)) return null;
    const reason = reasonOf(item.reason);
    if (
      !id(item.feedbackId) ||
      !id(item.conversationId) ||
      !id(item.messageId) ||
      !reason ||
      !memoOf(item.memo) ||
      !utcInstant(item.createdAt) ||
      !memoOf(item.messageContent)
    ) {
      return null;
    }
    items.push({
      feedbackId: item.feedbackId,
      conversationId: item.conversationId,
      messageId: item.messageId,
      reason,
      memo: item.memo,
      createdAt: item.createdAt,
      messageContent: item.messageContent,
    });
  }
  return { items, nextCursor: body.nextCursor as string | null };
}

export function parseFeedbackSummary(body: unknown, period: Period): FeedbackSummary | null {
  if (
    !record(body) ||
    body.from !== period.from ||
    body.to !== period.to ||
    body.zone !== 'Asia/Seoul' ||
    !Array.isArray(body.reasons) ||
    body.reasons.length !== FEEDBACK_REASONS.length ||
    !count(body.flaggedMessageCount) ||
    !count(body.feedbackCount)
  ) {
    return null;
  }
  const reasons: FeedbackReasonCount[] = [];
  for (const [index, row] of (body.reasons as unknown[]).entries()) {
    if (
      !record(row) ||
      reasonOf(row.reason) !== FEEDBACK_REASONS[index]?.[0] ||
      !count(row.flaggedMessageCount) ||
      !count(row.feedbackCount) ||
      row.flaggedMessageCount > row.feedbackCount
    ) {
      return null;
    }
    reasons.push({
      reason: FEEDBACK_REASONS[index]![0],
      flaggedMessageCount: row.flaggedMessageCount,
      feedbackCount: row.feedbackCount,
    });
  }
  if (body.flaggedMessageCount > body.feedbackCount) return null;
  return {
    reasons,
    flaggedMessageCount: body.flaggedMessageCount,
    feedbackCount: body.feedbackCount,
  };
}

// ---- 대화 이력에 AI 답변 끼우기 ----

export type TimelineEntry<M> =
  { kind: 'message'; message: M } | { kind: 'aiAnswer'; answer: AiAnswer };

/**
 * 고객 · 상담원 메시지 사이에 AI 답변을 원천 고객 메시지 바로 뒤에 끼운다. 원천 메시지가 아직 보이지 않는 답변은 빼고,
 * 원천을 읽으면 그때 나타난다. 같은 원천의 답변이 여럿이면 순번 순이다.
 */
export function interleaveAiAnswers<M extends { id: string }>(
  messages: readonly M[],
  answers: readonly AiAnswer[],
): TimelineEntry<M>[] {
  const bySource = new Map<string, AiAnswer[]>();
  for (const answer of [...answers].sort((a, b) => a.seq - b.seq)) {
    const list = bySource.get(answer.sourceCustomerMessageId) ?? [];
    list.push(answer);
    bySource.set(answer.sourceCustomerMessageId, list);
  }
  return messages.flatMap((message) => [
    { kind: 'message' as const, message },
    ...(bySource.get(message.id) ?? []).map((answer) => ({ kind: 'aiAnswer' as const, answer })),
  ]);
}

export function mergeAiAnswers(previous: readonly AiAnswer[], incoming: readonly AiAnswer[]) {
  const byId = new Map(previous.map((answer) => [answer.messageId, answer]));
  for (const answer of incoming) byId.set(answer.messageId, answer);
  return [...byId.values()].sort((a, b) => a.seq - b.seq);
}

// ---- 등록 입력 · 실패 ----

/** 보낼 메모. 앞뒤 공백만이면 보내지 않는다(서버도 비면 메모 없음으로 저장한다) */
export function feedbackBody(reason: FeedbackReason, memo: string) {
  return memo.trim() === '' ? { reason } : { reason, memo };
}

export function memoError(memo: string): string | null {
  if (memo.length > FEEDBACK_MEMO_MAX) return `메모는 ${FEEDBACK_MEMO_MAX}자 이하로 적어 주세요.`;
  if (memo.includes('\u0000')) return '메모에 넣을 수 없는 문자가 있습니다.';
  return null;
}

export type FeedbackFailure =
  | { kind: 'disabled' }
  | { kind: 'forbidden' }
  | { kind: 'unauthorized'; sessionChanged: boolean }
  | { kind: 'conflict' }
  | { kind: 'field'; field: 'reason' | 'memo'; message: string }
  | { kind: 'rejected'; message: string }
  | { kind: 'unknown' };

/** 피드백 등록 실패를 화면 처리로 가른다 */
export function feedbackFailure(cause: unknown): FeedbackFailure {
  if (!(cause instanceof ApiError)) return { kind: 'unknown' };
  if (cause.kind === 'unauthorized') {
    return { kind: 'unauthorized', sessionChanged: cause.code === CONVERSATION_SESSION_CHANGED };
  }
  if (cause.kind === 'forbidden') return { kind: 'forbidden' };
  if (cause.status === 409 && cause.code === 'SUPPORT_031') return { kind: 'conflict' };
  if (cause.status === 404) {
    return cause.code === 'SUPPORT_030'
      ? { kind: 'rejected', message: '이 대화의 AI 답변이 아니어서 피드백을 남길 수 없습니다.' }
      : { kind: 'disabled' };
  }
  if (cause.status === 400 && cause.code === 'SUPPORT_125') {
    return { kind: 'field', field: 'reason', message: '사유를 다시 선택해 주세요.' };
  }
  if (cause.status === 400 && cause.code === 'SUPPORT_126') {
    return {
      kind: 'field',
      field: 'memo',
      message: `메모는 개인정보를 가린 뒤 ${FEEDBACK_MEMO_MAX}자 이하여야 하고 넣을 수 없는 문자가 없어야 합니다.`,
    };
  }
  if (cause.kind === 'rateLimited') return { kind: 'rejected', message: cause.message };
  if (cause.status !== null && cause.status >= 400 && cause.status < 500) {
    return { kind: 'rejected', message: cause.message };
  }
  return { kind: 'unknown' };
}
