import { ApiError, apiFetch, createIdempotencyKey, type Currency } from '@cf/api-client';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import { permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { readReportObservation, reportObservationPath } from '@/lib/home/assistant-evidence';
import { isReportId, type PeriodType } from '@/lib/sales-report/query';
import { isReportDate } from '@/lib/sales-report/report';

/** 어드민 질문 접수(`backend/docs/operations-assistant.md` 어드민 질문 접수). 정확한 컬렉션 경로의 POST 만 있다. */
export const ASSISTANT_QUESTION_PATH = '/api/v1/admin/assistant/questions';
export const ASSISTANT_QUESTION_OPERATOR_HEADER = 'x-cf-assistant-question-operator';
export const ASSISTANT_QUESTION_SESSION_CHANGED = 'BFF_ASSISTANT_QUESTION_SESSION_CHANGED';

/** 화면이 고르는 정해진 질문. 문장으로 묻는 것은 `sales-inquiry.ts` 다. 기간은 매장 시간대에서 가장 최근에 끝난 기간이다. */
export const QUESTION_PRESETS: readonly { period: PeriodType; label: string }[] = [
  { period: 'DAILY', label: '어제 순매출은 얼마였나요?' },
  { period: 'WEEKLY', label: '지난주 순매출은 얼마였나요?' },
  { period: 'MONTHLY', label: '지난달 순매출은 얼마였나요?' },
];

export const QUESTION_CURRENCIES: readonly { currency: Currency; label: string }[] = [
  { currency: 'KRW', label: '원화(KRW)' },
  { currency: 'USD', label: '달러(USD)' },
];

export type QuestionBody = Readonly<{
  periodType: PeriodType;
  date: string;
  currency: Currency;
  sourceSalesReportJobId: string;
}>;

/** 멱등 키는 본문과 한 묶음이다. 같은 키는 같은 본문으로만 다시 보낸다(`docs/api-client.md` §4). */
export type QuestionAttempt = Readonly<{ body: QuestionBody; key: string }>;

/** 화면 노출만 정한다. `REPORT_READ` 인가의 정본은 서버다(ADMIN · OWNER · MANAGER). */
export function assistantQuestionOperator(
  role: OperatorRole | null,
  memberId: string | null,
): string | null {
  return permissionsOf(role)?.includes('REPORT_READ') && isReportId(memberId) ? memberId : null;
}

function sameBody(a: QuestionBody, b: QuestionBody): boolean {
  return (
    a.periodType === b.periodType &&
    a.date === b.date &&
    a.currency === b.currency &&
    a.sourceSalesReportJobId === b.sourceSalesReportJobId
  );
}

/** 보관한 시도와 본문이 같으면 그 키를 다시 쓰고, 다르거나 없으면 새 키를 만든다. */
export function nextAttempt(previous: QuestionAttempt | null, body: QuestionBody): QuestionAttempt {
  return previous && sameBody(previous.body, body)
    ? previous
    : { body, key: createIdempotencyKey() };
}

/**
 * 선택한 기간의 가장 최근 끝난 정기 리포트를 확인해 질문 본문을 만든다.
 * 저장된 리포트가 없거나(작업 ID 없는 예전 행 포함) 다른 상태면 null — 근거가 없어 답할 수 없다.
 */
export async function prepareQuestion(
  period: PeriodType,
  currency: Currency,
  signal: AbortSignal,
): Promise<QuestionBody | null> {
  const raw = await apiFetch<unknown>(reportObservationPath(period), {
    cache: 'no-store',
    signal,
  });
  const observation = readReportObservation(raw, period);
  if (observation.kind === 'error') throw new ApiError('invalidResponse', 200, null, null);
  if (observation.status !== 'GENERATED' || observation.sourceJobId === null) return null;
  return {
    periodType: period,
    date: observation.date,
    currency,
    sourceSalesReportJobId: observation.sourceJobId,
  };
}

function isReceipt(value: unknown, body: QuestionBody): value is { questionId: string } {
  if (typeof value !== 'object' || value === null) return false;
  const { questionId, replayed, periodType, startDate, endDate, zone, currency } = value as Record<
    string,
    unknown
  >;
  if (typeof periodType !== 'object' || periodType === null) return false;
  const { code, name, description } = periodType as Record<string, unknown>;
  return (
    isReportId(questionId) &&
    typeof replayed === 'boolean' &&
    code === body.periodType &&
    typeof name === 'string' &&
    typeof description === 'string' &&
    isReportDate(startDate) &&
    isReportDate(endDate) &&
    startDate <= body.date &&
    body.date <= endDate &&
    typeof zone === 'string' &&
    zone.trim().length > 0 &&
    currency === body.currency
  );
}

/** 질문을 접수하고 질문 ID를 돌려준다. 202 와 응답 형식이 맞지 않으면 결과를 모르는 실패다. */
export async function submitQuestion(
  attempt: QuestionAttempt,
  operatorId: string,
  signal: AbortSignal,
): Promise<string> {
  let status = 0;
  const data = await apiFetch<unknown>(
    ASSISTANT_QUESTION_PATH,
    {
      method: 'POST',
      json: attempt.body,
      headers: { [ASSISTANT_QUESTION_OPERATOR_HEADER]: operatorId },
      idempotencyKey: attempt.key,
      signal,
    },
    async (input, init) => {
      const response = await fetch(input, init);
      status = response.status;
      return response;
    },
  );
  if (status !== 202 || !isReceipt(data, attempt.body)) {
    throw new ApiError('invalidResponse', status, null, null);
  }
  return data.questionId;
}

export type IntakeFailure =
  /** 접수됐는지 모른다. 같은 키 · 같은 본문으로만 다시 확인한다. */
  | { kind: 'unknown'; message: string }
  /** 요청 제한. 보관한 시도가 있으면 그대로 다시 보낸다. */
  | { kind: 'limited'; waitMs: number }
  /** 처리되지 않은 요청. 시도를 버리고 다시 고를 수 있다. */
  | { kind: 'retry'; message: string }
  /** 이 화면에서 더 보낼 수 없다. */
  | { kind: 'disabled' | 'forbidden' | 'session' | 'signedOut'; message: string };

export const INTAKE_UNKNOWN =
  '질문이 접수됐는지 확인하지 못했습니다. 접수 결과를 다시 확인해 주세요.';
export const INTAKE_DISABLED =
  '지금은 운영 비서에게 질문할 수 없습니다. 기능이 준비되면 다시 이용해 주세요.';
const MAX_WAIT_SEC = 60;

/**
 * 실패를 화면 처리로 바꾼다. 서버 코드 · 문구는 화면에 내지 않는다.
 * `stage` 는 실패한 단계다 — 리포트 확인(GET)은 아무것도 접수하지 않으므로 결과를 모르는 실패가 없다.
 */
export function intakeFailure(cause: unknown, stage: 'observation' | 'submission'): IntakeFailure {
  const error = cause instanceof ApiError && cause.kind !== 'invalidResponse' ? cause : null;
  if (error?.status === 401) {
    return error.code === ASSISTANT_QUESTION_SESSION_CHANGED
      ? {
          kind: 'session',
          message: '로그인 계정이 바뀌었습니다. 현재 계정에서 홈 화면을 다시 열어 주세요.',
        }
      : { kind: 'signedOut', message: '로그인이 만료되었습니다. 다시 로그인한 뒤 질문해 주세요.' };
  }
  if (error?.status === 403) return { kind: 'forbidden', message: FORBIDDEN_INLINE };
  if (error?.status === 429) {
    // 스토어프론트 쿨다운과 같은 범위(기본 3초, 1~60초). 더 길면 다시 눌렀을 때 서버가 남은 시간을 다시 알려 준다.
    const waitSec = Math.min(MAX_WAIT_SEC, Math.max(1, error.retryAfterSec ?? 3));
    return { kind: 'limited', waitMs: waitSec * 1000 };
  }
  if (stage === 'observation') {
    return {
      kind: 'retry',
      message: '매출 리포트를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    };
  }
  if (error?.status === 503 && error.code === 'OPERATIONS_ASSISTANT_502') {
    return { kind: 'disabled', message: INTAKE_DISABLED };
  }
  if (error?.status === 400) {
    return {
      kind: 'retry',
      message:
        error.code === 'OPERATIONS_ASSISTANT_104'
          ? '아직 끝나지 않은 기간입니다. 잠시 후 다시 질문해 주세요.'
          : '질문 내용을 다시 확인해 주세요.',
    };
  }
  if (error?.status === 409) {
    return {
      kind: 'retry',
      message: '이전 질문과 내용이 달라 접수하지 않았습니다. 다시 보내면 새 질문으로 접수합니다.',
    };
  }
  if (error && error.status !== null && error.status >= 400 && error.status < 500) {
    return { kind: 'retry', message: '질문을 접수하지 못했습니다. 잠시 후 다시 보내 주세요.' };
  }
  // 연결 실패 · 502/504 · 형식이 맞지 않는 응답 · 503(저장 실패 포함) · 그 밖 5xx
  return { kind: 'unknown', message: INTAKE_UNKNOWN };
}

/** 같은 시도(키 · 본문)를 다시 보내도 되는 실패인지 */
export function keepsAttempt(failure: IntakeFailure): boolean {
  return failure.kind === 'unknown' || failure.kind === 'limited';
}
