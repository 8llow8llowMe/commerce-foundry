import { ApiError, apiFetch } from '@cf/api-client';
import type { AccessDenied } from '@/lib/api-errors';
import type { CodeName } from '@/lib/product/detail';
import { isReportId } from '@/lib/sales-report/query';
import { ASSISTANT_QUESTION_OPERATOR_HEADER, intakeFailure } from './question-intake';
import { isInstant, isRecord } from './question-result';

/**
 * 접수(202)한 뒤 요청자가 결과를 조회하는 운영 비서 작업 — 매출 문장 질문과 탐지 결과 설명(#224)이 함께 쓴다.
 * 계약 정본은 `backend/docs/operations-assistant.md` "매출 문장 문의" · "탐지 결과 설명"이다.
 */
export type AssistantJob<Body extends object, Result> = {
  /** 접수 컬렉션 경로. 조회는 `<path>/<id>` 다 */
  path: string;
  /** 202 본문이 이 요청의 접수 결과면 작업 ID, 아니면 null */
  readReceipt: (value: unknown, body: Body) => string | null;
  /** 조회 응답. 화면에 쓰는 값이 계약과 다르면 null */
  readView: (value: unknown, id: string) => JobView<Result> | null;
  copy: JobCopy;
};

export type JobCopy = {
  sending: string;
  unknown: string;
  /** 따로 정하지 않은 4xx */
  retry: string;
  /** 접수 오류 코드별 처리. 코드와 서버 문구는 화면에 내지 않는다 */
  byCode: Readonly<Record<string, SubmissionFailure>>;
  /** 조회 404 */
  notFound: string;
};

const FINISHED = ['SUCCEEDED', 'FAILED', 'CANCELLED', 'LEASE_EXPIRED'] as const;
const UNFINISHED = ['QUEUED', 'RUNNING', 'RETRY_WAITING'] as const;
type JobStatusCode = (typeof FINISHED)[number] | (typeof UNFINISHED)[number];

export type JobView<Result> = {
  status: CodeName & { code: JobStatusCode };
  /** RETRY_WAITING 일 때만 */
  retryScheduledAt: string | null;
  /** FAILED 일 때만 */
  failureNotice: string | null;
  /** SUCCEEDED 여도 저장된 결과를 서버가 읽지 못하면 null 이다 */
  result: Result | null;
};

export function isUnfinished({ status }: JobView<unknown>): boolean {
  return UNFINISHED.some((code) => code === status.code);
}

export function isText(value: unknown): value is string {
  return typeof value === 'string' && value.trim().length > 0;
}

export function isCodeName(value: unknown): value is CodeName {
  return (
    isRecord(value) &&
    isText(value.code) &&
    isText(value.name) &&
    typeof value.description === 'string'
  );
}

export function isCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

export function listOf<T>(value: unknown, guard: (item: unknown) => item is T): value is T[] {
  return Array.isArray(value) && value.every(guard);
}

function isJobStatus(value: unknown): value is JobView<unknown>['status'] {
  return isCodeName(value) && [...FINISHED, ...UNFINISHED].some((code) => code === value.code);
}

/** 두 조회 응답의 공통 부분. `resultField` 는 SUCCEEDED 일 때만 읽는다. */
export function readJobView<Result>(
  value: unknown,
  { idField, id, resultField }: { idField: string; id: string; resultField: string },
  readResult: (value: unknown) => Result | null,
): JobView<Result> | null {
  if (!isRecord(value) || value[idField] !== id || !isJobStatus(value.status)) return null;
  const { status, retryScheduledAt, failureNotice } = value;
  const view = { status, retryScheduledAt: null, failureNotice: null, result: null };
  switch (status.code) {
    case 'RETRY_WAITING':
      if (retryScheduledAt === null) return view;
      return isInstant(retryScheduledAt) ? { ...view, retryScheduledAt } : null;
    case 'FAILED':
      return isText(failureNotice) ? { ...view, failureNotice } : null;
    case 'SUCCEEDED': {
      const raw = value[resultField];
      if (raw === null) return view;
      const result = readResult(raw);
      return result === null ? null : { ...view, result };
    }
    default:
      return view;
  }
}

/** 멱등 키는 본문과 한 묶음이다. 같은 키는 같은 본문으로만 다시 보낸다(`docs/api-client.md` §4). */
export type JobAttempt<Body> = Readonly<{ body: Body; key: string }>;

/** 접수하고 작업 ID를 돌려준다. 202 와 응답 형식이 맞지 않으면 결과를 모르는 실패다. */
export async function submitJob<Body extends object>(
  job: Pick<AssistantJob<Body, unknown>, 'path' | 'readReceipt'>,
  attempt: JobAttempt<Body>,
  operatorId: string,
  signal: AbortSignal,
): Promise<string> {
  let status = 0;
  const data = await apiFetch<unknown>(
    job.path,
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
  const id = status === 202 ? job.readReceipt(data, attempt.body) : null;
  if (id === null) throw new ApiError('invalidResponse', status, null, null);
  return id;
}

/** 접수 응답의 공통 부분(ID · replayed)을 읽는다. */
export function readReceiptId(value: unknown, idField: string): string | null {
  if (!isRecord(value) || typeof value.replayed !== 'boolean') return null;
  const id = value[idField];
  return isReportId(id) ? id : null;
}

export type SubmissionFailure =
  /** 접수됐는지 모른다. 같은 키 · 같은 본문으로만 다시 확인한다. */
  | { kind: 'unknown'; message: string }
  /** 요청 제한. 보관한 시도를 그대로 다시 보낸다. */
  | { kind: 'limited'; waitMs: number }
  /** 처리되지 않은 요청. 시도를 버린다. `input` 은 입력 칸의 오류다. */
  | { kind: 'retry' | 'input'; message: string }
  /** 이 화면에서 더 보낼 수 없다. */
  | { kind: 'disabled' | 'forbidden' | 'session' | 'signedOut'; message: string };

export const SESSION_CHANGED =
  '로그인 계정이 바뀌었습니다. 현재 계정에서 이 화면을 다시 열어 주세요.';
export const SIGNED_OUT = '로그인이 만료되었습니다. 다시 로그인해 주세요.';

/** 접수 실패의 분류는 정해진 질문 접수(`intakeFailure`)와 같고, 코드별 처리와 문구만 화면마다 다르다. */
export function submissionFailure(cause: unknown, copy: JobCopy): SubmissionFailure {
  const known =
    cause instanceof ApiError && cause.code !== null ? copy.byCode[cause.code] : undefined;
  if (known) return known;
  const failure = intakeFailure(cause, 'submission');
  switch (failure.kind) {
    case 'unknown':
      return { kind: 'unknown', message: copy.unknown };
    case 'retry':
      return { kind: 'retry', message: copy.retry };
    case 'session':
      return { kind: 'session', message: SESSION_CHANGED };
    case 'signedOut':
      return { kind: 'signedOut', message: SIGNED_OUT };
    default:
      return failure;
  }
}

/** 조회 실패의 종류. `invalid` 는 계약과 다른 응답이다. */
export type JobProblem = AccessDenied | 'notFound' | 'invalid' | 'failed';
