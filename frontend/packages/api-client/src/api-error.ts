import type { DataHeader, FieldErrorItem } from './envelope';

export type ApiErrorKind =
  | 'network'
  | 'invalidResponse'
  | 'validation'
  | 'unauthorized'
  | 'forbidden'
  | 'notFound'
  | 'conflict'
  | 'unknownOutcome'
  | 'unavailable'
  | 'rateLimited'
  | 'server';

const DEFAULT_MESSAGES: Record<ApiErrorKind, string> = {
  network: '네트워크 연결을 확인해 주세요.',
  invalidResponse: '일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.',
  validation: '입력값을 확인해 주세요.',
  unauthorized: '로그인이 필요합니다.',
  forbidden: '접근 권한이 없습니다.',
  notFound: '요청한 정보를 찾을 수 없습니다.',
  conflict: '요청을 처리하고 있습니다. 잠시 후 결과를 확인해 주세요.',
  unknownOutcome: '처리 결과를 확인하지 못했습니다. 잠시 후 결과를 확인해 주세요.',
  unavailable: '서비스가 잠시 응답하지 않습니다. 잠시 후 다시 시도해 주세요.',
  rateLimited: '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.',
  server: '일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요.',
};

/**
 * 서버 문구가 기술 용어라 고객 · 운영자에게 그대로 보이면 안 되는 공통 코드(#902).
 * 이 코드면 `message` 를 kind 기본 문구로 바꾼다 — `code` 는 그대로라 코드로 하는 판정에는 영향이 없다.
 * 경로 없음(`COMMON_001` · `GATEWAY_001` · BFF `BFF_001`), 지원하지 않는 메서드(`COMMON_002`) · 본문 형식(`COMMON_003`).
 */
export const TECHNICAL_MESSAGE_CODES: ReadonlySet<string> = new Set([
  'COMMON_001',
  'COMMON_002',
  'COMMON_003',
  'GATEWAY_001',
  'BFF_001',
]);

export class ApiError extends Error {
  override readonly name = 'ApiError';
  readonly kind: ApiErrorKind;
  readonly status: number | null;
  readonly code: string | null;
  readonly fieldErrors: FieldErrorItem[];
  /** 429 의 `Retry-After`(초). 헤더가 없거나 읽을 수 없으면 null 이다. */
  readonly retryAfterSec: number | null;

  constructor(
    kind: ApiErrorKind,
    status: number | null,
    code: string | null,
    message: string | null,
    fieldErrors: FieldErrorItem[] = [],
    retryAfterSec: number | null = null,
  ) {
    super(message ?? DEFAULT_MESSAGES[kind]);
    this.kind = kind;
    this.status = status;
    this.code = code;
    this.fieldErrors = fieldErrors;
    this.retryAfterSec = retryAfterSec;
  }
}

/** 실패 응답의 kind 를 정한다. 판정 순서는 frontend/docs/api-client.md 표와 같다. */
export function classifyFailure(status: number, header: DataHeader): ApiErrorKind {
  if (header.fieldErrors && header.fieldErrors.length > 0) return 'validation';
  switch (status) {
    case 401:
      return 'unauthorized';
    case 403:
      return 'forbidden';
    case 404:
      return 'notFound';
    case 409:
      return 'conflict';
    case 429:
      return 'rateLimited';
    case 502:
    case 504:
      return 'unknownOutcome';
    case 503:
      return 'unavailable';
    default:
      return 'server';
  }
}

export function messagesFor(error: ApiError, field: string): string[] {
  return error.fieldErrors.filter((item) => item.field === field).map((item) => item.message);
}
